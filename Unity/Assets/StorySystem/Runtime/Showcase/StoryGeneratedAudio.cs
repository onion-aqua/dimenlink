using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    public static class GeneratedStoryFiles
    {
        static readonly Regex AudioId = new(@"\A[0-9a-f]{64}\z");
        static readonly Regex ScriptId = new(@"\Agenerated_[A-Za-z0-9_-]{1,54}\z");
        static readonly Regex RevisionId = new(@"\Arev_[0-9a-f]{32}\z");

        public static string VoicePath(string revisionDirectory, string audioId)
        {
            if (audioId == null || !AudioId.IsMatch(audioId)) throw new InvalidDataException("语音标识无效。");
            return Path.Combine(revisionDirectory, "voice", audioId + ".wav");
        }

        public static string RevisionDirectory(string store, string scriptId, string revisionId)
        {
            if (scriptId == null || !ScriptId.IsMatch(scriptId) || revisionId == null || !RevisionId.IsMatch(revisionId))
                throw new InvalidDataException("生成剧情的剧本或版本标识无效。");
            return Path.Combine(store, "stories", scriptId, revisionId);
        }

        internal static string RollingDirectory(string store, string revisionId)
        {
            if (revisionId == null || !RevisionId.IsMatch(revisionId)) throw new InvalidDataException("生成剧情的版本标识无效。");
            return Path.Combine(store, ".rolling-" + revisionId);
        }

        internal static bool IsDigest(string value) => value != null && AudioId.IsMatch(value);
    }

    sealed class StoryGeneratedAudio : IDisposable
    {
        readonly Dictionary<string, (AudioClip Clip, string Error, int FirstNonSilentFrame)> assets = new(StringComparer.Ordinal);
        readonly Dictionary<string, (AudioClip Clip, string Error, int FirstNonSilentFrame)> events = new(StringComparer.Ordinal);
        public string LoadError { get; private set; }
        internal Action<string, string, int, int, int> ReportPlayback { get; set; }

        public static bool IsGenerated(StoryEvent performance) => performance.Data?.ContainsKey("generatedVoice") == true;

        public IEnumerator Load(StoryScript script, string revisionDirectory)
        {
            if (script.Tracks == null) yield break;
            foreach (var track in script.Tracks)
            {
                if (track?.Type != "voice" || track.Events == null) continue;
                foreach (var performance in track.Events)
                {
                    if (performance?.EventId == null || !IsGenerated(performance) || events.ContainsKey(performance.EventId)) continue;
                    if (string.IsNullOrEmpty(revisionDirectory))
                    {
                        LoadError ??= "生成语音仓库不可用，使用字幕。";
                        events[performance.EventId] = (null, LoadError, -1);
                        continue;
                    }
                    var reference = performance.Data["generatedVoice"];
                    string key = reference.ToString(Formatting.None);
                    if (!assets.TryGetValue(key, out var entry))
                    {
                        var read = Task.Run(() => ReadVoice(revisionDirectory, reference));
                        while (!read.IsCompleted) yield return null;
                        entry = read.IsFaulted
                            ? (null, read.Exception.GetBaseException().Message, -1)
                            : CreateClip(read.Result);
                        assets[key] = entry;
                    }
                    events[performance.EventId] = entry;
                    LoadError ??= entry.Error;
                }
            }
        }

        public bool TryGet(string eventId, out AudioClip clip, out string reason, out int firstNonSilentFrame)
        {
            events.TryGetValue(eventId, out var entry);
            clip = entry.Clip;
            firstNonSilentFrame = entry.FirstNonSilentFrame;
            reason = clip != null ? null : $"生成语音不可用，使用字幕。{entry.Error}";
            return clip != null;
        }

        static (AudioClip Clip, string Error, int FirstNonSilentFrame) CreateClip(VoiceData voice)
        {
            AudioClip clip = null;
            try
            {
                clip = AudioClip.Create(voice.AudioId, voice.FrameCount, voice.Channels, voice.SampleRate, false);
                if (clip == null || !clip.SetData(voice.Samples, 0)) throw new InvalidDataException("Unity 未能载入音频采样。");
                return (clip, null, voice.FirstNonSilentFrame);
            }
            catch (Exception error)
            {
                if (clip != null) Object.Destroy(clip);
                return (null, error.Message, -1);
            }
        }

        const long MaxWaveBytes = 24L * 1024 * 1024;

        sealed class VoiceData
        {
            public string AudioId;
            public int FrameCount, Channels, SampleRate, FirstNonSilentFrame;
            public float[] Samples;
        }

        static VoiceData ReadVoice(string revisionDirectory, JToken reference)
        {
            if (reference is not JObject) throw new InvalidDataException("语音引用格式无效。");
            string id = (string)reference["audioId"];
            string checksum = (string)reference["sha256"];
            int sampleRate = (int?)reference["sampleRate"] ?? 0;
            int channels = (int?)reference["channels"] ?? 0;
            int frames = (int?)reference["frameCount"] ?? 0;
            double duration = (double?)reference["durationSeconds"] ?? 0;
            if (!GeneratedStoryFiles.IsDigest(checksum) || sampleRate is < 8000 or > 96000 || channels is < 1 or > 2 ||
                frames <= 0 || double.IsNaN(duration) || Math.Abs((double)frames / sampleRate - duration) > 1d / sampleRate)
                throw new InvalidDataException("语音引用的采样参数无效。");

            string path = GeneratedStoryFiles.VoicePath(revisionDirectory, id);
            if (!File.Exists(path)) throw new FileNotFoundException("仓库缺少此版本的语音文件。");
            using var stream = File.OpenRead(path);
            if (stream.Length < 44 || stream.Length > MaxWaveBytes) throw new InvalidDataException("WAV 文件长度无效。");
            using var sha256 = SHA256.Create();
            string actual = BitConverter.ToString(sha256.ComputeHash(stream)).Replace("-", "").ToLowerInvariant();
            if (!string.Equals(actual, checksum, StringComparison.Ordinal)) throw new InvalidDataException("WAV 文件完整性校验失败。");
            stream.Position = 0;

            using var reader = new BinaryReader(stream, Encoding.ASCII, leaveOpen: true);
            if (FourCc(reader) != "RIFF" || reader.ReadUInt32() != stream.Length - 8 || FourCc(reader) != "WAVE")
                throw new InvalidDataException("语音文件需要 RIFF/WAVE 格式。");
            bool formatValid = false;
            long dataOffset = 0;
            uint dataSize = 0;
            while (stream.Position + 8 <= stream.Length)
            {
                string chunk = FourCc(reader);
                uint size = reader.ReadUInt32();
                long next = stream.Position + size + (size & 1);
                if (next > stream.Length) throw new InvalidDataException("WAV 数据块长度无效。");
                if (chunk == "fmt " && size >= 16)
                {
                    int format = reader.ReadUInt16();
                    int channelCount = reader.ReadUInt16();
                    int frequency = reader.ReadInt32();
                    int bytesPerSecond = reader.ReadInt32();
                    int stride = reader.ReadUInt16();
                    int bits = reader.ReadUInt16();
                    formatValid = format == 1 && bits == 16 && channelCount == channels && frequency == sampleRate &&
                        stride == channels * 2 && bytesPerSecond == sampleRate * stride;
                }
                else if (chunk == "data")
                {
                    dataOffset = stream.Position;
                    dataSize = size;
                }
                stream.Position = next;
            }
            if (!formatValid || dataOffset == 0 || dataSize != (long)frames * channels * 2)
                throw new InvalidDataException("WAV 需要与引用一致的 PCM16 采样。");
            stream.Position = dataOffset;
            var samples = new float[frames * channels];
            int firstNonSilent = -1;
            for (int i = 0; i < samples.Length; i++)
            {
                short value = reader.ReadInt16();
                samples[i] = value / 32768f;
                if (firstNonSilent < 0 && value != 0) firstNonSilent = i / channels;
            }
            return new VoiceData
            {
                AudioId = id, FrameCount = frames, Channels = channels, SampleRate = sampleRate,
                Samples = samples, FirstNonSilentFrame = firstNonSilent
            };
        }

        static string FourCc(BinaryReader reader) => Encoding.ASCII.GetString(reader.ReadBytes(4));

        public void Dispose()
        {
            foreach (var item in assets.Values)
                if (item.Clip != null) Object.Destroy(item.Clip);
            assets.Clear();
            events.Clear();
        }
    }
}
