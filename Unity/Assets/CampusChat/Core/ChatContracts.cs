using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Newtonsoft.Json.Converters;
using Newtonsoft.Json.Serialization;

namespace Campus.Chat
{
    public static class ChatJson
    {
        public static readonly JsonSerializerSettings Settings = new JsonSerializerSettings {
            ContractResolver = new CamelCasePropertyNamesContractResolver(),
            NullValueHandling = NullValueHandling.Ignore,
            ObjectCreationHandling = ObjectCreationHandling.Replace,
            DateParseHandling = DateParseHandling.None,
            TypeNameHandling = TypeNameHandling.None,
            MaxDepth = 64,
            Converters = new List<JsonConverter> { new StringEnumConverter(new CamelCaseNamingStrategy()) }
        };
        public static string Serialize(object value, bool pretty = false) => JsonConvert.SerializeObject(value, pretty ? Formatting.Indented : Formatting.None, Settings);
        public static T Deserialize<T>(string value) => JsonConvert.DeserializeObject<T>(value, Settings);
        public static T Clone<T>(T value) => value == null ? default(T) : Deserialize<T>(Serialize(value));
    }

    public enum LlmProviderKind { OpenAiCompatible, GeminiInteractions }
    [Serializable]
    public sealed class LlmProfile
    {
        public string Id = "default";
        public string Label = "默认模型";
        public LlmProviderKind Provider = LlmProviderKind.OpenAiCompatible;
        public string BaseUrl = "https://api.openai.com/v1";
        public string Model = "";
        public string SecretId = "llm.default";
        public bool ThinkingEnabled;
        public string ReasoningEffort = "medium";
        public double? Temperature;
        public int? OutputTokenLimit;
        public int TimeoutSeconds = 180;
        public bool WeakContext;
        public bool AllowUnauthenticated;
        public JObject ExtraParameters = new JObject();
    }

    [Serializable]
    public sealed class ChatAttachment
    {
        public string Id = Guid.NewGuid().ToString("N");
        public string Name = "附件";
        public string MimeType = "application/octet-stream";
        public long Size;
        public string StorageKey;
        public string ThumbnailKey;
        public string GeneratedImageTaskId;
        public string RemoteUrl;
        [JsonIgnore] public byte[] Data;
        [JsonIgnore] public bool IsImage => MimeType.StartsWith("image/", StringComparison.OrdinalIgnoreCase);
    }

    [Serializable]
    public sealed class ToolCall
    {
        public string Id = "";
        public string Name = "";
        public string Arguments = "{}";
        public JObject ProviderMetadata = new JObject();
    }

    [Serializable]
    public sealed class ChatMessage
    {
        public string Id = Guid.NewGuid().ToString("N");
        public string TurnId = "";
        public string Role = "user";
        public string Text = "";
        public string Translation;
        public string CreatedAt = DateTimeOffset.UtcNow.ToString("O");
        public string Status = "complete";
        public string Name;
        public string ToolCallId;
        public List<ChatAttachment> Attachments = new List<ChatAttachment>();
        public List<ToolCall> ToolCalls = new List<ToolCall>();
        public JObject ProviderMetadata = new JObject();
        public JObject TurnSnapshot;
        public List<DialogueSegment> Segments = new List<DialogueSegment>();
        [JsonIgnore] public bool IsUser => Role == "user";
        [JsonIgnore] public bool IsFailure => Status == "failed" || Status == "cancelled";
    }

    [Serializable]
    public sealed class ToolDefinition
    {
        public string Name = "";
        public string Description = "";
        public JObject Parameters = new JObject { ["type"] = "object", ["properties"] = new JObject() };
        public bool MutatesState;
        public bool RequiresUserConfirmation;
    }

    public sealed class LlmRequest
    {
        public LlmProfile Profile = new LlmProfile();
        [JsonIgnore] public string ApiKey = "";
        public string SystemPrompt = "";
        public List<ChatMessage> Messages = new List<ChatMessage>();
        public List<ToolDefinition> Tools = new List<ToolDefinition>();
        public bool Stream = true;
        public bool JsonMode;
        public string Purpose = "chat";
    }

    [Serializable]
    public sealed class TokenUsage
    {
        public long? InputTokens;
        public long? OutputTokens;
        public long? TotalTokens;
        public long? CachedInputTokens;
        public long? CacheCreationInputTokens;
        public long? ReasoningTokens;
    }

    public sealed class LlmDelta
    {
        public string Text = "";
        public ToolCall ToolCall;
        public TokenUsage Usage;
        public string Kind = "text";
    }

    public sealed class LlmResponse
    {
        public string Text = "";
        public List<ToolCall> ToolCalls = new List<ToolCall>();
        public TokenUsage Usage = new TokenUsage();
        public string FinishReason = "";
        public string ResponseId = "";
        public JObject ProviderMetadata = new JObject();
    }

    public interface ILlmProvider
    {
        Task<LlmResponse> GenerateAsync(LlmRequest request, Action<LlmDelta> onDelta, CancellationToken cancellationToken);
    }

    public interface ICredentialStore
    {
        Task<string> ReadAsync(string id, CancellationToken cancellationToken = default);
        Task WriteAsync(string id, string value, CancellationToken cancellationToken = default);
        Task DeleteAsync(string id, CancellationToken cancellationToken = default);
    }

    public sealed class ChatServiceException : Exception
    {
        public string Code { get; }
        public int? StatusCode { get; }
        public bool IsTransient { get; }
        public bool RequestMayHaveCompleted { get; }
        public ChatServiceException(string code, string message, int? statusCode = null, bool isTransient = false,
            bool requestMayHaveCompleted = false, Exception inner = null) : base(message, inner)
        { Code = code; StatusCode = statusCode; IsTransient = isTransient; RequestMayHaveCompleted = requestMayHaveCompleted; }
    }

    public enum SegmentKind { Narration, Dialogue, Translation }
    [Serializable]
    public sealed class DialogueSegment
    {
        public int Index;
        public SegmentKind Kind;
        public string CharacterId = "";
        public string Text = "";
        public string Translation;
        public List<PerformanceCue> Cues = new List<PerformanceCue>();
    }

    [Serializable]
    public sealed class PerformanceCue
    {
        public string Kind = "emotion";
        public string Name = "neutral";
        public float Intensity = 1;
        public float StartSeconds;
        public float DurationSeconds;
        public string CharacterId = "";
    }

    [Serializable]
    public sealed class LanguageSettings
    {
        public string Reply = "zh-CN";
        public string Narration = "zh-CN";
        public string Translation = "none";
        public bool IndependentTranslation = true;
        public bool ValidateLanguage = true;
    }

    [Serializable]
    public sealed class DiagnosticEntry
    {
        public string Timestamp = DateTimeOffset.UtcNow.ToString("O");
        public string Operation = "";
        public string Level = "info";
        public string Code = "";
        public long DurationMilliseconds;
        public TokenUsage Usage;
        public Dictionary<string, string> Properties = new Dictionary<string, string>();
    }
    public interface IChatDiagnostics { void Record(DiagnosticEntry entry); }

    public interface ICharacterPresentation
    {
        void OnTurnStarted(string characterId, string turnId);
        void OnText(string characterId, string turnId, IReadOnlyList<DialogueSegment> segments, bool complete);
        void OnPerformance(string characterId, string turnId, IReadOnlyList<PerformanceCue> cues);
        void OnSpeechLevel(string characterId, string turnId, float level, float normalizedProgress);
        void OnTurnStopped(string characterId, string turnId, string reason);
    }
}
