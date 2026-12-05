using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Newtonsoft.Json.Serialization;

namespace Campus.Story
{
    public sealed class StoryScript
    {
        public string SchemaVersion { get; set; } = "1.0.0";
        public string ScriptId { get; set; }
        [JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
        public string ScriptRevision { get; set; }
        public string Title { get; set; }
        public string EntryNodeId { get; set; }
        public StorySource Source { get; set; }
        public StoryScene Scene { get; set; }
        public List<StoryActor> Actors { get; set; } = new();
        public List<StoryNode> Nodes { get; set; } = new();
        public List<StoryEdge> Edges { get; set; } = new();
        public List<StoryChoice> Choices { get; set; } = new();
        public List<StoryTrack> Tracks { get; set; } = new();
        public List<StoryDiagnostic> Diagnostics { get; set; } = new();
        public List<StoryCommand> Commands { get; set; } = new();
        public List<string> UnsupportedCommands { get; set; } = new();
    }

    public sealed class StorySource
    {
        public string Type { get; set; }
        public string SourceFile { get; set; }
        public string SourceRevision { get; set; }
        public int ImportVersion { get; set; } = 1;
    }

    public sealed class StoryScene
    {
        public string BackgroundSourceId { get; set; }
        public string RuntimeSceneId { get; set; }
    }

    public sealed class StoryActor
    {
        public string SlotId { get; set; }
        public string CharacterId { get; set; }
        public string OutfitId { get; set; }
        public JObject InitialState { get; set; }
        public StorySourceReference Source { get; set; }
    }

    public sealed class StoryNode
    {
        public const string OffstageSpeakerSlotId = "{user}";

        public string NodeId { get; set; }
        public string Type { get; set; }
        public string SpeakerSlotId { get; set; }
        public string OriginalSpeakerName { get; set; }
        public string Text { get; set; }
        public string VoiceEventId { get; set; }
        public string NextNodeId { get; set; }
        public string BranchScope { get; set; } = "root";
        public double SourceTimeSeconds { get; set; }
        public double? DurationSeconds { get; set; }
        public StorySourceReference Source { get; set; }
        public List<StoryVoiceCandidate> VoiceCandidates { get; set; } = new();
        public JObject Data { get; set; }

        public bool HasOffstageSpeaker() => SpeakerSlotId == OffstageSpeakerSlotId ||
            (string.IsNullOrEmpty(SpeakerSlotId) && OriginalSpeakerName == OffstageSpeakerSlotId);
    }

    public sealed class StoryVoiceCandidate
    {
        public string EventId { get; set; }
        public string Reason { get; set; }
    }

    public sealed class StoryEdge
    {
        public string FromNodeId { get; set; }
        public string ToNodeId { get; set; }
        public string ChoiceId { get; set; }
    }

    public sealed class StoryChoice
    {
        public string ChoiceId { get; set; }
        public string NodeId { get; set; }
        public string Text { get; set; }
        public string TargetNodeId { get; set; }
        public string BranchScope { get; set; }
        public StorySourceReference Source { get; set; }
    }

    public sealed class StoryTrack
    {
        public string TrackId { get; set; }
        public string Type { get; set; }
        public string ActorSlotId { get; set; }
        public List<StoryEvent> Events { get; set; } = new();
    }

    public sealed class StoryEvent
    {
        public string EventId { get; set; }
        public string SourceAssetId { get; set; }
        public string RuntimeAssetId { get; set; }
        public string Operation { get; set; }
        public string Phase { get; set; }
        public string BranchScope { get; set; } = "root";
        public double StartSeconds { get; set; }
        public double? DurationSeconds { get; set; }
        public double? TransitionSeconds { get; set; }
        public double? ClipInSeconds { get; set; }
        public bool? Loop { get; set; }
        public StorySourceReference Source { get; set; }
        public JObject Data { get; set; }
    }

    public sealed class StorySourceReference
    {
        public string File { get; set; }
        public string BranchScope { get; set; } = "root";
        public string RawCommand { get; set; }
        public string RawTime { get; set; }
        public int Line { get; set; }
        public int CommandOrdinal { get; set; }
    }

