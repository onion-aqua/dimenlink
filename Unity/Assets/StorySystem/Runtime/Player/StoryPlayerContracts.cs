using System;
using System.Collections.Generic;

namespace Campus.Story
{
    public enum StoryPlayerState
    {
        Idle,
        Loading,
        Ready,
        Playing,
        Paused,
        WaitingForChoice,
        Completed,
        Failed,
        Stopped
    }

    public interface IStoryScriptRepository
    {
        StoryScript Load(string scriptId);
    }

    public interface IStoryProgressStore
    {
        void Save(StoryProgressSnapshot snapshot);
        StoryProgressSnapshot Load(string storyInstanceId);
    }

    public enum StoryDispatchStatus
    {
        Completed,
        Pending,
        Skipped,
        Failed
    }

    public readonly struct StoryDispatchResult
    {
        public StoryDispatchStatus Status { get; }
        public string Message { get; }

        public StoryDispatchResult(StoryDispatchStatus status, string message = null)
        {
            Status = status;
            Message = message;
        }
    }

    public interface IStoryEventDispatcher
    {
        void Prepare(StoryScript script);
        void ShowNode(StoryNode node);

        // Pending voice implementations report actual media completion on the player thread.
        StoryDispatchResult Dispatch(StoryTrack track, StoryEvent performance, double elapsedSeconds,
            bool restoring, Action<StoryDispatchResult> onCompleted);

        void SetPaused(bool paused);
        void StopVoice();
        void Complete(double time);
        void Reset();
    }

    [Serializable]
    public sealed class StoryProgressSnapshot
    {
        public string StoryInstanceId { get; set; }
        public string ScriptId { get; set; }
        public string SchemaVersion { get; set; }
        public string ScriptRevision { get; set; }
        [Newtonsoft.Json.JsonProperty("scriptVersion")]
        string LegacyScriptVersion { set { SchemaVersion ??= value; } }
        public string CurrentNodeId { get; set; }
        public string NextNodeId { get; set; }
        public double CurrentScriptTimeSeconds { get; set; }
        public double NextNodeEarliestSeconds { get; set; }
        public string ActiveBranchScope { get; set; }
        public Dictionary<string, string> SelectedChoices { get; set; } = new Dictionary<string, string>();
        public List<string> DispatchedEventIds { get; set; } = new List<string>();
        public List<string> PendingVoiceEventIds { get; set; } = new List<string>();
        public List<string> VisitedNodeIds { get; set; }
        public List<StoryActorProgressSnapshot> ActorStates { get; set; } = new List<StoryActorProgressSnapshot>();
        public List<StoryVoiceProgressSnapshot> OffstageVoices { get; set; } = new List<StoryVoiceProgressSnapshot>();
        public bool ReachedEnd { get; set; }
        [Newtonsoft.Json.JsonConverter(typeof(Newtonsoft.Json.Converters.StringEnumConverter))]
        public StoryPlayerState PlayerState { get; set; }
        public DateTimeOffset UpdatedAt { get; set; }
    }
}
