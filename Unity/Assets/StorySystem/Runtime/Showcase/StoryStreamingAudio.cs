using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    internal sealed class StoryStreamingAudio : IDisposable
    {
        internal sealed class Request
        {
            internal string Id, NodeId;
            internal int SampleRate, Channels, InitialBufferMilliseconds;
            internal Action<string, string, int, int, int> Report;
        }

        const int ClipSeconds = 120;
        const int MaxSpeechSeconds = 60;
        const int InitialBufferMilliseconds = 180;
        const int RebufferStepMilliseconds = 80;
        const int MaxBufferMilliseconds = 500;
        const int StableSeconds = 3;
        const int ReadIdleMilliseconds = 12000;

        // FMOD primes its decoder synchronously on this platform. Learn the device's actual
        // startup demand independently of the network buffer and stop waiting at EOF.
        static int primingRate, primingFrames;
        readonly string streamId;
        readonly bool diagnostics;
        readonly long origin = Stopwatch.GetTimestamp();
        readonly Sample[] reads, renders;
        int readSamples, renderSamples;
        struct Sample
        {
            internal long Tick;
            internal int Requested, Ready, Consumed, Threshold;
            internal bool End;
        }
        void Trace(Sample[] samples, ref int total, int request, int ready, int count, int target, bool end)
        {
            if (!diagnostics || total >= samples.Length) return;
            samples[total] = new Sample { Tick = Stopwatch.GetTimestamp(), Requested = request,
                Ready = ready, Consumed = count, Threshold = target, End = end };
            Volatile.Write(ref total, total + 1);
        }

        readonly int sampleRate, sourceChannels, initialFrames;
        readonly bool predictiveBuffer;
        readonly float[] buffer;
        readonly Action<string, string, int, int, int> report;
        int framesRead, framesWritten, framesRendered, underflowFrames;
        int bufferTargetMilliseconds, observedGapMilliseconds, stableFrames;
        int firstSpeechFrame = -1, lastSpeechFrame;
        int peakBufferedFrames, maxReadGapMs, underrunEpisodes, renderCalls;
        long renderTicks;
        bool rebuffering = true, producerDone, cancelled, started, underflowing;
        string readFailure;
        AudioClip clip;

        internal bool Finished { get; private set; }
        internal string NodeId { get; }

        internal static bool CanRead(string streamId, int sampleRate, int channels) =>
            Guid.TryParseExact(streamId, "D", out _) && sampleRate is >= 8000 and <= 48000 && channels is 1 or 2;

        internal StoryStreamingAudio(Request request)
        {
            streamId = request.Id;
            diagnostics = File.Exists(Path.Combine(Application.persistentDataPath, "campus-pcm", "diagnostics"));
            if (diagnostics) { reads = new Sample[160]; renders = new Sample[256]; }
            NodeId = request.NodeId;
            sampleRate = request.SampleRate;
            sourceChannels = request.Channels;
            report = request.Report;
            predictiveBuffer = request.InitialBufferMilliseconds > 0;
            bufferTargetMilliseconds = predictiveBuffer
                ? Math.Clamp(request.InitialBufferMilliseconds, InitialBufferMilliseconds, 300) : InitialBufferMilliseconds;
            initialFrames = sampleRate * bufferTargetMilliseconds / 1000;
            buffer = new float[sampleRate * 2];
            if (diagnostics)
            {
                long elapsedMs = -1;
#if UNITY_ANDROID && !UNITY_EDITOR
                using (var clock = new AndroidJavaClass("android.os.SystemClock"))
                    elapsedMs = clock.CallStatic<long>("elapsedRealtime");
#endif
                AudioSettings.GetDSPBufferSize(out int dsp, out int blocks);
                UnityEngine.Debug.Log($"PCM_TRACE stream={streamId} stage=open at_elapsed_ms={elapsedMs} dsp={dsp} blocks={blocks} rate={sampleRate} initial={initialFrames} learned={primingFrames}");
            }
            var path = Path.Combine(Application.persistentDataPath, "campus-pcm", streamId + ".pcm");
            _ = Task.Run(() => Fill(path, Path.ChangeExtension(path, ".end")));
        }

        internal AudioClip OpenClip()
        {
            if (Finished || Volatile.Read(ref readFailure) != null ||
                Volatile.Read(ref framesWritten) < Math.Max(initialFrames, primingRate == sampleRate ? primingFrames : 0) && !Volatile.Read(ref producerDone))
                return null;
            if (Volatile.Read(ref framesWritten) == 0) return null;
            return clip ??= AudioClip.Create(streamId, sampleRate * ClipSeconds, 1, sampleRate, true, Render)
                ?? throw new InvalidOperationException("Unity failed to create the PCM stream.");
        }

        void Fill(string pcmPath, string endPath)
        {
            var idle = Stopwatch.StartNew();
            int frameSize = sourceChannels * sizeof(short);
            var bytes = new byte[8192];
            int bytesRead = 0, written = 0;
            bool waitingForData = false;
            long? expectedBytes = null;
            FileStream pcm = null;
            try
            {
                while (!Volatile.Read(ref cancelled))
                {
                    if (expectedBytes == null && File.Exists(endPath))
                    {
                        string ending = File.ReadAllText(endPath).Trim();
                        if (!ending.StartsWith("ok ", StringComparison.Ordinal) ||
                            !long.TryParse(ending.Substring(3), NumberStyles.None, CultureInfo.InvariantCulture, out long count) ||
                            count <= 0 || count % frameSize != 0 || count > (long)sampleRate * MaxSpeechSeconds * frameSize)
                            throw new InvalidDataException("pcm_stream_incomplete");
                        expectedBytes = count;
                    }
                    if (pcm == null && File.Exists(pcmPath))
                        pcm = new FileStream(pcmPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete, 4096);

                    long available = (pcm?.Length ?? 0) - bytesRead;
                    long fileBytes = bytesRead + available;
                    if (expectedBytes.HasValue && fileBytes != expectedBytes.Value ||
                        fileBytes > (long)sampleRate * MaxSpeechSeconds * frameSize)
                        throw new InvalidDataException("pcm_stream_length");
                    if (bytesRead == expectedBytes)
                    {
                        Volatile.Write(ref producerDone, true);
                        return;
                    }
                    int space = buffer.Length - (written - Volatile.Read(ref framesRead));
                    int frames = (int)Math.Min(available / frameSize, Math.Min(space, bytes.Length / frameSize));
                    if (frames > 0)
                    {
                        if (waitingForData)
                        {
                            int gap = (int)idle.ElapsedMilliseconds;
                            Volatile.Write(ref maxReadGapMs, Math.Max(maxReadGapMs, gap));
                            int previous = Volatile.Read(ref observedGapMilliseconds);
                            Volatile.Write(ref observedGapMilliseconds,
                                (previous * 3 + Math.Min(gap, MaxBufferMilliseconds)) / 4);
                        }
                        waitingForData = false;
                        int count = frames * frameSize;
                        int offset = 0;
                        while (offset < count)
                        {
                            int read = pcm.Read(bytes, offset, count - offset);
                            if (read == 0) throw new EndOfStreamException();
                            offset += read;
                        }
                        for (int index = 0; index < count; index += frameSize)
                        {
                            int left = (short)(bytes[index] | bytes[index + 1] << 8);
                            int right = sourceChannels == 2
                                ? (short)(bytes[index + 2] | bytes[index + 3] << 8) : left;
                            buffer[written++ % buffer.Length] = (left + right) / 65536f;
                        }
                        bytesRead += count;
                        Volatile.Write(ref peakBufferedFrames,
                            Math.Max(peakBufferedFrames, written - Volatile.Read(ref framesRead)));
                        Volatile.Write(ref framesWritten, written);
                        Trace(reads, ref readSamples, count, written - Volatile.Read(ref framesRead), frames, 0, false);
                        idle.Restart();
                    }
                    else
                    {
                        waitingForData = space > 0 && written > 0;
                        if (space == 0) idle.Restart();
                        else if (idle.ElapsedMilliseconds >= ReadIdleMilliseconds)
                            throw new InvalidDataException("pcm_stream_timeout");
                        Thread.Sleep(20);
                    }
                }
            }
            catch (InvalidDataException error)
            {
                Volatile.Write(ref readFailure, error.Message);
            }
            catch (IOException)
            {
                Volatile.Write(ref readFailure, "pcm_stream_read");
            }
            catch (UnauthorizedAccessException)
            {
                Volatile.Write(ref readFailure, "pcm_stream_read");
            }
            finally
            {
                pcm?.Dispose();
            }
        }

        // Unity drives this callback on its audio thread. File reads and completion callbacks stay outside it.
        void Render(float[] output)
        {
            long began = Stopwatch.GetTimestamp();
            int read = Volatile.Read(ref framesRead);
            int ready = Volatile.Read(ref framesWritten) - read;
            bool ended = Volatile.Read(ref producerDone);
            bool canRead = !Volatile.Read(ref cancelled) && Volatile.Read(ref readFailure) == null;
            int required = rebuffering
                ? Math.Max(sampleRate * bufferTargetMilliseconds / 1000, output.Length) : output.Length;
            int count = canRead && (ready >= required || ended) ? Math.Min(ready, output.Length) : 0;
            if (canRead && !ended && !rebuffering && count == 0)
                count = Math.Min(ready, output.Length);
            for (int i = 0; i < count; i++)
            {
                float sample = buffer[(read + i) % buffer.Length];
                output[i] = sample;
                if (firstSpeechFrame < 0 && sample != 0f)
                    Volatile.Write(ref firstSpeechFrame, framesRendered + i);
            }
            Trace(renders, ref renderSamples, output.Length, ready, count, required, ended);
            Array.Clear(output, count, output.Length - count);
            if (count > 0)
            {
                Volatile.Write(ref lastSpeechFrame, framesRendered + count);
                Volatile.Write(ref framesRead, read + count);
                if (count == output.Length)
                {
                    rebuffering = false;
                    if (predictiveBuffer && (stableFrames += count) >= sampleRate * StableSeconds)
                    {
                        bufferTargetMilliseconds = Math.Max(InitialBufferMilliseconds, bufferTargetMilliseconds - 40);
                        stableFrames = 0;
                    }
                }
            }
            if (canRead && !ended && count < output.Length)
            {
                if (!underflowing) Interlocked.Increment(ref underrunEpisodes);
                underflowing = true;
                Interlocked.Add(ref underflowFrames, output.Length - count);
                if (!rebuffering)
                {
                    int recovery = bufferTargetMilliseconds + RebufferStepMilliseconds;
                    if (predictiveBuffer) recovery = Math.Max(recovery, Volatile.Read(ref observedGapMilliseconds) * 2);
                    bufferTargetMilliseconds = Math.Min(MaxBufferMilliseconds, recovery);
                }
                stableFrames = 0;
                rebuffering = true;
            }
            else underflowing = false;
            framesRendered += output.Length;
            Interlocked.Increment(ref renderCalls);
            Interlocked.Add(ref renderTicks, Stopwatch.GetTimestamp() - began);
        }

        internal void ReportSourceStarted()
        {
            // Create/Play may request several decoder blocks before the first player update.
            int rendered = Volatile.Read(ref framesRendered);
            if (rendered > 0)
            {
                primingFrames = Math.Min(buffer.Length, rendered);
                primingRate = sampleRate;
            }
            Send("speechStreamAudioSourceStarted", null);
        }

        void WriteTrace(string stage, Sample[] samples, int length)
        {
            // Flush outside the audio thread. One short line per batch keeps logcat records intact.
            for (int offset = 0; offset < length; offset += 20)
            {
                var line = new System.Text.StringBuilder();
                for (int i = offset; i < Math.Min(offset + 20, length); i++)
                {
                    var point = samples[i];
                    long micros = (point.Tick - origin) * 1000000 / Stopwatch.Frequency;
                    line.Append($" {micros},{point.Requested},{point.Ready},{point.Consumed},{point.Threshold},{(point.End ? 1 : 0)}");
                }
                UnityEngine.Debug.Log($"PCM_TRACE stream={streamId} stage={stage} offset={offset}{line}");
            }
        }

        internal void Observe(AudioSource source)
        {
            if (Finished) return;
            string failure = Volatile.Read(ref readFailure);
            if (source != null)
            {
                int position = source.timeSamples;
                int first = Volatile.Read(ref firstSpeechFrame);
                if (!started && first >= 0 && position > first)
                {
                    started = true;
                    Send("speechStreamStarted", null);
                }
                if (failure == null && Volatile.Read(ref producerDone) &&
                    Volatile.Read(ref framesRead) == Volatile.Read(ref framesWritten) &&
                    position >= Volatile.Read(ref lastSpeechFrame))
                {
                    if (!started)
                    {
                        Fail("pcm_stream_silence");
                        return;
                    }
                    Finished = true;
                    Send("speechStreamCompleted", null);
                    return;
                }
                if (!source.isPlaying) failure ??= "pcm_stream_audio_stopped";
            }
            if (failure != null) Fail(failure);
        }

        internal void Fail(string error)
        {
            if (Finished) return;
            Finished = true;
            Volatile.Write(ref cancelled, true);
            Send("speechStreamFailed", error);
        }

        void Send(string type, string error)
        {
            if (type is "speechStreamCompleted" or "speechStreamFailed")
            {
                if (diagnostics)
                {
                    WriteTrace("read", reads, Volatile.Read(ref readSamples));
                    WriteTrace("render", renders, Volatile.Read(ref renderSamples));
                }
                double renderMs = (double)Interlocked.Read(ref renderTicks) * 1000 / Stopwatch.Frequency;
                UnityEngine.Debug.Log($"PCM_BUFFER_RESULT stream={streamId} type={type} " +
                    $"initial_frames={initialFrames} peak_frames={Volatile.Read(ref peakBufferedFrames)} " +
                    $"max_reader_gap_ms={Volatile.Read(ref maxReadGapMs)} underrun_episodes={Volatile.Read(ref underrunEpisodes)} " +
                    $"underrun_frames={Volatile.Read(ref underflowFrames)} callbacks={Volatile.Read(ref renderCalls)} " +
                    $"callback_cpu_ms={renderMs.ToString("F3", CultureInfo.InvariantCulture)}");
            }
            report(type, error, Volatile.Read(ref framesWritten),
                Volatile.Read(ref framesRead), Volatile.Read(ref underflowFrames));
        }

        public void Dispose()
        {
            Volatile.Write(ref cancelled, true);
            if (clip != null) Object.Destroy(clip);
            clip = null;
        }
    }
}
