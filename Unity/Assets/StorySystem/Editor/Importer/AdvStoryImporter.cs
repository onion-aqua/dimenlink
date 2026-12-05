using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    public sealed class AdvStoryImporter
    {
        static readonly Dictionary<string, string> EventTracks = new(StringComparer.Ordinal)
        {
            ["backgroundsetting"] = "background",
            ["backgroundlayoutgroup"] = "background",
            ["backgroundtween"] = "background",
            ["actorlayoutgroup"] = "actor_layout",
            ["actortween"] = "actor_layout",
            ["actorupdategroup"] = "actor_layout",
            ["actormotion"] = "body_motion",
            ["actoradditivemotion"] = "body_motion",
            ["actoroverridemotion"] = "body_motion",
            ["actorfacialmotion"] = "face_motion",
            ["actorfacialoverridemotion"] = "expression",
            ["voice"] = "voice",
            ["bgmplay"] = "bgm",
            ["bgmstop"] = "bgm",
            ["bgmfade"] = "bgm",
            ["se"] = "sfx",
            ["camerasetting"] = "camera",
            ["cameratween"] = "camera",
            ["actorlooktarget"] = "effect",
            ["actorlooktargettween"] = "effect",
            ["transition"] = "effect",
            ["effect"] = "effect"
        };

        readonly AdvDocument document;
        readonly StoryScript script;
        readonly HashSet<string> outfits;
        readonly IReadOnlyDictionary<string, string> speakerAliases;
        readonly Dictionary<string, StoryActor> actors = new(StringComparer.Ordinal);
        readonly Dictionary<string, string> backgrounds = new(StringComparer.Ordinal);
        readonly Dictionary<(string type, string actor), StoryTrack> tracks = new();
        readonly Dictionary<AdvCommand, BranchGroup> branches = new();
        readonly List<(StoryNode node, AdvCommand command)> choiceNodes = new();

        AdvStoryImporter(AdvDocument document, IEnumerable<string> outfitIds, string revision,
            IReadOnlyDictionary<string, string> speakerAliases)
        {
            this.document = document;
            outfits = new HashSet<string>(outfitIds ?? Array.Empty<string>(), StringComparer.Ordinal);
            this.speakerAliases = speakerAliases;
            string id = Path.GetFileNameWithoutExtension(document.SourceFile);
            script = new StoryScript
            {
                ScriptId = id,
                Title = id,
                Source = new StorySource { Type = "original_adv", SourceFile = document.SourceFile, SourceRevision = revision },
                Scene = new StoryScene()
            };
        }

        public static StoryScript Import(AdvDocument document, IEnumerable<string> outfitIds = null, string revision = null,
            IReadOnlyDictionary<string, string> speakerAliases = null)
            => new AdvStoryImporter(document, outfitIds, revision, speakerAliases).Convert();

        StoryScript Convert()
        {
            MarkBranches();
            script.Diagnostics.AddRange(document.Diagnostics);
            foreach (var command in document.Commands)
            {
                var timing = ReadTiming(command);
                script.Commands.Add(new StoryCommand
                {
                    Name = command.Name,
                    Source = Reference(command, timing.RawStart),
                    Arguments = AdvParser.ArgumentsJson(command)
                });

                switch (command.Name)
                {
                    case "backgroundgroup": ReadBackgrounds(command); break;
                    case "actorgroup": ReadActors(command); break;
                    case "message": AddNode(command, timing, "dialogue"); break;
                    case "narration": AddNode(command, timing, "narration"); break;
                    case "choicegroup": AddNode(command, timing, "choice"); break;
                    case "branchgroup": case "branch": case "timeline": case "invalid": break;
                    default:
                        if (EventTracks.TryGetValue(command.Name, out string track)) AddEvents(command, timing, track);
                        else if (!script.UnsupportedCommands.Contains(command.Name))
                        {
                            script.UnsupportedCommands.Add(command.Name);
                            Diagnose("unsupported_command", $"The {command.Name} command remains available in the source AST.", command);
                        }
                        break;
                }
            }

            AssignVoices();
            LinkNodes();
            foreach (var track in script.Tracks)
                track.Events = Ordered(track.Events, item => item.StartSeconds, item => item.Source).ToList();
            var background = script.Tracks.FirstOrDefault(track => track.Type == "background");
            script.Scene.BackgroundSourceId = background?.Events
                .FirstOrDefault(item => item.BranchScope == "root" && item.Operation == "backgroundlayoutgroup")?.SourceAssetId;
            script.Diagnostics.AddRange(StoryScriptValidator.Validate(script).Where(StoryScriptValidator.IsActorBindingDiagnostic));
            script.ScriptRevision = StoryJson.ComputeScriptRevision(script);
            return script;
        }

        void ReadBackgrounds(AdvCommand command)
        {
            foreach (var source in command.Children("backgrounds"))
            {
                string id = source.Text("id");
                string asset = source.Text("src");
                if (!string.IsNullOrEmpty(id) && !string.IsNullOrEmpty(asset)) backgrounds[id] = asset;
            }
        }

        void ReadActors(AdvCommand command)
        {
            foreach (var source in command.Children("actors"))
            {
                string slot = source.Text("id");
                if (string.IsNullOrEmpty(slot) || actors.ContainsKey(slot)) continue;
                string body = source.Text("body");
                string originalOutfit = body?.StartsWith("mdl_chr_", StringComparison.Ordinal) == true &&
                    body.EndsWith("_body", StringComparison.Ordinal) ? body.Substring(8, body.Length - 13) : null;
                string character = originalOutfit?.Split('-')[0] ?? slot;
                string outfit = outfits.Contains(originalOutfit) ? originalOutfit : null;
                if (outfit == null && outfits.Count != 0)
                {
                    var candidates = outfits.Where(id => id.StartsWith(character + "-", StringComparison.Ordinal)).ToArray();
                    if (candidates.Length == 1) outfit = candidates[0];
                    if (originalOutfit != outfit)
                        Diagnose("outfit_mapping", $"Actor slot {slot} declares outfit {originalOutfit ?? "(none)"}. Project outfit: {outfit ?? "(unresolved)"}.", command);
                }
                var actor = new StoryActor
                {
                    SlotId = slot, CharacterId = character, OutfitId = outfit, Source = Reference(command),
                    InitialState = new JObject
                    {
                        ["bodySourceId"] = body, ["faceSourceId"] = source.Text("face"), ["hairSourceId"] = source.Text("hair"),
                        ["outfitSourceId"] = originalOutfit
                    }
                };
                actors.Add(slot, actor);
                script.Actors.Add(actor);
            }
        }

        void AddNode(AdvCommand command, Timing timing, string type)
        {
            if (!RequireTime(command, timing)) return;
            var node = new StoryNode
            {
                NodeId = Id("node", command), Type = type, BranchScope = command.BranchScope,
                Text = command.Text("text"), OriginalSpeakerName = command.Text("name"),
                SpeakerSlotId = command.Text("actorId"),
                SourceTimeSeconds = timing.Start.Value, DurationSeconds = timing.Duration,
                Source = Reference(command, timing.RawStart), Data = ToData(command)
            };
            if (type == "dialogue" && node.HasOffstageSpeaker())
                node.SpeakerSlotId = StoryNode.OffstageSpeakerSlotId;
            if (type == "choice") choiceNodes.Add((node, command));
            script.Nodes.Add(node);
        }

        void AddEvents(AdvCommand command, Timing timing, string type)
        {
            if (!RequireTime(command, timing)) return;
            string nestedKey = command.Name switch
            {
                "actorlayoutgroup" or "backgroundlayoutgroup" => "layouts",
                "actorupdategroup" => "updates",
                _ => null
            };
            var members = nestedKey == null ? new[] { command } : command.Children(nestedKey);
            foreach (var member in members)
            {
                var data = ToData(member);
                string slot = type switch
                {
                    "voice" => command.Text("actorId"),
                    "effect" => command.Text("id") ?? command.Text("character") ?? (string)(data["setting"] as JObject)?["actorId"],
                    "body_motion" or "face_motion" or "expression" or "actor_layout" => member.Text("id"),
                    _ => null
                };
                string background = type == "background" ? member.Text("id") ?? member.Text("to") : null;
                string asset = type switch
                {
                    "background" => background != null && backgrounds.TryGetValue(background, out var src) ? src : null,
                    "voice" => member.Text("voice"),
                    "body_motion" or "face_motion" => member.Text("motion"),
                    "expression" => member.Text("motion"),
                    "bgm" => member.Text("bgm"),
                    "sfx" => member.Text("se"),
                    "effect" => member.Text("effect") ?? member.Text("transition"),
                    _ => null
                };
                if (member != command) data["clip"] = command.Find("clip")?.Value?.DeepClone();
                if (background != null) data["backgroundId"] = background;
                var @event = new StoryEvent
                {
                    EventId = Id("event", member), StartSeconds = timing.Start.Value,
                    SourceAssetId = asset, Phase = member.Text("phase"), Operation = command.Name,
                    DurationSeconds = timing.Duration, ClipInSeconds = timing.ClipIn,
                    TransitionSeconds = Number(member.Find("transition")?.Value) ?? timing.BlendIn,
                    Loop = bool.TryParse(member.Text("loop"), out bool loop) ? loop : (bool?)null,
                    Source = Reference(member, timing.RawStart), BranchScope = command.BranchScope, Data = data
                };
                var key = (type, slot ?? "");
                if (!tracks.TryGetValue(key, out var track))
                {
                    track = new StoryTrack { TrackId = slot == null ? type : $"{type}_{slot}", Type = type, ActorSlotId = slot };
                    tracks.Add(key, track);
                    script.Tracks.Add(track);
                }
                track.Events.Add(@event);
            }
        }

        void AssignVoices()
        {
            var dialogue = script.Nodes.Where(node => node.Type == "dialogue" && !string.IsNullOrEmpty(node.OriginalSpeakerName) &&
                node.OriginalSpeakerName != "{user}").ToArray();
            var voices = script.Tracks.Where(track => track.Type == "voice")
                .SelectMany(track => track.Events.Select(item => (slot: track.ActorSlotId, item))).ToArray();
            var observations = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal);
            foreach (var node in dialogue)
            {
                var direct = voices.Where(voice => voice.slot != null && actors.ContainsKey(voice.slot) &&
                    voice.item.BranchScope == node.BranchScope && Touching(node, voice.item) &&
                    voice.item.Source.Line == node.Source.Line + 1).Select(voice => voice.slot).Distinct().ToArray();
                if (direct.Length != 1) continue;
                if (!observations.TryGetValue(node.OriginalSpeakerName, out var slots))
                    observations.Add(node.OriginalSpeakerName, slots = new HashSet<string>(StringComparer.Ordinal));
                slots.Add(direct[0]);
            }

            foreach (var node in dialogue)
            {
                if (node.SpeakerSlotId == null && speakerAliases != null &&
                    speakerAliases.TryGetValue(node.OriginalSpeakerName, out string character))
                {
                    var matching = actors.Values.Where(actor => actor.CharacterId == character).ToArray();
                    if (matching.Length == 1) node.SpeakerSlotId = matching[0].SlotId;
                }
                if (node.SpeakerSlotId == null && observations.TryGetValue(node.OriginalSpeakerName, out var slots) && slots.Count == 1)
                    node.SpeakerSlotId = slots.Single();
                foreach (var voice in voices)
                {
                    if (voice.item.BranchScope != node.BranchScope || !Touching(node, voice.item)) continue;
                    bool slotConfirmed = voice.slot != null && voice.slot == node.SpeakerSlotId;
                    bool nextLine = voice.item.Source.Line == node.Source.Line + 1;
                    if (!slotConfirmed && (!nextLine || (voice.slot != null && node.SpeakerSlotId != null))) continue;
                    node.VoiceCandidates.Add(new StoryVoiceCandidate
                    {
                        EventId = voice.item.EventId,
                        Reason = slotConfirmed
                            ? "Matching actor slot and overlapping source time within the same branch."
                            : "Adjacent source command with overlapping time. Speaker slot needs confirmation."
                    });
                }

                if (node.VoiceCandidates.Count == 1)
                {
                    string candidate = node.VoiceCandidates[0].EventId;
                    if (voices.Any(voice => voice.item.EventId == candidate && voice.slot != null && voice.slot == node.SpeakerSlotId))
                        node.VoiceEventId = candidate;
                }
            }
        }

        static bool Touching(StoryNode node, StoryEvent voice) =>
            voice.StartSeconds >= node.SourceTimeSeconds &&
            voice.StartSeconds <= node.SourceTimeSeconds + (node.DurationSeconds ?? 0d);

        // Read branch bodies by their declared command counts before sorting by time.
        void MarkBranches()
        {
            var commands = document.Commands;
            for (int index = 0; index < commands.Count; index++)
            {
                var command = commands[index];
                if (command.Name != "branchgroup") continue;
                var choice = index > 0 && commands[index - 1].Name == "choicegroup" ? commands[index - 1] : null;
                if (choice == null || command.Text("type") != "Choice" ||
                    !TryLength(command, false, out int expected) || expected == 0)
                {
                    Diagnose("unresolved_branch", "The branch group has no explicit preceding choice and valid group length.", command);
                    continue;
                }

                var group = new BranchGroup();
                int next = index + 1;
                for (int option = 0; option < expected && next < commands.Count; option++)
                {
                    var marker = commands[next];
                    if (marker.Name != "branch" || !TryLength(marker, true, out int length) ||
                        length > commands.Count - next - 1) break;
                    string scope = $"{command.BranchScope}/choice-{choice.Line}-{choice.Ordinal}/branch-{option + 1}";
                    for (int member = next; member <= next + length; member++) SetScope(commands[member], scope);
                    group.Branches.Add((marker, length));
                    next += length + 1;
                }

                group.Confirmed = group.Branches.Count == expected &&
                    choice.Children("choices").Count() == expected &&
                    (expected == 1 || group.Branches.All(branch => branch.length == 0));
                branches.Add(choice, group);
                if (!group.Confirmed)
                    Diagnose("unresolved_branch", "The source does not establish an unambiguous choice-to-body mapping.", command);
            }
            foreach (var marker in commands.Where(command => command.Name == "branch" && command.BranchScope == "root"))
                SetScope(marker, $"root/unresolved-branch-{marker.Line}-{marker.Ordinal}");
        }

        static void SetScope(AdvCommand command, string scope)
        {
            command.BranchScope = scope;
            foreach (var argument in command.Arguments)
                if (argument.Command != null) SetScope(argument.Command, scope);
        }

        static bool TryLength(AdvCommand command, bool optional, out int length)
        {
            string raw = command.Text("groupLength");
            length = 0;
            return raw == null ? optional : int.TryParse(raw, NumberStyles.None, CultureInfo.InvariantCulture, out length);
        }

        void LinkNodes()
        {
            var timeline = document.Commands.LastOrDefault(command => command.Name == "timeline");
            double lastTime = document.Commands.Select(ReadTiming)
                .Where(timing => timing.Start.HasValue)
                .Select(timing => timing.Start.Value + (timing.Duration ?? 0d)).DefaultIfEmpty(0d).Max();
            var end = new StoryNode
            {
                NodeId = $"{script.ScriptId}_end", Type = "end", SourceTimeSeconds = lastTime,
                Source = timeline != null ? Reference(timeline) : null
            };
            script.Nodes.Add(end);

            foreach (var pair in choiceNodes)
            {
                branches.TryGetValue(pair.command, out var group);
                int ordinal = 0;
                foreach (var option in pair.command.Children("choices"))
                {
                    var branch = group != null && ordinal < group.Branches.Count ? group.Branches[ordinal] : default;
                    var choice = new StoryChoice
                    {
                        ChoiceId = Id("choice", option), Text = option.Text("text"), NodeId = pair.node.NodeId,
                        BranchScope = group?.Confirmed == true ? branch.marker.BranchScope : pair.node.BranchScope,
                        Source = Reference(option)
                    };
                    if (group?.Confirmed == true)
                    {
                        // Empty branches resume at the current clock position so nearby camera and motion events still run.
                        var target = new StoryNode
                        {
                            NodeId = Id("resume", branch.marker), Type = "wait",
                            SourceTimeSeconds = pair.node.SourceTimeSeconds,
                            BranchScope = branch.length == 0 ? pair.node.BranchScope : branch.marker.BranchScope,
                            DurationSeconds = 0d, Source = Reference(branch.marker)
                        };
                        var existing = group.Branches.All(item => item.length == 0) && ordinal > 0
                            ? script.Nodes.First(node => node.NodeId == Id("resume", group.Branches[0].marker)) : null;
                        if (existing == null) script.Nodes.Add(target);
                        choice.TargetNodeId = (existing ?? target).NodeId;
                        script.Edges.Add(new StoryEdge { FromNodeId = pair.node.NodeId, ToNodeId = choice.TargetNodeId, ChoiceId = choice.ChoiceId });
                    }
                    script.Choices.Add(choice);
                    ordinal++;
                }
            }

            script.Nodes = Ordered(script.Nodes, node => node.SourceTimeSeconds, node => node.Source).ToList();
            foreach (var scope in script.Nodes.GroupBy(node => node.BranchScope))
            {
                var chain = scope.ToArray();
                for (int index = 0; index < chain.Length - 1; index++)
                    if (chain[index].Type != "choice") chain[index].NextNodeId = chain[index + 1].NodeId;
                if (chain[^1] != end && chain[^1].Type != "choice")
                    chain[^1].NextNodeId = script.Nodes.FirstOrDefault(node => node.BranchScope == "root" &&
                        node.Source != null && node.Source.Line > chain[^1].Source.Line &&
                        node.SourceTimeSeconds >= chain[^1].SourceTimeSeconds)?.NodeId ?? end.NodeId;
            }
            script.EntryNodeId = script.Nodes.First(node => node.BranchScope == "root").NodeId;
        }

        bool RequireTime(AdvCommand command, Timing timing)
        {
            if (timing.Start.HasValue) return true;
            Diagnose("missing_time", "A timed command has no usable source start time.", command);
            return false;
        }

        static IOrderedEnumerable<T> Ordered<T>(IEnumerable<T> source, Func<T, double> time, Func<T, StorySourceReference> provenance) =>
            source.OrderBy(time).ThenBy(item => provenance(item)?.Line ?? int.MaxValue)
                .ThenBy(item => provenance(item)?.CommandOrdinal ?? int.MaxValue);

        string Id(string kind, AdvCommand command) => $"{script.ScriptId}_{kind}_{command.BranchScope}_{command.Line}_{command.Ordinal}_{command.Name}";

        StorySourceReference Reference(AdvCommand command, string time = null) => AdvParser.Reference(document.SourceFile, command, time);

        void Diagnose(string code, string message, AdvCommand command) => script.Diagnostics.Add(new StoryDiagnostic
        {
            Code = code, Severity = "warning", Stage = "import", Message = message, Source = Reference(command)
        });

        static JObject ToData(AdvCommand command)
        {
            var data = new JObject();
            foreach (var argument in command.Arguments)
                if (argument.Value != null && !data.ContainsKey(argument.Key)) data[argument.Key] = argument.Value.DeepClone();
            return data;
        }

        static Timing ReadTiming(AdvCommand command)
        {
            var clip = command.Find("clip");
            JObject values = clip?.Value as JObject;
            var explicitTime = command.Find("startSeconds") ?? command.Find("time");
            double? start = Nonnegative(values?["_startTime"] ?? explicitTime?.Value);
            string rawStart = values != null ? RawStart(clip.Raw) : explicitTime?.Raw;
            return new Timing(start, Nonnegative(values?["_duration"]), Nonnegative(values?["_clipIn"]),
                Nonnegative(values?["_blendInDuration"]) ?? Nonnegative(values?["_easeInDuration"]), rawStart);
        }

        static string RawStart(string clip)
        {
            int key = clip.IndexOf("\"_startTime\"", StringComparison.Ordinal);
            if (key < 0) return null;
            int start = clip.IndexOf(':', key) + 1;
            while (start < clip.Length && char.IsWhiteSpace(clip[start])) start++;
            int end = start;
            while (end < clip.Length && (char.IsDigit(clip[end]) || clip[end] is '-' or '+' or '.' or 'E' or 'e')) end++;
            return end > start ? clip.Substring(start, end - start) : null;
        }

        static double? Number(JToken value)
        {
            if (value == null || value.Type is not (JTokenType.String or JTokenType.Integer or JTokenType.Float)) return null;
            string text = System.Convert.ToString(((JValue)value).Value, CultureInfo.InvariantCulture);
            return double.TryParse(text, NumberStyles.Float, CultureInfo.InvariantCulture, out double result) &&
                !double.IsNaN(result) && !double.IsInfinity(result) ? result : null;
        }

        static double? Nonnegative(JToken value)
        {
            var result = Number(value);
            return result >= 0 ? result : null;
        }

        sealed class BranchGroup
        {
            internal readonly List<(AdvCommand marker, int length)> Branches = new();
            internal bool Confirmed;
        }

        readonly struct Timing
        {
            internal Timing(double? start, double? duration, double? clipIn, double? blendIn, string rawStart)
            {
                Start = start;
                Duration = duration;
                ClipIn = clipIn;
                BlendIn = blendIn;
                RawStart = rawStart;
            }
            internal readonly double? Start, Duration, ClipIn, BlendIn;
            internal readonly string RawStart;
        }
    }
}
