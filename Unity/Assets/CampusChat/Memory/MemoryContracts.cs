using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    [Serializable] public sealed class SettingsSlots
    {
        public const int Count = 5;
        public int Active;
        public List<Dictionary<string, string>> Entries = Enumerable.Range(0, Count).Select(_ => new Dictionary<string, string>()).ToList();
        public Dictionary<string, string> BeginEdit(int index) { Check(index); return new Dictionary<string, string>(Entries[index]); }
        public void Commit(int index, Dictionary<string, string> edited) { Check(index); Entries[index] = new Dictionary<string, string>(edited); Active = index; }
        [JsonIgnore] public Dictionary<string, string> Current => BeginEdit(Active);
        internal static void Check(int index) { if (index < 0 || index >= Count) throw new ArgumentOutOfRangeException(nameof(index)); }
    }
    [Serializable] public sealed class RoleSettingsBank
    {
        public SettingsSlots User = new SettingsSlots();
        public SettingsSlots Character = new SettingsSlots();
        public SettingsSlots World = new SettingsSlots();
    }
    [Serializable] public sealed class PersonalityRule
    {
        public string Id = "";
        public string Trigger = "always";
        public bool Enabled = true;
        public string Surface = "";
        public List<string> Situations = new List<string>();
        public List<string> Keywords = new List<string>();
        public string Emotion;
        public int MinimumCloseness;
        public int MaximumCloseness = 100;
        public int Priority;
        public string Response = "";
        public string Constraint = "";
        public string HiddenNeed = "";
    }
    [Serializable] public sealed class PersonalityProfile
    {
        public int SchemaVersion = 1;
        public string CharacterId = "";
        public string Name = "自定义";
        public bool Enabled = true;
        public Dictionary<string, int> BaseAxes = new Dictionary<string, int>();
        public Dictionary<string, int> Traits = new Dictionary<string, int>();
        public Dictionary<string, int> Tuning = new Dictionary<string, int> { ["intensity"] = 70, ["consistency"] = 80, ["adaptability"] = 45 };
        public Dictionary<string, bool> Expression = new Dictionary<string, bool> { ["dialogue"] = true, ["voice"] = true, ["face"] = true, ["action"] = true };
        public List<string> Motives = new List<string>();
        public List<PersonalityRule> Rules = new List<PersonalityRule>();
    }
    [Serializable] public sealed class RoleplayProfile
    {
        public string CharacterId = "";
        public string DisplayName = "角色";
        public string CharacterPrompt = "";
        public string UserPrompt = "";
        public string WorldPrompt = "";
        public string AdditionalInstructions = "";
        public LanguageSettings Languages = new LanguageSettings();
        public bool MemoryEnabled = true;
        public bool RagEnabled = true;
        public bool WeakContext;
        public RoleSettingsBank Settings = new RoleSettingsBank();
        public PersonalityProfile Personality = new PersonalityProfile();
    }
    [Serializable] public sealed class StateChange { public string Domain = ""; public string From = ""; public string To = ""; }
    [Serializable] public sealed class MemoryState { public string Value = ""; public string Since = ""; }
    [Serializable] public sealed class MemoryEntry
    {
        public long Sequence;
        public string Id = "";
        public string Date = "";
        public string Category = "fact";
        public int Importance = 3;
        public string Summary = "";
        public string Translation;
        public string Status = "active";
        public List<string> Keywords = new List<string>();
        public List<string> KeyQuotes = new List<string>();
        public StateChange StateChange;
        public string Source;
        public string SourceMessageId;
        public List<string> SourceMessageIds = new List<string>();
        public string ObservedAt;
        public double? Confidence;
    }
    [Serializable] public sealed class MemoryDocument
    {
        public int SchemaVersion = 2;
        public string Engine = "append_only_ledger";
        public long LastSequence;
        public string UpdatedAt;
        public List<MemoryEntry> Entries = new List<MemoryEntry>();
        public Dictionary<string, MemoryState> CurrentState = new Dictionary<string, MemoryState>();
    }
    [Serializable] public sealed class RagTurn
    {
        public string TurnId = "";
        public string MessageId = "";
        public long Sequence;
        public string RecordedAt = "";
        public string UserText = "";
        public string AssistantText = "";
    }
    [Serializable] public sealed class RecentMemoryCheckpoint
    {
        public string UserMessageId = "";
        public bool Added;
        public int SummaryIndex = -1;
        public List<string> SourceMessageIds = new List<string>();
    }
    [Serializable] public sealed class ConversationState
    {
        public int SchemaVersion = 1;
        public string CharacterId = "";
        public string SessionId = Guid.NewGuid().ToString("N");
        public long DataRevision;
        public long MemoryEditRevision;
        public List<ChatMessage> Messages = new List<ChatMessage>();
        public List<RagTurn> Archive = new List<RagTurn>();
        public List<string> WithdrawnMessageIds = new List<string>();
        public MemoryDocument Memory = new MemoryDocument();
        public List<string> RecentMemories = new List<string>();
        public List<RecentMemoryCheckpoint> RecentCheckpoints = new List<RecentMemoryCheckpoint>();
        public int ConsolidatedCount;
        public string LastRecentMemoryMessageId;
        public JObject State = new JObject();
        [JsonIgnore] internal readonly object Sync = new object();
    }
    [Serializable] public sealed class ConversationSaveSlot
    {
        public string Format = "campus-chat-save";
        public int Version = 1;
        public int Index;
        public string Name = "";
        public string SavedAt = DateTimeOffset.UtcNow.ToString("O");
        public ConversationState Snapshot;
    }
    [Serializable] public sealed class ConversationFavorite
    {
        public string Id = Guid.NewGuid().ToString("N");
        public string CharacterId = "";
        public string Name = "收藏";
        public string CreatedAt = DateTimeOffset.UtcNow.ToString("O");
        public List<ChatMessage> Messages = new List<ChatMessage>();
    }
    public interface IEmbeddingProvider
    {
        string ModelId { get; }
        int Dimensions { get; }
        Task<IReadOnlyList<float[]>> EmbedAsync(IReadOnlyList<string> texts, CancellationToken cancellationToken);
    }
    public sealed class MemorySearchHit { public string Id; public string Text; public double Score; public long Sequence; public string Source; }
    public sealed class MemorySearchResult
    {
        public string Mode = "lexical";
        public string Detail = "本地关键词检索";
        public List<MemorySearchHit> Hits = new List<MemorySearchHit>();
        public string Context => string.Join("\n", Hits.Select(h => "[" + h.Id + "] " + h.Text));
    }
}
