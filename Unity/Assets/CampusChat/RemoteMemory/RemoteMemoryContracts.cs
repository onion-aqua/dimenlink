using System;
using System.Collections.Generic;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Newtonsoft.Json.Serialization;

namespace Campus.Chat
{
    [Serializable] public sealed class RemoteMemoryConfiguration
    {
        public string BaseUrl = "";
        public string SecretId = "memory.backend.session";
        public bool ExpectMock = true;
        public bool AllowDevelopmentHttp;
        public int TimeoutSeconds = 30;
        public LanguageSettings Languages = new LanguageSettings();
        public Dictionary<string,string> CharacterBindings = new Dictionary<string,string>();
        public Dictionary<string,string> SelectedBranches = new Dictionary<string,string>();
    }
    public static class MemoryApiJson
    {
        public static readonly JsonSerializerSettings Settings = new JsonSerializerSettings {
            ContractResolver = new DefaultContractResolver { NamingStrategy = new SnakeCaseNamingStrategy() },
            TypeNameHandling = TypeNameHandling.None, DateParseHandling = DateParseHandling.None,
            NullValueHandling = NullValueHandling.Ignore, MaxDepth = 48
        };
        public static string Serialize(object value) => JsonConvert.SerializeObject(value, Settings);
        public static T Deserialize<T>(string text) => JsonConvert.DeserializeObject<T>(text, Settings);
    }
    public sealed class MemoryApiException : Exception
    {
        public string Code { get; }
        public int StatusCode { get; }
        public bool Retryable { get; }
        public string RequestId { get; }
        public bool OutcomeUnknown { get; }
        public MemoryApiException(string code, string message, int statusCode = 0, bool retryable = false, string requestId = null, bool outcomeUnknown = false)
            : base(message) { Code=code; StatusCode=statusCode; Retryable=retryable; RequestId=requestId; OutcomeUnknown=outcomeUnknown; }
    }
    public sealed class MemoryApiPage<T> { public List<T> Items = new List<T>(); public string NextCursor; public int? Total; public RemoteHistoryWindow HistoryWindow; }
    public sealed class RemoteHistoryWindow
    {
        public int VisibleTurnLimit;
        public long VisibleTurns, ArchivedTurns, PendingMemoryTurns;
        public long? OldestVisibleTurnSeq, SummaryCoveredThroughTurnSeq;
        public string MemoryStatus;
        public bool RawSourcesRetained;
    }
    public sealed class RemoteCharacter
    {
        public string Id; public string Name; public string ModelId; public string PersonaVersion; public JObject PersonaConfig = new JObject();
        [JsonIgnore] public string DisplayName => Name ?? (string)PersonaConfig["display_name"] ?? (string)PersonaConfig["name"] ?? Id;
        [JsonIgnore] public string ModelCharacterId => ModelId ?? (string)PersonaConfig["model_id"] ?? (string)PersonaConfig["model_character_id"] ?? (string)PersonaConfig["external_id"] ?? Id;
    }
    public sealed class RemoteBranch
    {
        public string Id; public string CharacterId; public string Label; public string Status;
        public long Revision; public long Generation; public string ParentSnapshotId; public JObject LanguageSettings;
    }
    public sealed class RemoteTurnSubmission
    {
        public string ClientRequestId = Guid.NewGuid().ToString(); public string Text; public long? ExpectedBranchRevision;
        public string RetryOfTurnId;
    }
    public sealed class RemoteAcceptedTurn
    { public string TurnId; public string Status; public string EventsUrl; public string StatusUrl; public long BranchRevision; }
    public sealed class RemoteMessage
    { public string Id; public string BranchId; public string TurnId; public string Role; public string Content; public string Status; public string TurnStatus; public long TurnSeq; public bool Deleted; public int Ordinal; public string CreatedAt; }
    public sealed class RemoteTurn
    {
        public string Id; public string TurnId; public string BranchId; public long TurnSeq; public string Status;
        public string ErrorCode; public string DraftText; public long BranchRevision; public List<RemoteMessage> Messages = new List<RemoteMessage>();
        [JsonIgnore] public bool IsTerminal => Status=="completed" || Status=="cancelled" || Status=="failed" || Status=="interrupted" || Status=="replaced";
        [JsonIgnore] public string AssistantText { get { for(int i=Messages.Count-1;i>=0;i--) if(Messages[i].Role=="assistant") return Messages[i].Content ?? ""; return ""; } }
    }
    public sealed class RemoteMemorySource
    { public string SourceKind; public string MessageId; public string ManualEventId; public string GameEventId; public string EvidenceQuote; public string EvidenceRole; }
    public sealed class RemoteMemoryItem
    {
        public string Id; public string Kind; public string CanonicalKey; public string Text; public string VersionId;
        public int VersionNo; public JObject StructuredValue; public long BranchRevision; public string CreatedAt;
        public List<RemoteMemorySource> Sources = new List<RemoteMemorySource>();
    }
    public sealed class RemoteSnapshot
    { public string Id; public string BranchId; public string Label; public long BranchRevision; public long CutoffTurnSeq; public string Checksum; public string CreatedAt; }
    public sealed class RemoteFork { public string BranchId; public string Status; }
    public sealed class RemoteUsageMetrics
    {
        public string RequestId,SessionId,Model,Provider,CacheReadStatus,CacheWriteStatus,CostStatus,Currency,PrefixHash,Timestamp;
        public long? PromptTokens,TotalInputTokens,CacheReadTokens,CacheWriteTokens,CacheMissTokens,CompletionTokens,ReasoningTokens,TotalTokens;
        public double? CacheHitRate,FirstTokenLatencyMs;
        public double TotalLatencyMs;
        public decimal? Cost;
        public JObject RawUsage;
    }
    public sealed class RemoteUsageSummary
    {
        public int RequestCount,UsageKnownRequests,CacheKnownRequests,CostKnownRequests,PrefixChangeCount;
        public long? PromptTokens,CompletionTokens,CacheReadTokens;
        public double? CacheHitRate,AverageFirstTokenLatencyMs,AverageTotalLatencyMs;
        public decimal? TotalCost,AverageCost;
        public string Currency,CacheStatus,CostStatus;
    }
    public sealed class RemoteSessionAnalytics
    {
        public List<RemoteUsageMetrics> Requests=new List<RemoteUsageMetrics>();
        public RemoteUsageSummary Summary=new RemoteUsageSummary();
    }
    public sealed class RemoteStreamEvent
    { public long EventId; public string Kind; public string TurnId; public JObject Payload; }
    [Serializable] public sealed class RemoteTurnCursor
    {
        public string BranchId; public string TurnId; public string ClientRequestId; public string SubmittedText; public string RetryOfTurnId;
        public long? ExpectedBranchRevision; public long EventId; public string DraftText = ""; public string Status = "pending";
        public string TextHash; public string FinalMessageId;
    }
}
