#if UNITY_5_3_OR_NEWER
using System;
using System.Collections;
using System.Collections.Concurrent;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using UnityEngine;
using UnityEngine.Networking;

namespace Campus.Chat
{
    [RequireComponent(typeof(AudioSource))]
    public sealed class UnitySpeechPlayback : MonoBehaviour, ISpeechPlayback
    {
        private sealed class PlaybackJob
        {
            public long Id;
            public AudioResult Audio;
            public CancellationToken Cancellation;
            public CancellationTokenRegistration Registration;
            public Action<SpeechProgress> Progress;
            public TaskCompletionSource<bool> Completion;
            public AudioClip Clip;
            public UnityWebRequest Download;
            public string TemporaryPath;
            public Task FileWrite;
            public bool Finished;
        }
        private readonly ConcurrentQueue<Action> commands = new ConcurrentQueue<Action>();
        private readonly object lifecycle = new object();
        private AudioSource source;
        private PlaybackJob current;
        private long sequence;
        private volatile bool unavailable = true;
        private string temporaryDirectory;
        private void Awake()
        {
            temporaryDirectory = Path.Combine(Application.temporaryCachePath, "CampusChatSpeech");
            source = GetComponent<AudioSource>(); source.playOnAwake = false; source.loop = false;
            source.spatialBlend = 0; source.pitch = 1;
        }
        private void OnEnable() { lock (lifecycle) unavailable = false; }
        private void Update()
        { while (commands.TryDequeue(out var command)) command(); }
        public Task PlayAsync(AudioResult audio, Action<SpeechProgress> progress, CancellationToken cancellationToken)
        {
            if (audio == null || audio.IsDisposed) throw new ArgumentException("音频不存在或已释放。", nameof(audio));
            cancellationToken.ThrowIfCancellationRequested();
            lock (lifecycle) {
                if (unavailable) return Task.FromException(new SpeechException(SpeechFailureKind.Unavailable, "语音播放器未启用。"));
                var job = new PlaybackJob { Id = Interlocked.Increment(ref sequence), Audio = audio.Retain(), Progress = progress,
                    Cancellation = cancellationToken, Completion = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously) };
                job.Registration = cancellationToken.Register(() => commands.Enqueue(() => Finish(job, null, true)));
                commands.Enqueue(() => {
                    if (job.Finished) return;
                    if (unavailable || !isActiveAndEnabled || job.Cancellation.IsCancellationRequested) { Finish(job, null, true); return; }
                    if (current != null) Finish(current, null, true);
                    current = job; StartCoroutine(PlayRoutine(job));
                });
                return job.Completion.Task;
            }
        }
        public void Stop()
        {
            long upTo = Interlocked.Read(ref sequence);
            commands.Enqueue(() => { if (current != null && current.Id <= upTo) Finish(current, null, true); });
        }
        private IEnumerator PlayRoutine(PlaybackJob job)
        {
            AudioEnvelope envelope = job.Audio.Envelope;
            if (job.Audio.Format == "wav") {
                var bytes = job.Audio.Bytes;
                var decode = Task.Run(() => AudioEnvelope.DecodeWave(bytes), job.Cancellation);
                decode.ContinueWith(task => { var ignored = task.Exception; }, CancellationToken.None, TaskContinuationOptions.OnlyOnFaulted, TaskScheduler.Default);
                while (!decode.IsCompleted && !Cancelled(job)) yield return null;
                if (Cancelled(job)) yield break;
                if (decode.IsFaulted) { Finish(job, decode.Exception.GetBaseException()); yield break; }
                if (decode.IsCanceled) { Finish(job, null, true); yield break; }
                var pcm = decode.Result;
                try {
                    job.Clip = AudioClip.Create("Chat speech", pcm.Samples.Length / pcm.Channels, pcm.Channels, pcm.SampleRate, false);
                    if (!job.Clip.SetData(pcm.Samples, 0)) throw new SpeechException(SpeechFailureKind.InvalidAudio, "Unity 无法写入语音采样。", SpeechSubmissionState.Completed);
                } catch (Exception error) { Finish(job, error); yield break; }
            } else {
                AudioType type = job.Audio.Format == "mp3" ? AudioType.MPEG : job.Audio.Format == "ogg" ? AudioType.OGGVORBIS : AudioType.UNKNOWN;
                if (type == AudioType.UNKNOWN) { Finish(job, new SpeechException(SpeechFailureKind.Unavailable, "当前 Unity 播放器支持 WAV/MP3/OGG，请在语音服务中选择相应格式。", SpeechSubmissionState.Completed)); yield break; }
                var bytes = job.Audio.Bytes;
                job.TemporaryPath = Path.Combine(temporaryDirectory, Guid.NewGuid().ToString("N") + "." + job.Audio.Format);
                var path = job.TemporaryPath;
                job.FileWrite = Task.Run(() => { job.Cancellation.ThrowIfCancellationRequested(); Directory.CreateDirectory(temporaryDirectory); File.WriteAllBytes(path, bytes); }, job.Cancellation);
                while (!job.FileWrite.IsCompleted && !Cancelled(job)) yield return null;
                if (Cancelled(job)) yield break;
                if (job.FileWrite.IsFaulted) { Finish(job, new SpeechException(SpeechFailureKind.InvalidAudio, "无法写入临时语音文件。", SpeechSubmissionState.Completed)); yield break; }
                if (job.FileWrite.IsCanceled) { Finish(job, null, true); yield break; }
                try {
                    job.Download = UnityWebRequestMultimedia.GetAudioClip(new Uri(path).AbsoluteUri, type);
                    ((DownloadHandlerAudioClip)job.Download.downloadHandler).streamAudio = false;
                    job.Download.SendWebRequest();
                } catch (Exception error) { Finish(job, error); yield break; }
                while (!Cancelled(job) && !job.Download.isDone) yield return null;
                if (Cancelled(job)) yield break;
                if (job.Download.result != UnityWebRequest.Result.Success) { Finish(job, new SpeechException(SpeechFailureKind.InvalidAudio, "Unity 无法解码语音文件。", SpeechSubmissionState.Completed)); yield break; }
                try {
                    job.Clip = DownloadHandlerAudioClip.GetContent(job.Download);
                    if (job.Clip == null || job.Clip.samples <= 0 || (long)job.Clip.samples * job.Clip.channels > AudioEnvelope.MaximumBytes / 4)
                        throw new SpeechException(SpeechFailureKind.InvalidAudio, "解码音频为空或超过限制。", SpeechSubmissionState.Completed);
                    var samples = new float[job.Clip.samples * job.Clip.channels];
                    if (!job.Clip.GetData(samples, 0)) throw new SpeechException(SpeechFailureKind.InvalidAudio, "无法读取音频采样。", SpeechSubmissionState.Completed);
                    envelope = AudioEnvelope.FromSamples(samples, job.Clip.channels, job.Clip.frequency);
                } catch (Exception error) { Finish(job, error); yield break; }
            }
            try { envelope?.EnsureAudible(); }
            catch (Exception error) { Finish(job, error); yield break; }
            if (Cancelled(job)) yield break;
            source.clip = job.Clip; source.pitch = 1; source.Play();
            if (!source.isPlaying) { Finish(job, new SpeechException(SpeechFailureKind.Unavailable, "Unity 音频输出未启动。", SpeechSubmissionState.Completed)); yield break; }
            try { job.Progress?.Invoke(new SpeechProgress()); }
            catch (Exception error) { Finish(job, error); yield break; }
            yield return null;
            while (!Cancelled(job) && source.isPlaying) {
                float seconds = (float)source.timeSamples / job.Clip.frequency;
                try { job.Progress?.Invoke(new SpeechProgress { Seconds = seconds, Level = envelope?.ValueAt(seconds) ?? 0,
                    NormalizedProgress = job.Clip.samples <= 0 ? 0 : Mathf.Clamp01((float)source.timeSamples / job.Clip.samples) }); }
                catch (Exception error) { Finish(job, error); yield break; }
                yield return null;
            }
            if (Cancelled(job)) yield break;
            try { job.Progress?.Invoke(new SpeechProgress { Seconds = job.Clip.length, NormalizedProgress = 1, Level = 0 }); }
            catch (Exception error) { Finish(job, error); yield break; }
            Finish(job);
        }
        private bool Cancelled(PlaybackJob job)
        {
            if (job.Finished) return true;
            if (job.Cancellation.IsCancellationRequested || unavailable || current != job) { Finish(job, null, true); return true; }
            return false;
        }
        private void Finish(PlaybackJob job, Exception error = null, bool cancelled = false)
        {
            if (job.Finished) return; job.Finished = true;
            if (current == job) { source.Stop(); source.clip = null; current = null; }
            if (job.Download != null) { job.Download.Abort(); job.Download.Dispose(); job.Download = null; }
            if (job.Clip != null) Destroy(job.Clip);
            job.Registration.Dispose(); job.Audio.Dispose();
            var path = job.TemporaryPath;
            if (path != null) {
                if (job.FileWrite != null && !job.FileWrite.IsCompleted) job.FileWrite.ContinueWith(task => { var ignored = task.Exception; DeleteTemporary(path); }, TaskScheduler.Default);
                else DeleteTemporary(path);
            }
            if (cancelled) job.Completion.TrySetCanceled();
            else if (error != null) job.Completion.TrySetException(error);
            else job.Completion.TrySetResult(true);
        }
        private static void DeleteTemporary(string path) { try { if (File.Exists(path)) File.Delete(path); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
        private void OnDisable()
        {
            lock (lifecycle) {
                unavailable = true;
                if (current != null) Finish(current, null, true);
                while (commands.TryDequeue(out var command)) command();
            }
        }
        private void OnDestroy() { OnDisable(); }
    }
}
#endif
