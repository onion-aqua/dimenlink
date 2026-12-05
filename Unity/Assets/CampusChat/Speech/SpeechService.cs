using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public sealed class TtsProviderRegistry
    {
        private readonly Dictionary<TtsProviderKind, ITtsProvider> providers = new Dictionary<TtsProviderKind, ITtsProvider>();
        private readonly object sync = new object();
        public void Register(TtsProviderKind kind, ITtsProvider provider)
        { if (provider == null) throw new ArgumentNullException(nameof(provider)); lock (sync) providers[kind] = provider; }
        public ITtsProvider Resolve(TtsProviderKind kind)
        { lock (sync) { if (providers.TryGetValue(kind, out var provider)) return provider; } throw new SpeechException(SpeechFailureKind.Unavailable, "所选语音服务尚未注册。"); }
        public static TtsProviderRegistry CreateHttp(SpeechHttpClient http)
        {
            var registry = new TtsProviderRegistry();
            registry.Register(TtsProviderKind.FishRest, new FishRestTtsProvider(http));
            registry.Register(TtsProviderKind.DashScope, new DashScopeTtsProvider(http));
            registry.Register(TtsProviderKind.GenericOpenAi, new GenericOpenAiTtsProvider(http));
            registry.Register(TtsProviderKind.MiMo, new MimoTtsProvider(http));
            registry.Register(TtsProviderKind.NativeCosy, new NativeCosyTtsProvider());
            return registry;
        }
    }

    /// <summary>One active playback, bounded ordered prefetch, explicit cancellation and replay of completed audio only.</summary>
    public sealed class SpeechService : IDisposable
    {
        private sealed class CachedSpeech { public SpeechRequest Request; public AudioResult Audio; }
        private readonly TtsProviderRegistry registry;
        private readonly ISpeechPlayback playback;
        private readonly SemaphoreSlim playbackGate = new SemaphoreSlim(1, 1);
        private readonly object sync = new object();
        private readonly List<CachedSpeech> cache = new List<CachedSpeech>();
        private readonly HashSet<TtsProviderKind> throttled = new HashSet<TtsProviderKind>();
        private CancellationTokenSource active;
        private long epoch;
        private long cacheBytes;
        private bool disposed;
        public int PrefetchLimit { get; set; } = 2;
        public int MaximumCachedSegments { get; set; } = 50;
        public long MaximumCacheBytes { get; set; } = AudioEnvelope.MaximumBytes;
        public event Action<SpeechEvent> Event;
        public int CachedSegmentCount { get { lock (sync) return cache.Count; } }
        public SpeechService(TtsProviderRegistry registry, ISpeechPlayback playback)
        { this.registry = registry ?? throw new ArgumentNullException(nameof(registry)); this.playback = playback ?? throw new ArgumentNullException(nameof(playback)); }

        public async Task PlayAsync(IReadOnlyList<SpeechRequest> requests, CancellationToken cancellationToken = default)
        {
            if (requests == null) throw new ArgumentNullException(nameof(requests));
            var immutable = new List<SpeechRequest>(requests.Count);
            foreach (var request in requests) immutable.Add((request ?? throw new ArgumentException("语音段落不能为空。")).Snapshot());
            ValidateScope(immutable);
            var run = Begin(cancellationToken); bool entered = false;
            var pending = new Dictionary<int,Task<AudioResult>>(); int next = 0, rejectionStreak = 0;
            try {
                await playbackGate.WaitAsync(run.Source.Token).ConfigureAwait(false); entered = true;
                EnsureCurrent(run); ClearCache();
                for (int index = 0; index < immutable.Count; index++) {
                    EnsureCurrent(run);
                    while (next < immutable.Count && pending.Count < Concurrency(immutable[next])) {
                        var request = immutable[next]; pending[next++] = PrepareAsync(request, run.Source.Token);
                    }
                    // A policy reduction cannot omit the next item; consumed results are removed below.
                    if (!pending.ContainsKey(index)) pending[index] = PrepareAsync(immutable[index], run.Source.Token);
                    AudioResult audio = null;
                    try {
                        audio = await WaitCancelable(pending[index], run.Source.Token).ConfigureAwait(false);
                        pending.Remove(index); EnsureCurrent(run);
                        audio.Envelope?.EnsureAudible();
                        Emit("prepared", immutable[index], run, false);
                        await PlayOneAsync(immutable[index], audio, run, false).ConfigureAwait(false);
                        EnsureCurrent(run); rejectionStreak = 0;
                        Cache(immutable[index], audio);
                    } catch (SpeechException error) {
                        if (error.Kind == SpeechFailureKind.RateLimited) lock (sync) throttled.Add(immutable[index].Profile.Provider);
                        if (error.Kind == SpeechFailureKind.InvalidAudio && error.Submission == SpeechSubmissionState.Completed) {
                            pending.Remove(index); Emit("skipped", immutable[index], run, false, error: error);
                            if (++rejectionStreak < 2) continue;
                        }
                        Emit("failed", immutable[index], run, false, error: error); throw;
                    } finally { audio?.Dispose(); }
                }
            } finally {
                // Even providers that ignore cancellation cannot leak a late audio result or resurrect this playback.
                run.Source.Cancel();
                foreach (var task in pending.Values) DisposeWhenComplete(task);
                if (entered) playbackGate.Release();
                Finish(run);
            }
        }
        public async Task ReplayAsync(string scopeId, string characterId, CancellationToken cancellationToken = default)
        {
            var run = Begin(cancellationToken); bool entered = false; var copy = new List<CachedSpeech>();
            try {
                await playbackGate.WaitAsync(run.Source.Token).ConfigureAwait(false); entered = true; EnsureCurrent(run);
                lock (sync) foreach (var item in cache) if (item.Request.ScopeId == scopeId && item.Request.CharacterId == characterId)
                    copy.Add(new CachedSpeech { Request = item.Request, Audio = item.Audio.Retain() });
                if (copy.Count == 0) throw new SpeechException(SpeechFailureKind.Unavailable, "当前角色没有可重播的已完成语音。");
                foreach (var item in copy) { EnsureCurrent(run); await PlayOneAsync(item.Request, item.Audio, run, true).ConfigureAwait(false); }
            } finally {
                foreach (var item in copy) item.Audio.Dispose();
                if (entered) playbackGate.Release(); Finish(run);
            }
        }
        private async Task<AudioResult> PrepareAsync(SpeechRequest request, CancellationToken ct)
        {
            ct.ThrowIfCancellationRequested();
            var audio = await registry.Resolve(request.Profile.Provider).SynthesizeAsync(request, ct).ConfigureAwait(false);
            if (audio == null) throw new SpeechException(SpeechFailureKind.InvalidAudio, "语音服务没有返回音频。", SpeechSubmissionState.Completed);
            if (ct.IsCancellationRequested) { audio.Dispose(); ct.ThrowIfCancellationRequested(); }
            return audio;
        }
        private async Task PlayOneAsync(SpeechRequest request, AudioResult audio, Run run, bool replay)
        {
            EnsureCurrent(run); bool started = false;
            var dispatch = new PerformanceTimeline(request.Cues);
            Action<SpeechProgress> progress = state => {
                if (!IsCurrent(run)) return;
                if (!started) { started = true; Emit("started", request, run, replay); }
                var due = dispatch.Advance(state.Seconds);
                if (due.Count > 0) Emit("performance", request, run, replay, state, due);
                Emit("progress", request, run, replay, state);
            };
            await WaitCancelable(playback.PlayAsync(audio, progress, run.Source.Token), run.Source.Token).ConfigureAwait(false);
            EnsureCurrent(run); Emit("completed", request, run, replay);
            if (request.Profile.Provider == TtsProviderKind.FishMcp && request.Profile.SentencePauseMs > 0)
                await Task.Delay(Math.Max(0, Math.Min(800, request.Profile.SentencePauseMs)), run.Source.Token).ConfigureAwait(false);
        }
        private int Concurrency(SpeechRequest request)
        { lock (sync) return request.Profile.Provider == TtsProviderKind.NativeCosy || throttled.Contains(request.Profile.Provider) ? 1 : Math.Max(1, Math.Min(4, PrefetchLimit)); }
        private void Cache(SpeechRequest request, AudioResult audio)
        {
            lock (sync) {
                if (disposed || audio.Bytes.Length > MaximumCacheBytes || MaximumCachedSegments < 1) return;
                cache.Add(new CachedSpeech { Request = PublicRequest(request), Audio = audio.Retain() }); cacheBytes += audio.Bytes.Length;
                while (cache.Count > MaximumCachedSegments || cacheBytes > MaximumCacheBytes) {
                    var old = cache[0]; cache.RemoveAt(0); cacheBytes -= old.Audio.Bytes.Length; old.Audio.Dispose();
                }
            }
        }
        public void Cancel()
        {
            lock (sync) { epoch++; active?.Cancel(); }
            playback.Stop();
        }
        public void ClearCache()
        { lock (sync) { foreach (var item in cache) item.Audio.Dispose(); cache.Clear(); cacheBytes = 0; } }
        private sealed class Run { public long Epoch; public CancellationTokenSource Source; }
        private Run Begin(CancellationToken cancellationToken)
        {
            Run run;
            lock (sync) {
                if (disposed) throw new ObjectDisposedException(nameof(SpeechService));
                active?.Cancel(); run = new Run { Epoch = ++epoch, Source = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken) }; active = run.Source;
            }
            playback.Stop(); return run;
        }
        private void Finish(Run run)
        { lock (sync) { if (ReferenceEquals(active, run.Source)) active = null; } run.Source.Dispose(); }
        private bool IsCurrent(Run run) { lock (sync) return !disposed && run.Epoch == epoch && !run.Source.IsCancellationRequested; }
        private void EnsureCurrent(Run run) { if (!IsCurrent(run)) throw new OperationCanceledException(run.Source.Token); }
        private void Emit(string kind, SpeechRequest request, Run run, bool replay, SpeechProgress progress = null, IReadOnlyList<PerformanceCue> cues = null, SpeechException error = null)
        {
            if (!IsCurrent(run)) return;
            Event?.Invoke(new SpeechEvent { Kind = kind, Request = PublicRequest(request), Progress = progress, Cues = cues, Error = error, IsReplay = replay });
        }
        private static SpeechRequest PublicRequest(SpeechRequest source)
        {
            return new SpeechRequest { ScopeId = source.ScopeId, CharacterId = source.CharacterId, TurnId = source.TurnId,
                SegmentId = source.SegmentId, OriginalOrdinal = source.OriginalOrdinal, Text = source.Text, Language = source.Language,
                Profile = ChatJson.Clone(source.Profile), Cues = ChatJson.Clone(source.Cues), Asmr = source.Asmr,
                CueDensity = source.CueDensity, EmotionIntensity = source.EmotionIntensity };
        }
        private static void ValidateScope(List<SpeechRequest> requests)
        {
            if (requests.Count == 0) return;
            var scope = requests[0].ScopeId; var turn = requests[0].TurnId; var ids = new HashSet<string>();
            foreach (var request in requests) {
                if (request.ScopeId != scope || request.TurnId != turn || !ids.Add(request.SegmentId)) throw new ArgumentException("同一次播放必须属于同一会话和轮次，且段落 ID 唯一。");
            }
        }
        private static async Task<T> WaitCancelable<T>(Task<T> task, CancellationToken ct)
        {
            var cancelled = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            using (ct.Register(() => cancelled.TrySetResult(true))) {
                if (await Task.WhenAny(task, cancelled.Task).ConfigureAwait(false) != task) { Observe(task); throw new OperationCanceledException(ct); }
                return await task.ConfigureAwait(false);
            }
        }
        private static async Task WaitCancelable(Task task, CancellationToken ct)
        {
            var cancelled = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            using (ct.Register(() => cancelled.TrySetResult(true))) {
                if (await Task.WhenAny(task, cancelled.Task).ConfigureAwait(false) != task) { Observe(task); throw new OperationCanceledException(ct); }
                await task.ConfigureAwait(false);
            }
        }
        private static void DisposeWhenComplete(Task<AudioResult> task)
        { task.ContinueWith(t => { if (t.Status == TaskStatus.RanToCompletion) t.Result?.Dispose(); else if (t.IsFaulted) { var ignored = t.Exception; } }, CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default); }
        private static void Observe(Task task)
        { task.ContinueWith(t => { var ignored = t.Exception; }, CancellationToken.None, TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default); }
        public void Dispose() { lock (sync) { if (disposed) return; disposed = true; } Cancel(); ClearCache(); }
    }

    public sealed class PerformanceTimeline
    {
        private readonly List<PerformanceCue> cues;
        private readonly HashSet<int> sent = new HashSet<int>();
        public PerformanceTimeline(IReadOnlyList<PerformanceCue> cues)
        {
            this.cues = cues == null ? new List<PerformanceCue>() : new List<PerformanceCue>(cues);
            this.cues.RemoveAll(cue => cue == null || float.IsNaN(cue.StartSeconds) || float.IsInfinity(cue.StartSeconds));
            this.cues.Sort((a,b) => a.StartSeconds.CompareTo(b.StartSeconds));
        }
        public IReadOnlyList<PerformanceCue> Advance(float seconds)
        {
            var result = new List<PerformanceCue>();
            if (float.IsNaN(seconds) || float.IsInfinity(seconds)) return result;
            for (int i = 0; i < cues.Count; i++) if (cues[i] != null && cues[i].StartSeconds <= seconds && sent.Add(i)) result.Add(cues[i]);
            return result;
        }
    }
}
