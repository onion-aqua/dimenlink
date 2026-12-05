using System;
using System.Collections.Generic;
using System.Globalization;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    sealed class StoryAudioChannels : IDisposable
    {
        sealed class Channel
        {
            public AudioSource Source;
            public StoryActorRuntime Actor;
            public string EventId;
            public int Order;
            public Action<StoryDispatchResult> Completion;
            public StoryStreamingAudio Stream;
            public Action<string, string, int, int, int> ReportWav;
            public int FirstNonSilentFrame;
            public bool WavStarted;
        }

        readonly GameObject owner;
        readonly Dictionary<(string Type, string Slot, string Number), Channel> channels = new();
        readonly Queue<(Action<StoryDispatchResult> callback, StoryDispatchResult result)> completions = new();
        float playbackSpeed = 1f;
        bool paused, disposed;
        int order;

        public StoryAudioChannels(GameObject owner) => this.owner = owner;

        public StoryDispatchResult Play(StoryTrack track, StoryEvent performance, AudioClip clip,
            bool loop, double elapsed, StoryActorRuntime actor, Action<StoryDispatchResult> completed,
            Action<string, string, int, int, int> reportWav = null, int firstNonSilentFrame = -1)
        {
            if (disposed || owner == null || (actor != null && actor.ActorRoot == null))
                return new(StoryDispatchStatus.Failed, "音频所属舞台已释放。");
            if (clip == null || clip.samples <= 0 || clip.frequency <= 0)
                return new(StoryDispatchStatus.Failed, "音频没有可播放采样。");
            double position = (performance.ClipInSeconds ?? 0) + elapsed;
            if (loop) position %= clip.length;
            if (position >= clip.length) return new(StoryDispatchStatus.Completed);
            bool voice = track.Type == "voice";
            string slot = voice ? actor?.ActorSlotId ?? "" : "";
            string number = (string)performance.Data?["channel"] ?? "1";
            var channel = GetChannel(track.Type, slot, number, actor);
            Cancel(channel, "同声道的下一条音频已开始。");
            var player = channel.Source;
            player.clip = clip;
            player.loop = loop;
            player.pitch = playbackSpeed;
            if (!float.TryParse((string)performance.Data?["volume"], NumberStyles.Float,
                    CultureInfo.InvariantCulture, out float volume)) volume = 1;
            player.volume = Mathf.Clamp01(volume);
            player.timeSamples = Mathf.Clamp((int)(position * clip.frequency), 0, clip.samples - 1);
            player.Play();
            if (!player.isPlaying)
            {
                player.clip = null;
                reportWav?.Invoke("speechWavFailed", "wav_audio_start", clip.samples, 0, 0);
                return new(StoryDispatchStatus.Failed, "Unity AudioSource 未开始播放 " + clip.name);
            }
            if (paused) player.Pause();
            channel.EventId = performance.EventId;
            channel.Order = ++order;
            if (!voice) return new(StoryDispatchStatus.Completed);
            channel.Completion = completed;
            channel.ReportWav = reportWav;
            channel.FirstNonSilentFrame = firstNonSilentFrame;
            channel.WavStarted = false;
            reportWav?.Invoke("speechWavAudioSourceStarted", null, clip.samples, 0, 0);
            UpdateLipSource(actor);
            Debug.Log($"STORY_VOICE_STARTED id={performance.SourceAssetId} samples={clip.samples} hz={clip.frequency} " +
                      $"offset={position:F3} slot={slot} event={performance.EventId} source={player.GetInstanceID()}");
            return new(StoryDispatchStatus.Pending);
        }

        Channel GetChannel(string type, string slot, string number, StoryActorRuntime actor)
        {
            var key = (type, slot, number);
            if (!channels.TryGetValue(key, out var channel) || channel.Source == null)
            {
                if (channel != null) Cancel(channel, "音频所属对象已释放。");
                var child = new GameObject($"Story {type} {slot} {number}");
                child.transform.SetParent(actor == null ? owner.transform : actor.ActorRoot.transform, false);
                var source = child.AddComponent<AudioSource>();
                source.playOnAwake = false;
                source.spatialBlend = 0;
                channel = new Channel { Source = source, Actor = actor };
                channels[key] = channel;
            }
            return channel;
        }

        internal void PlayStream(StoryStreamingAudio speech, StoryActorRuntime actor)
        {
            if (disposed || actor?.ActorRoot == null)
            {
                speech.Fail("pcm_stream_actor_unavailable");
                return;
            }
            var channel = GetChannel("voice", actor.ActorSlotId, "1", actor);
            Cancel(channel, "同声道的下一条音频已开始。");
            channel.Stream = speech;
            channel.EventId = speech.NodeId;
            channel.Order = ++order;
        }

        public void Update()
        {
            if (!paused)
            {
                foreach (var pair in channels)
                {
                    var channel = pair.Value;
                    if (channel.Source == null)
                    {
                        Cancel(channel, "音频所属对象已释放。");
                        continue;
                    }
                    if (channel.Stream != null)
                    {
                        UpdateStream(channel);
                        continue;
                    }
                    if (channel.Source.clip == null) continue;
                    if (channel.Source.isPlaying)
                    {
                        if (channel.ReportWav != null && !channel.WavStarted && channel.FirstNonSilentFrame >= 0 &&
                            channel.Source.timeSamples > channel.FirstNonSilentFrame)
                        {
                            channel.WavStarted = true;
                            channel.ReportWav("speechWavStarted", null, channel.Source.clip.samples,
                                channel.Source.timeSamples, 0);
                        }
                        continue;
                    }
                    if (channel.ReportWav != null)
                    {
                        int frames = channel.Source.clip.samples;
                        if (channel.FirstNonSilentFrame < 0)
                            channel.ReportWav("speechWavFailed", "wav_silence", frames, frames, 0);
                        else
                            channel.ReportWav("speechWavCompleted", null, frames, frames, 0);
                    }
                    if (pair.Key.Type == "voice")
                        Debug.Log($"STORY_VOICE_COMPLETED event={channel.EventId} slot={pair.Key.Slot}");
                    Cancel(channel, null);
                }
            }
            while (completions.Count > 0)
            {
                var item = completions.Dequeue();
                item.callback.Invoke(item.result);
            }
        }

        void UpdateStream(Channel channel)
        {
            var stream = channel.Stream;
            var source = channel.Source;
            stream.Observe(source.clip != null ? source : null);
            if (stream.Finished)
            {
                Clear(channel);
                return;
            }
            if (source.clip != null) return;
            try
            {
                var clip = stream.OpenClip();
                if (clip == null) return;
                source.clip = clip;
                source.loop = false;
                source.pitch = playbackSpeed;
                source.volume = 1f;
                source.Play();
                if (source.isPlaying) stream.ReportSourceStarted();
                UpdateLipSource(channel.Actor);
            }
            catch (Exception)
            {
                stream.Fail("pcm_stream_audio_start");
                Clear(channel);
            }
        }

        public void SetPaused(bool value)
        {
            paused = value;
            foreach (var channel in channels.Values)
            {
                if (channel.Source == null || channel.Source.clip == null) continue;
                if (value) channel.Source.Pause();
                else channel.Source.UnPause();
            }
        }

        public void SetPlaybackSpeed(float value)
        {
            playbackSpeed = value;
            foreach (var channel in channels.Values)
                if (channel.Source != null) channel.Source.pitch = value;
        }

        public List<StoryVoiceProgressSnapshot> CaptureVoice(string slot)
        {
            var voices = new List<StoryVoiceProgressSnapshot>();
            foreach (var pair in channels)
            {
                var channel = pair.Value;
                if (pair.Key.Type != "voice" || pair.Key.Slot != slot || channel.Source == null ||
                    channel.Source.clip == null) continue;
                voices.Add(new StoryVoiceProgressSnapshot
                {
                    EventId = channel.EventId,
                    Channel = pair.Key.Number,
                    SamplePosition = channel.Source.timeSamples
                });
            }
            return voices;
        }

        public void ApplyVoicePositions(string slot, List<StoryVoiceProgressSnapshot> voices)
        {
            if (voices == null) return;
            foreach (var voice in voices)
                if (channels.TryGetValue(("voice", slot, voice.Channel), out var channel) &&
                    channel.EventId == voice.EventId && channel.Source != null && channel.Source.clip != null)
                    channel.Source.timeSamples = Mathf.Clamp(voice.SamplePosition, 0, channel.Source.clip.samples - 1);
        }

        public void StopTrack(string type)
        {
            foreach (var entry in channels)
                if (entry.Key.Type == type) Clear(entry.Value);
        }

        void UpdateLipSource(StoryActorRuntime actor)
        {
            if (actor == null || actor.Reactions == null) return;
            Channel active = null;
            foreach (var channel in channels.Values)
                if (channel.Actor == actor && channel.EventId != null && channel.Source != null &&
                    channel.Source.clip != null && (active == null || channel.Order > active.Order))
                    active = channel;
            actor.Reactions.SetStoryVoice(active?.Source, active?.Stream != null);
        }

        void Clear(Channel channel)
        {
            if (channel.Source != null)
            {
                channel.Source.Stop();
                channel.Source.clip = null;
            }
            channel.EventId = null;
            channel.Completion = null;
            channel.ReportWav = null;
            channel.Stream?.Fail("pcm_stream_interrupted");
            channel.Stream = null;
            UpdateLipSource(channel.Actor);
        }

        void Cancel(Channel channel, string message)
        {
            if (channel.Completion != null)
                completions.Enqueue((channel.Completion, new(message == null ? StoryDispatchStatus.Completed :
                    StoryDispatchStatus.Skipped, message)));
            Clear(channel);
        }

        public void Reset()
        {
            foreach (var channel in channels.Values) Clear(channel);
            completions.Clear();
            order = 0;
            paused = false;
        }

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            Reset();
            foreach (var channel in channels.Values)
                if (channel.Source != null) Object.Destroy(channel.Source.gameObject);
            channels.Clear();
        }
    }
}
