using System;
using System.Collections.Generic;
using System.Linq;

namespace Campus.Story
{
    public static class StoryScriptValidator
    {
        static readonly HashSet<string> NodeTypes = new(StringComparer.Ordinal)
            { "dialogue", "narration", "choice", "state_change", "wait", "end" };

        public static bool IsBlocking(StoryDiagnostic diagnostic) =>
            diagnostic.Severity == "error" && !IsActorBindingDiagnostic(diagnostic);

        public static bool IsActorBindingDiagnostic(StoryDiagnostic diagnostic) =>
            diagnostic.Stage == "validation" && diagnostic.Code is
                ("event_actor_slot_missing" or "event_actor_slot_unknown" or
                 "speaker_slot_missing" or "speaker_slot_unknown");

        static bool RequiresActor(StoryTrack track, StoryEvent performance) =>
            track.Type is "actor_layout" or "body_motion" or "face_motion" or "expression" or "actor_behavior" ||
            performance.Operation is "actorlooktarget" or "actorlooktargettween";

        public static IReadOnlyList<StoryDiagnostic> Validate(StoryScript script)
        {
            var diagnostics = new List<StoryDiagnostic>();
            if (script == null)
            {
                Error("script_missing", "StoryScript was not found.");
                return diagnostics;
            }
            if (string.IsNullOrWhiteSpace(script.ScriptId))
                Error("script_id_missing", "StoryScript needs a scriptId.");
            if (!Version.TryParse(script.SchemaVersion, out var version) || version.Major != 1)
                Error("script_version_unsupported", $"Unsupported StoryScript version '{script.SchemaVersion}'.");

            if (script.Nodes == null || script.Nodes.Count == 0 || script.Actors == null ||
                script.Tracks == null || script.Edges == null || script.Choices == null)
            {
                Error("script_graph_missing", "StoryScript needs a node graph and its collections.");
                return diagnostics;
            }

            var actors = new HashSet<string>(StringComparer.Ordinal);
            foreach (var actor in script.Actors)
                if (string.IsNullOrWhiteSpace(actor?.SlotId) || actor.SlotId == StoryNode.OffstageSpeakerSlotId ||
                    !actors.Add(actor.SlotId))
                    Error("actor_slot_invalid", "Actor slots need unique, nonempty, non-reserved IDs.", actor?.Source);

            var nodes = new Dictionary<string, StoryNode>(StringComparer.Ordinal);
            foreach (var node in script.Nodes)
            {
                if (string.IsNullOrEmpty(node?.NodeId) || !nodes.TryAdd(node.NodeId, node))
                {
                    Error("node_id_invalid", "Nodes need unique nonempty IDs.", node?.Source);
                    continue;
                }
                if (!NodeTypes.Contains(node.Type))
                    Error("node_type_unsupported", $"Node '{node.NodeId}' has unsupported type '{node.Type}'.", node.Source);
                if (!ValidTime(node.SourceTimeSeconds) || !ValidOptionalTime(node.DurationSeconds))
                    Error("node_time_invalid", $"Node '{node.NodeId}' has invalid timing.", node.Source);
                if (node.Type == "dialogue" && !node.HasOffstageSpeaker())
                {
                    if (string.IsNullOrWhiteSpace(node.SpeakerSlotId))
                        Error("speaker_slot_missing", $"Dialogue '{node.NodeId}' has no speaker slot.",
                            node.Source, nodeId: node.NodeId);
                    else if (!actors.Contains(node.SpeakerSlotId))
                        Error("speaker_slot_unknown", $"Dialogue '{node.NodeId}' refers to undeclared speaker slot '{node.SpeakerSlotId}'.",
                            node.Source, nodeId: node.NodeId);
                }
            }
            if (!string.IsNullOrEmpty(script.EntryNodeId) && !nodes.ContainsKey(script.EntryNodeId))
                Error("entry_node_missing", $"Entry node '{script.EntryNodeId}' does not exist.");

            var choices = new Dictionary<string, StoryChoice>(StringComparer.Ordinal);
            foreach (var choice in script.Choices)
            {
                if (string.IsNullOrEmpty(choice?.ChoiceId) || !choices.TryAdd(choice.ChoiceId, choice))
                {
                    Error("choice_id_invalid", "Choices need unique nonempty IDs.", choice?.Source);
                    continue;
                }
                if (string.IsNullOrEmpty(choice.NodeId) || !nodes.TryGetValue(choice.NodeId, out var node) || node.Type != "choice")
                    Error("choice_node_missing", $"Choice '{choice.ChoiceId}' needs a choice node.", choice.Source);
                if (!string.IsNullOrEmpty(choice.TargetNodeId) && !nodes.ContainsKey(choice.TargetNodeId))
                    Error("choice_target_missing", $"Choice '{choice.ChoiceId}' refers to missing node '{choice.TargetNodeId}'.", choice.Source);
            }

            var links = new Dictionary<(string from, string choice), string>();
            foreach (var node in nodes.Values)
                if (!string.IsNullOrEmpty(node.NextNodeId))
                    AddLink(node.NodeId, null, node.NextNodeId, node.Source);
            foreach (var choice in choices.Values)
                if (!string.IsNullOrEmpty(choice.TargetNodeId) && !string.IsNullOrEmpty(choice.NodeId))
                    AddLink(choice.NodeId, choice.ChoiceId, choice.TargetNodeId, choice.Source);
            foreach (var edge in script.Edges)
            {
                if (edge == null || string.IsNullOrEmpty(edge.FromNodeId) || !nodes.ContainsKey(edge.FromNodeId) ||
                    string.IsNullOrEmpty(edge.ToNodeId))
                {
                    Error("edge_invalid", "An edge refers to an invalid node.");
                    continue;
                }
                if (!string.IsNullOrEmpty(edge.ChoiceId) &&
                    (!choices.TryGetValue(edge.ChoiceId, out var choice) || choice.NodeId != edge.FromNodeId))
                    Error("edge_choice_invalid", $"Edge from '{edge.FromNodeId}' refers to invalid choice '{edge.ChoiceId}'.");
                AddLink(edge.FromNodeId, edge.ChoiceId, edge.ToNodeId);
            }

            var trackIds = new HashSet<string>(StringComparer.Ordinal);
            var events = new Dictionary<string, StoryTrack>(StringComparer.Ordinal);
            foreach (var track in script.Tracks)
            {
                if (string.IsNullOrEmpty(track?.TrackId) || !trackIds.Add(track.TrackId) ||
                    string.IsNullOrEmpty(track.Type) || track.Events == null)
                {
                    Error("track_invalid", "Tracks need unique IDs, types, and an event collection.");
                    continue;
                }
                foreach (var performance in track.Events)
                {
                    if (string.IsNullOrEmpty(performance?.EventId) || !events.TryAdd(performance.EventId, track))
                    {
                        Error("event_id_invalid", "Track events need unique nonempty IDs.", performance?.Source);
                        continue;
                    }
                    if (!ValidTime(performance.StartSeconds) || !ValidOptionalTime(performance.DurationSeconds) ||
                        !ValidOptionalTime(performance.TransitionSeconds) || !ValidOptionalTime(performance.ClipInSeconds))
                        Error("event_time_invalid", $"Invalid timing for event '{performance.EventId}'.",
                            performance.Source, performance.EventId);
                    if (RequiresActor(track, performance) && string.IsNullOrWhiteSpace(track.ActorSlotId))
                        Error("event_actor_slot_missing", $"Event '{performance.EventId}' on track '{track.TrackId}' needs an actor slot.",
                            performance.Source, performance.EventId);
                    else if (!string.IsNullOrEmpty(track.ActorSlotId) && !actors.Contains(track.ActorSlotId))
                        Error("event_actor_slot_unknown", $"Event '{performance.EventId}' on track '{track.TrackId}' refers to undeclared actor slot '{track.ActorSlotId}'.",
                            performance.Source, performance.EventId);
                }
            }
            foreach (var node in nodes.Values)
                if (!string.IsNullOrEmpty(node.VoiceEventId) &&
                    (!events.TryGetValue(node.VoiceEventId, out var track) || track.Type != "voice"))
                    Error("voice_event_missing", $"Node '{node.NodeId}' refers to missing voice event '{node.VoiceEventId}'.", node.Source);

            // v1 executes finite node graphs.
            var successors = links.Where(link => nodes.ContainsKey(link.Key.from) && nodes.ContainsKey(link.Value))
                .ToLookup(link => link.Key.from, link => link.Value, StringComparer.Ordinal);
            var visited = new HashSet<string>(StringComparer.Ordinal);
            var visiting = new HashSet<string>(StringComparer.Ordinal);
            foreach (string node in nodes.Keys)
            {
                if (!VisitsCycle(node)) continue;
                Error("graph_cycle", $"The story graph contains a cycle at '{node}'.");
                break;
            }
            return diagnostics;

            void Error(string code, string message, StorySourceReference source = null, string eventId = null,
                string nodeId = null)
            {
                diagnostics.Add(new StoryDiagnostic
                {
                    Code = code, Severity = "error", Stage = "validation", Message = message, Source = source,
                    EventId = eventId, NodeId = nodeId
                });
            }

            void AddLink(string from, string option, string to, StorySourceReference source = null)
            {
                if (!nodes.ContainsKey(to))
                {
                    Error("edge_target_missing", $"Node '{from}' links to missing node '{to}'.", source);
                    return;
                }
                var key = (from, string.IsNullOrEmpty(option) ? null : option);
                if (links.TryGetValue(key, out string existing) && existing != to)
                    Error("edge_target_ambiguous", $"Node '{from}' has conflicting destinations.", source);
                else
                    links[key] = to;
            }

            bool VisitsCycle(string node)
            {
                if (visited.Contains(node)) return false;
                if (!visiting.Add(node)) return true;
                foreach (string successor in successors[node])
                    if (VisitsCycle(successor)) return true;
                visiting.Remove(node);
                visited.Add(node);
                return false;
            }
        }

        internal static bool ValidTime(double value) => value >= 0 && !double.IsInfinity(value);

        static bool ValidOptionalTime(double? value) => !value.HasValue || ValidTime(value.Value);
    }
}