    public sealed class StoryCommand
    {
        public string Name { get; set; }
        public StorySourceReference Source { get; set; }
        public JArray Arguments { get; set; }
    }

    public sealed class StoryDiagnostic
    {
        public string Code { get; set; }
        public string Severity { get; set; }
        public string Message { get; set; }
        public StorySourceReference Source { get; set; }
        [JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
        public string Stage { get; set; }
        [JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
        public string EventId { get; set; }
        [JsonProperty(NullValueHandling = NullValueHandling.Ignore)]
        public string NodeId { get; set; }
    }

    public static class StoryJson
    {
        static readonly JsonSerializerSettings Settings = new()
        {
            ContractResolver = new DefaultContractResolver { NamingStrategy = new CamelCaseNamingStrategy() },
            DateParseHandling = DateParseHandling.None
        };

        public static T Read<T>(string json) => JsonConvert.DeserializeObject<T>(json, Settings);

        public static string Write(object value) => JsonConvert.SerializeObject(value, Formatting.Indented, Settings);

        public static string ComputeScriptRevision(StoryScript script)
        {
            if (script == null) throw new ArgumentNullException(nameof(script));
            var content = JObject.FromObject(script, JsonSerializer.Create(Settings));
            content.Remove("scriptRevision");
            content.Remove("source");
            content.Remove("diagnostics");
            content.Remove("commands");
            content.Remove("unsupportedCommands");
            foreach (var actor in content["actors"].OfType<JObject>())
                actor.Remove("source");
            foreach (var choice in content["choices"].OfType<JObject>())
                choice.Remove("source");
            foreach (var node in content["nodes"].OfType<JObject>())
            {
                if ((string)node["type"] == "dialogue" && string.IsNullOrEmpty((string)node["speakerSlotId"]) &&
                    (string)node["originalSpeakerName"] == StoryNode.OffstageSpeakerSlotId)
                    node["speakerSlotId"] = StoryNode.OffstageSpeakerSlotId;
                node.Remove("voiceCandidates");
                KeepTimelineOrder(node);
            }
            foreach (var track in content["tracks"].OfType<JObject>())
                foreach (var performance in track["events"].OfType<JObject>())
                    KeepTimelineOrder(performance);

            string canonical = Canonicalize(content).ToString(Formatting.None);
            using var hash = SHA256.Create();
            byte[] digest = hash.ComputeHash(Encoding.UTF8.GetBytes(canonical));
            return "sha256:" + BitConverter.ToString(digest).Replace("-", "").ToLowerInvariant();
        }

        // Line and ordinal break timeline ties. Paths and raw lexemes are import provenance.
        static void KeepTimelineOrder(JObject item)
        {
            var source = item["source"] as JObject;
            item["source"] = new JObject
            {
                ["line"] = (int?)source?["line"] ?? 0,
                ["commandOrdinal"] = (int?)source?["commandOrdinal"] ?? 0
            };
        }

        static JToken Canonicalize(JToken token) => token switch
        {
            JObject obj => new JObject(obj.Properties().OrderBy(property => property.Name, StringComparer.Ordinal)
                .Select(property => new JProperty(property.Name, Canonicalize(property.Value)))),
            JArray items => new JArray(items.Select(Canonicalize)),
            JValue { Type: JTokenType.Float } number => CanonicalFloat((double)number),
            _ => token.DeepClone()
        };

        // Decimal conversion normalizes the floating-point precision used in story content.
        // Unity Mono and .NET can format or parse the same JSON number differently.
        static JRaw CanonicalFloat(double value)
        {
            if (value == 0d) return new JRaw("0.0");
            double magnitude = Math.Abs(value);
            if (magnitude < 1e-28 || magnitude >= (double)decimal.MaxValue || double.IsNaN(value))
                return new JRaw(BitConverter.DoubleToInt64Bits(value).ToString(CultureInfo.InvariantCulture) + "E-325");

            string text = ((decimal)value).ToString("G29", CultureInfo.InvariantCulture);
            return new JRaw(text.Contains(".") || text.Contains("E") ? text : text + ".0");
        }
    }
}
