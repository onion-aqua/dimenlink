using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json;

namespace Campus.Chat
{
    public enum TtsProviderKind { FishRest, DashScope, GenericOpenAi, MiMo, FishMcp, NativeCosy }
    public enum SpeechFailureKind { Unavailable, InvalidConfiguration, Authentication, RateLimited, Transport, OutcomeUnknown, InvalidAudio, Protocol }
    public enum SpeechSubmissionState { NotSubmitted, Submitted, Completed }
    public enum SpeechCueDensity { Off, Sparse, Normal, Rich }

    [Serializable]
    public sealed class TtsProfile
    {
        public string Id = "default";
        public TtsProviderKind Provider = TtsProviderKind.GenericOpenAi;
        public string BaseUrl = "https://api.openai.com/v1";
        public string SecretId = "tts.default";
        public string Model = "";
        public string Voice = "";
        public string Format = "wav";
        public string Instructions = "";
        public string Latency = "normal";
        public double Speed = 1;
        public double Temperature = .7;
        public int TimeoutSeconds = 120;
        public int SampleRate = 24000;
        public double Pitch = 1;
        public int Volume = 50;
        public bool OptimizeInstructions;
        public bool AllowUnauthenticated;
        public bool MimoVoiceDesign;
        public int SentencePauseMs = 220;
    }

    public sealed class SpeechRequest
    {
        public string ScopeId = "";
        public string CharacterId = "";
        public string TurnId = "";
        public string SegmentId = "";
        public int OriginalOrdinal;
        public string Text = "";
        public string Language = "zh-CN";
        public TtsProfile Profile = new TtsProfile();
        [JsonIgnore] public string ApiKey = "";
        [JsonIgnore] public byte[] ReferenceAudio;
        public string ReferenceMimeType = "audio/wav";
        public bool Asmr;
        public float EmotionIntensity = 1;
        public SpeechCueDensity CueDensity = SpeechCueDensity.Normal;
        public List<PerformanceCue> Cues = new List<PerformanceCue>();

        public SpeechRequest Snapshot()
        {
            return new SpeechRequest {
                ScopeId = ScopeId, CharacterId = CharacterId, TurnId = TurnId,
                SegmentId = SegmentId, OriginalOrdinal = OriginalOrdinal,
                Text = Text ?? "", Language = Language, Profile = ChatJson.Clone(Profile),
                ApiKey = ApiKey, ReferenceAudio = ReferenceAudio == null ? null : (byte[])ReferenceAudio.Clone(),
                ReferenceMimeType = ReferenceMimeType, Asmr = Asmr, EmotionIntensity = EmotionIntensity,
                CueDensity = CueDensity, Cues = ChatJson.Clone(Cues) ?? new List<PerformanceCue>()
            };
        }
    }

    public sealed class SpeechException : Exception
    {
        public SpeechFailureKind Kind { get; }
        public SpeechSubmissionState Submission { get; }
        public int? StatusCode { get; }
        public SpeechException(SpeechFailureKind kind, string message,
            SpeechSubmissionState submission = SpeechSubmissionState.NotSubmitted, int? statusCode = null, Exception inner = null)
            : base(message, inner) { Kind = kind; Submission = submission; StatusCode = statusCode; }
    }

    public sealed class AudioResult : IDisposable
    {
        public byte[] Bytes { get; private set; }
        public string Format { get; }
        public AudioEnvelope Envelope { get; }
        public string Provider { get; }
        public SpeechSubmissionState Submission { get; }
        public bool IsDisposed => Bytes == null;
        public AudioResult(byte[] bytes, string provider = "", SpeechSubmissionState submission = SpeechSubmissionState.Completed)
        {
            Format = AudioEnvelope.DetectFormat(bytes);
            if (Format == null) throw new SpeechException(SpeechFailureKind.InvalidAudio, "返回内容不是可识别的音频。", submission);
            if (bytes.Length > AudioEnvelope.MaximumBytes) throw new SpeechException(SpeechFailureKind.InvalidAudio, "音频超过 64 MiB 限制。", submission);
            Bytes = bytes;
            Provider = provider;
            Submission = submission;
            if (Format == "wav") Envelope = AudioEnvelope.FromWave(bytes);
        }
        private AudioResult(AudioResult source)
        {
            Bytes = source.Bytes ?? throw new ObjectDisposedException(nameof(AudioResult));
            Format = source.Format; Envelope = source.Envelope; Provider = source.Provider; Submission = source.Submission;
        }
        public AudioResult Retain() => new AudioResult(this);
        public void Dispose() { Bytes = null; }
    }

    public interface ITtsProvider
    {
        Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken);
    }
    public sealed class SpeechProgress
    {
        public float Seconds;
        public float NormalizedProgress;
        public float Level;
    }
    public interface ISpeechPlayback
    {
        Task PlayAsync(AudioResult audio, Action<SpeechProgress> progress, CancellationToken cancellationToken);
        void Stop();
    }
    public sealed class SpeechEvent
    {
        public string Kind;
        public SpeechRequest Request;
        public SpeechProgress Progress;
        public IReadOnlyList<PerformanceCue> Cues;
        public SpeechException Error;
        public bool IsReplay;
    }
    public interface INativeSpeechCapability : ITtsProvider
    {
        bool IsAvailable { get; }
        string UnavailableReason { get; }
        IReadOnlyList<string> SupportedLanguages { get; }
    }
    public sealed class NativeCosyTtsProvider : ITtsProvider
    {
        public INativeSpeechCapability Capability { get; set; }
        public Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var capability = Capability;
            if (capability == null || !capability.IsAvailable)
                throw new SpeechException(SpeechFailureKind.Unavailable, capability?.UnavailableReason ?? "尚未注册 Android CosyVoice 运行库与模型。");
            var language = SpeechText.NormalizeLanguage(request.Language);
            if (!Contains(capability.SupportedLanguages, language))
                throw new SpeechException(SpeechFailureKind.Unavailable, "本地语音引擎不支持当前语言。");
            return capability.SynthesizeAsync(request, cancellationToken);
        }
        private static bool Contains(IReadOnlyList<string> values, string value)
        { if (values != null) foreach (var item in values) if (item == value) return true; return false; }
    }
}
