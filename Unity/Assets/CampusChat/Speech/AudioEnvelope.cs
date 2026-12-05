using System;
using System.Collections.Generic;

namespace Campus.Chat
{
    public sealed class WavePcmData
    {
        public float[] Samples;
        public int SampleRate;
        public int Channels;
        public double Duration => (double)Samples.Length / Channels / SampleRate;
    }

    public sealed class AudioEnvelope
    {
        public const int MaximumBytes = 64 * 1024 * 1024;
        public const int MaximumDurationSeconds = 600;
        public float[] Values { get; private set; }
        public float[] RawRms { get; private set; }
        public double DurationSeconds { get; private set; }
        public double FrameSeconds { get; private set; }
        public int SampleRate { get; private set; }
        public int Channels { get; private set; }

        public float ValueAt(double seconds)
        {
            if (double.IsNaN(seconds) || seconds < 0 || seconds >= DurationSeconds || Values.Length == 0) return 0;
            var index = seconds / FrameSeconds;
            int low = Math.Min((int)index, Values.Length - 1), high = Math.Min(low + 1, Values.Length - 1);
            return Values[low] + (Values[high] - Values[low]) * (float)(index - low);
        }
        public void EnsureAudible()
        {
            foreach (var value in RawRms) if (value >= .000015f) return;
            throw Invalid("音频几乎完全静音。");
        }
        public static AudioEnvelope FromWave(byte[] bytes)
        {
            var pcm = DecodeWave(bytes);
            return FromSamples(pcm.Samples, pcm.Channels, pcm.SampleRate);
        }
        public static AudioEnvelope FromSamples(float[] samples, int channels, int sampleRate, double frameSeconds = .02)
        {
            if (samples == null || channels < 1 || channels > 8 || sampleRate < 8000 || sampleRate > 192000 || samples.Length == 0 || samples.Length % channels != 0)
                throw Invalid("音频采样参数无效。");
            int frames = samples.Length / channels;
            if (frames > (long)sampleRate * MaximumDurationSeconds || samples.Length > MaximumBytes / sizeof(float)) throw Invalid("解码音频超过处理限制。");
            if (double.IsNaN(frameSeconds) || frameSeconds <= 0 || frameSeconds > 1) throw new ArgumentOutOfRangeException(nameof(frameSeconds));
            int window = Math.Max(1, (int)Math.Round(sampleRate * frameSeconds)), count = (frames + window - 1) / window;
            var raw = new float[count];
            for (int w = 0; w < count; w++)
            {
                int start = w * window * channels, end = Math.Min(samples.Length, start + window * channels);
                double sum = 0;
                for (int i = start; i < end; i++)
                {
                    if (float.IsNaN(samples[i]) || float.IsInfinity(samples[i])) throw Invalid("音频含有非有限采样值。");
                    sum += (double)samples[i] * samples[i];
                }
                raw[w] = (float)Math.Sqrt(sum / (end - start));
            }
            var sorted = (float[])raw.Clone(); Array.Sort(sorted);
            float peak = Math.Max(.0001f, sorted[(int)((sorted.Length - 1) * .95)]);
            float noise = Math.Min(peak * .35f, sorted[(int)((sorted.Length - 1) * .12)] * .8f);
            var values = new float[count];
            for (int i = 0; i < count; i++) values[i] = Clamp((raw[i] - noise) / Math.Max(.0001f, peak - noise));
            return new AudioEnvelope { Values = values, RawRms = raw, DurationSeconds = (double)frames / sampleRate,
                FrameSeconds = (double)window / sampleRate, SampleRate = sampleRate, Channels = channels };
        }
        public static string DetectFormat(byte[] bytes)
        {
            if (bytes == null || bytes.Length < 4) return null;
            if (bytes.Length >= 12 && Tag(bytes, 0, "RIFF") && Tag(bytes, 8, "WAVE")) return "wav";
            if (Tag(bytes, 0, "OggS")) return "ogg";
            if (Tag(bytes, 0, "fLaC")) return "flac";
            if (Tag(bytes, 0, "ID3") || bytes[0] == 0xff && (bytes[1] & 0xe0) == 0xe0 && (bytes[1] & 0x06) != 0) return "mp3";
            if (bytes.Length >= 12 && Tag(bytes, 4, "ftyp")) return "m4a";
            return null;
        }
        public static WavePcmData DecodeWave(byte[] bytes)
        {
            if (bytes == null || bytes.Length < 44 || bytes.Length > MaximumBytes || !Tag(bytes, 0, "RIFF") || !Tag(bytes, 8, "WAVE")) throw Invalid("无效 WAV 文件。");
            long end = U32(bytes, 4) + 8L;
            if (end > bytes.Length || end < 44) throw Invalid("WAV 长度声明与文件不符。");
            int format = 0, channels = 0, rate = 0, bits = 0, block = 0, dataStart = -1, length = 0;
            uint byteRate = 0;
            for (long offset = 12; offset + 8 <= end;)
            {
                int at = (int)offset; uint size = U32(bytes, at + 4); long body = offset + 8;
                if (body + size > end) throw Invalid("WAV 数据块截断。");
                if (Tag(bytes, at, "fmt "))
                {
                    if (size < 16) throw Invalid("WAV fmt 数据块不完整。");
                    int f = (int)body; format = U16(bytes, f); channels = U16(bytes, f + 2);
                    uint declaredRate = U32(bytes, f + 4); if (declaredRate > int.MaxValue) throw Invalid("WAV 采样率无效。");
                    rate = (int)declaredRate; byteRate = U32(bytes, f + 8); block = U16(bytes, f + 12); bits = U16(bytes, f + 14);
                }
                else if (Tag(bytes, at, "data"))
                { if (dataStart >= 0) throw Invalid("WAV 存在重复 data 数据块。"); dataStart = (int)body; length = (int)size; }
                offset = body + size + (size & 1);
            }
            if (channels < 1 || channels > 8 || rate < 8000 || rate > 192000 || dataStart < 0 || length == 0 ||
                !(format == 1 && (bits == 8 || bits == 16 || bits == 24 || bits == 32) || format == 3 && bits == 32) ||
                block != channels * (bits / 8) || byteRate != (long)rate * block || length % block != 0)
                throw Invalid("WAV 编码或采样参数不受支持。");
            long frames = length / block, sampleCount = frames * channels;
            if (frames > (long)rate * MaximumDurationSeconds || sampleCount > MaximumBytes / sizeof(float)) throw Invalid("WAV 超过解码限制。");
            var samples = new float[(int)sampleCount]; int sampleBytes = bits / 8;
            var floatBytes = format == 3 ? new byte[4] : null;
            for (int i = 0, at = dataStart; i < samples.Length; i++, at += sampleBytes)
            {
                float value;
                if (format == 3) { Buffer.BlockCopy(bytes, at, floatBytes, 0, 4); if (!BitConverter.IsLittleEndian) Array.Reverse(floatBytes); value = BitConverter.ToSingle(floatBytes, 0); }
                else if (bits == 8) value = (bytes[at] - 128) / 128f;
                else if (bits == 16) value = (short)U16(bytes, at) / 32768f;
                else if (bits == 24) { int n = bytes[at] | bytes[at + 1] << 8 | bytes[at + 2] << 16; if ((n & 0x800000) != 0) n |= unchecked((int)0xff000000); value = n / 8388608f; }
                else value = unchecked((int)U32(bytes, at)) / 2147483648f;
                if (float.IsNaN(value) || float.IsInfinity(value)) throw Invalid("WAV 含无效采样值。");
                samples[i] = Math.Max(-1, Math.Min(1, value));
            }
            return new WavePcmData { Samples = samples, Channels = channels, SampleRate = rate };
        }
        private static bool Tag(byte[] bytes, int offset, string tag)
        { if (offset < 0 || bytes.Length - offset < tag.Length) return false; for (int i = 0; i < tag.Length; i++) if (bytes[offset + i] != tag[i]) return false; return true; }
        private static ushort U16(byte[] b, int a) => (ushort)(b[a] | b[a + 1] << 8);
        private static uint U32(byte[] b, int a) => (uint)(b[a] | b[a + 1] << 8 | b[a + 2] << 16 | b[a + 3] << 24);
        private static float Clamp(float value) => Math.Max(0, Math.Min(1, value));
        private static SpeechException Invalid(string message) => new SpeechException(SpeechFailureKind.InvalidAudio, message, SpeechSubmissionState.Completed);
    }
}
