using System;
using System.Collections.Generic;

namespace Campus.Story
{
    [Serializable]
    public sealed class StoryActorProgressSnapshot
    {
        public string ActorSlotId { get; set; }
        public string CharacterId { get; set; }
        public string OutfitId { get; set; }
        public float[] LocalPosition { get; set; }
        public float[] LocalRotation { get; set; }
        public float[] LocalScale { get; set; }
        public string BodySourceId { get; set; }
        public string FaceSourceId { get; set; }
        public string ExpressionEventId { get; set; }
        public List<StoryVoiceProgressSnapshot> Voices { get; set; } = new();
    }

    [Serializable]
    public sealed class StoryVoiceProgressSnapshot
    {
        public string EventId { get; set; }
        public string Channel { get; set; }
        public int SamplePosition { get; set; }
    }

    public interface IStoryActorProgress
    {
        List<StoryActorProgressSnapshot> CaptureActorProgress();
        List<StoryVoiceProgressSnapshot> CaptureOffstageVoices();
        void ApplyActorProgress(double time, IReadOnlyList<StoryActorProgressSnapshot> snapshots,
            List<StoryVoiceProgressSnapshot> offstageVoices);
    }
}
