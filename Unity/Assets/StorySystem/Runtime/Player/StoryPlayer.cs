using System;
using System.Collections.Generic;
using System.Linq;

namespace Campus.Story
{
    public sealed class StoryPlayer
    {
        readonly IStoryScriptRepository repository;
        readonly IStoryEventDispatcher dispatcher;
        readonly IStoryProgressStore progressStore;
        readonly StoryClock clock = new();
        readonly Dictionary<string, string> selectedChoices = new(StringComparer.Ordinal);
        readonly HashSet<string> pendingVoices = new(StringComparer.Ordinal);
        readonly List<string> dispatchedIds = new();
        readonly List<StoryDiagnostic> diagnostics = new();
        readonly List<StoryNode> visitedNodes = new();

        Dictionary<string, StoryNode> nodes;
        Dictionary<string, StoryDiagnostic> invalidSpeakerBindings;
        Dictionary<string, StoryDiagnostic> invalidEventBindings;
        ILookup<string, StoryChoice> choices;
        Dictionary<(string node, string choice), string> edges;
        StoryScheduler scheduler;
        string instanceId;
        string nextNodeId;
        string branchScope = "root";
        double nodeEarliestSeconds;
        bool prepared;
        bool reachedEnd;
        bool awaitingContinuation;
        int voiceGeneration;

        public StoryPlayerState State { get; private set; }
        public StoryScript Script { get; private set; }
        public string ScriptRevision { get; private set; }
        public StoryNode CurrentNode { get; private set; }
        public StoryScheduledEvent CurrentEvent { get; private set; }
        public double CurrentTimeSeconds => clock.Seconds;
        public float PlaybackSpeed { get; private set; } = 1f;
        public int PendingVoiceCount => pendingVoices.Count;
        internal bool Buffering { get; private set; }
        public IReadOnlyList<StoryDiagnostic> Diagnostics => diagnostics;
        public IReadOnlyList<StoryNode> VisitedNodes => visitedNodes;
        public IReadOnlyList<StoryChoice> CurrentChoices => State == StoryPlayerState.WaitingForChoice
            ? choices[CurrentNode.NodeId].ToArray()
            : Array.Empty<StoryChoice>();

        public event Action<StoryPlayerState> StateChanged;
        public event Action<StoryNode> NodeEntered;
        public event Action<StoryScheduledEvent> EventDispatched;
        public event Action<StoryScheduledEvent> EventExecuted;
        public event Action<StoryDiagnostic> Diagnostic;

        public StoryPlayer(IStoryScriptRepository repository, IStoryEventDispatcher dispatcher,
            IStoryProgressStore progressStore = null)
        {
            this.repository = repository ?? throw new ArgumentNullException(nameof(repository));
            this.dispatcher = dispatcher ?? throw new ArgumentNullException(nameof(dispatcher));
            this.progressStore = progressStore;
        }

        public bool LoadScript(string scriptId, string storyInstanceId = null)
        {
            diagnostics.Clear();
            visitedNodes.Clear();
            ResetPresentation();
            Script = null;
            ScriptRevision = null;
            CurrentNode = null;
            CurrentEvent = null;
            clock.SetTime(0);
            ChangeState(StoryPlayerState.Loading);
            try
            {
                var script = repository.Load(scriptId);
                var validation = StoryScriptValidator.Validate(script);
                foreach (var issue in validation)
                    Report(issue);
                if (validation.Any(StoryScriptValidator.IsBlocking))
                    return ChangeState(StoryPlayerState.Failed);
                if (!string.Equals(scriptId, script.ScriptId, StringComparison.Ordinal))
                    return Fail("script_id_mismatch", $"Requested '{scriptId}' but loaded '{script.ScriptId}'.");

                string revision = StoryJson.ComputeScriptRevision(script);
                if (script.ScriptRevision != null && script.ScriptRevision != revision)
                    return Fail("script_revision_invalid", $"Published revision for '{scriptId}' does not match the script content.");

                Script = script;
                ScriptRevision = revision;
                instanceId = string.IsNullOrWhiteSpace(storyInstanceId) ? scriptId : storyInstanceId;
                var bindings = validation.Where(StoryScriptValidator.IsActorBindingDiagnostic).ToArray();
                invalidSpeakerBindings = bindings.Where(issue => issue.NodeId != null)
                    .ToDictionary(issue => issue.NodeId, StringComparer.Ordinal);
                invalidEventBindings = bindings.Where(issue => issue.EventId != null)
                    .ToDictionary(issue => issue.EventId, StringComparer.Ordinal);
                nodes = script.Nodes.ToDictionary(node => node.NodeId, StringComparer.Ordinal);
                choices = script.Choices.ToLookup(choice => choice.NodeId, StringComparer.Ordinal);
                edges = new Dictionary<(string node, string choice), string>();
                foreach (var edge in script.Edges)
                    edges[(edge.FromNodeId, string.IsNullOrEmpty(edge.ChoiceId) ? null : edge.ChoiceId)] = edge.ToNodeId;
                RestartCursor();
                if (script.Diagnostics != null)
                    foreach (var issue in script.Diagnostics)
                        if (issue != null && !StoryScriptValidator.IsActorBindingDiagnostic(issue)) Report(issue);
                return ChangeState(StoryPlayerState.Ready);
            }
            catch (Exception error)
            {
                return Fail("script_load_failed", error.Message);
            }
        }

        public bool Play()
        {
            if (State == StoryPlayerState.Paused) return Resume();
            if (State != StoryPlayerState.Ready && State != StoryPlayerState.Stopped &&
                State != StoryPlayerState.Completed) return false;
            if (Script == null) return false;
            try
            {
                ResetPresentation();
                RestartCursor();
                Prepare();
                ChangeState(StoryPlayerState.Playing);
                Tick(0);
                return State != StoryPlayerState.Failed;
            }
            catch (Exception error)
            {
                return Fail("presentation_prepare_failed", error.Message);
            }
        }

        internal void SetPlaybackSpeed(float speed)
        {
            if (speed is not (1f or 3f)) throw new ArgumentOutOfRangeException(nameof(speed));
            PlaybackSpeed = speed;
        }

        internal void ExpectContinuation() => awaitingContinuation = true;

        internal void Extend(StoryScript script, bool complete)
        {
            if (!awaitingContinuation || script.ScriptId != Script.ScriptId || script.Nodes.Count < Script.Nodes.Count)
                throw new InvalidOperationException("剧情续段与当前版本不一致。");
            var lastBuffered = Script.Nodes[Script.Nodes.Count - 1];
            Script = script;
            nodes = script.Nodes.ToDictionary(node => node.NodeId, StringComparer.Ordinal);
            scheduler = new StoryScheduler(script.Tracks);
            foreach (string id in dispatchedIds) scheduler.Consume(id);
            if (CurrentNode != null)
            {
                CurrentNode = FindNode(CurrentNode.NodeId);
                if (nextNodeId == null && CurrentNode?.NodeId == lastBuffered.NodeId)
                    nextNodeId = CurrentNode.NextNodeId;
            }
            if (complete) ScriptRevision = StoryJson.ComputeScriptRevision(script);
            awaitingContinuation = !complete;
            Buffering = false;
        }

        internal void EndContinuation()
        {
            awaitingContinuation = false;
            Buffering = false;
        }

        public void Tick(double unscaledDeltaSeconds)
        {
            if (State != StoryPlayerState.Playing) return;
            if (!StoryScriptValidator.ValidTime(unscaledDeltaSeconds))
                throw new ArgumentOutOfRangeException(nameof(unscaledDeltaSeconds));
            Advance(clock.Seconds + unscaledDeltaSeconds * PlaybackSpeed, skipping: false);
        }

        public bool Pause()
        {
            if (State != StoryPlayerState.Playing) return false;
            return ChangePause(StoryPlayerState.Paused, paused: true);
        }

        public bool Resume()
        {
            if (State != StoryPlayerState.Paused) return false;
            if (!ChangePause(StoryPlayerState.Playing, paused: false)) return false;
            Tick(0);
            return State != StoryPlayerState.Failed;
        }

        public bool Stop()
        {
            ResetPresentation();
            return ChangeState(StoryPlayerState.Stopped);
        }

        public bool Skip()
        {
            if (State != StoryPlayerState.Playing && State != StoryPlayerState.Paused) return false;
            if (awaitingContinuation && FindNode(nextNodeId) == null) return false;
            bool wasPaused = State == StoryPlayerState.Paused;
            try
            {
                InterruptVoices();
                if (FindNode(nextNodeId) is not StoryNode next)
                {
                    ChangeState(StoryPlayerState.Playing);
                    RequestEnd();
                    return State == StoryPlayerState.Completed;
                }

                double target = NodeTime(next);
                ChangeState(StoryPlayerState.Playing);
                Advance(target, skipping: true);
                if (State == StoryPlayerState.Playing && wasPaused)
                    return Pause();
                return State != StoryPlayerState.Failed;
            }
            catch (Exception error)
            {
                return Fail("story_skip_failed", error.Message);
            }
        }

        public bool CanChoose(string choiceId)
        {
            return FindChoiceTarget(choiceId) != null;
        }

        public bool Choose(string choiceId)
        {
            var target = FindChoiceTarget(choiceId);
            if (target == null)
            {
                if (State == StoryPlayerState.WaitingForChoice)
                    Report("unresolved_branch", "warning", $"Choice '{choiceId}' has no playable destination.", CurrentNode.Source);
                return false;
            }
            selectedChoices[CurrentNode.NodeId] = choiceId;
            nextNodeId = target.NodeId;
            branchScope = StoryScheduler.Scope(target.BranchScope);
            nodeEarliestSeconds = clock.Seconds;
            if (!ChangePause(StoryPlayerState.Playing, paused: false)) return false;
            Tick(0);
            return State != StoryPlayerState.Failed;
        }

        public StoryProgressSnapshot GetCurrentState()
        {
            var presentation = dispatcher as IStoryActorProgress;
            return new StoryProgressSnapshot
            {
                StoryInstanceId = instanceId,
                ScriptId = Script?.ScriptId,
                SchemaVersion = Script?.SchemaVersion,
                ScriptRevision = ScriptRevision,
                CurrentNodeId = CurrentNode?.NodeId,
                NextNodeId = nextNodeId,
                CurrentScriptTimeSeconds = clock.Seconds,
                NextNodeEarliestSeconds = nodeEarliestSeconds,
                ActiveBranchScope = branchScope,
                SelectedChoices = new Dictionary<string, string>(selectedChoices, StringComparer.Ordinal),
                DispatchedEventIds = new List<string>(dispatchedIds),
                PendingVoiceEventIds = dispatchedIds.Where(pendingVoices.Contains).ToList(),
                VisitedNodeIds = visitedNodes.Select(node => node.NodeId).ToList(),
                ActorStates = presentation?.CaptureActorProgress() ?? new List<StoryActorProgressSnapshot>(),
                OffstageVoices = presentation?.CaptureOffstageVoices() ?? new List<StoryVoiceProgressSnapshot>(),
                ReachedEnd = reachedEnd,
                PlayerState = State,
                UpdatedAt = DateTimeOffset.UtcNow
            };
        }

        public bool SaveProgress()
        {
            if (awaitingContinuation || progressStore == null || Script == null || State == StoryPlayerState.Failed) return false;
            try
            {
                progressStore.Save(GetCurrentState());
                return true;
            }
            catch (Exception error)
            {
                Report("story_progress_save_failed", "error", error.Message);
                return false;
            }
        }

        public bool RestoreProgress(string storyInstanceId)
        {
            if (progressStore == null || string.IsNullOrWhiteSpace(storyInstanceId)) return false;
            try
            {
                var snapshot = progressStore.Load(storyInstanceId);
                if (snapshot == null)
                {
                    Report("story_progress_missing", "warning", $"No saved progress for '{storyInstanceId}'.");
                    return false;
                }
                if (string.IsNullOrEmpty(snapshot.ScriptRevision))
                    return DeclineRestore("story_progress_legacy_revision",
                        "This save has no story revision. Start the story from the beginning to use the current version.");
                if (snapshot.StoryInstanceId != storyInstanceId ||
                    Script != null && snapshot.ScriptId != Script.ScriptId)
                    return DeclineRestore("story_progress_script_mismatch", "This save belongs to a different story.");
                if (Script == null && !LoadScript(snapshot.ScriptId, storyInstanceId)) return false;
                if (snapshot.SchemaVersion != Script.SchemaVersion || snapshot.ScriptRevision != ScriptRevision)
                    return DeclineRestore("story_progress_revision_mismatch",
                        "The saved story revision is unavailable. Start the story from the beginning to use the current version.");
                ValidateProgress(snapshot, storyInstanceId);

                ResetPresentation();
                RestartCursor();
                instanceId = storyInstanceId;
                clock.SetTime(snapshot.CurrentScriptTimeSeconds);
                CurrentNode = FindNode(snapshot.CurrentNodeId);
                nextNodeId = snapshot.NextNodeId;
                branchScope = StoryScheduler.Scope(snapshot.ActiveBranchScope);
                nodeEarliestSeconds = snapshot.NextNodeEarliestSeconds;
                reachedEnd = snapshot.ReachedEnd;
                foreach (var selection in snapshot.SelectedChoices)
                    selectedChoices.Add(selection.Key, selection.Value);
                RestoreHistory(snapshot.VisitedNodeIds);
                foreach (string eventId in snapshot.DispatchedEventIds)
                    Consume(scheduler.Find(eventId));

                var state = snapshot.PlayerState;
                if (state == StoryPlayerState.Playing || state == StoryPlayerState.Paused ||
                    state == StoryPlayerState.WaitingForChoice)
                {
                    Prepare();
                    var presentation = dispatcher as IStoryActorProgress;
                    if (presentation != null) dispatcher.SetPaused(true);
                    var pending = new HashSet<string>(snapshot.PendingVoiceEventIds, StringComparer.Ordinal);
                    foreach (string eventId in snapshot.DispatchedEventIds)
                    {
                        var scheduled = scheduler.Find(eventId);
                        var type = scheduled.Track.Type;
                        if (!RestoresState(type) && scheduled.Event.Operation != "effect" && !pending.Contains(eventId)) continue;
                        double at = presentation != null && type is "actor_layout" or "actor_behavior" or "body_motion" or
                            "face_motion" or "expression" or "camera" or "background"
                            ? scheduled.Event.StartSeconds : clock.Seconds;
                        if (scheduled.Event.Operation is "story_effect" or "effect") at = clock.Seconds;
                        Dispatch(scheduled, at, restoring: true);
                    }
                    presentation?.ApplyActorProgress(clock.Seconds, snapshot.ActorStates, snapshot.OffstageVoices);
                    if (CurrentNode != null) NotifyNode(CurrentNode);
                    if (!ChangePause(state, paused: state != StoryPlayerState.Playing)) return false;
                    Tick(0);
                    return State != StoryPlayerState.Failed;
                }
                return ChangeState(state);
            }
            catch (Exception error)
            {
                return Fail("story_progress_restore_failed", error.Message);
            }
        }

        void Advance(double horizon, bool skipping)
        {
            try
            {
                if (reachedEnd)
                {
                    FinishIfDrained();
                    return;
                }
                while (State == StoryPlayerState.Playing && !reachedEnd)
                {
                    var node = FindNode(nextNodeId);
                    double nodeTime = node == null ? double.PositiveInfinity : NodeTime(node);
                    var scheduled = scheduler.Peek(branchScope);
                    double eventTime = scheduled == null ? double.PositiveInfinity :
                        Math.Max(clock.Seconds, scheduled.Event.StartSeconds);
                    if (eventTime <= horizon && (eventTime < nodeTime ||
                        eventTime == nodeTime && (node.Type == "end" ||
                        StoryScheduler.CompareSource(scheduled.Event.Source, node.Source) <= 0)))
                    {
                        clock.SetTime(eventTime);
                        Consume(scheduled);
                        bool fastForwarding = skipping && scheduled.Event.StartSeconds < horizon;
                        if (!fastForwarding || RestoresState(scheduled.Track.Type))
                            Dispatch(scheduled, fastForwarding ? horizon : eventTime, restoring: fastForwarding);
                    }
                    else if (nodeTime <= horizon)
                    {
                        clock.SetTime(nodeTime);
                        Enter(node);
                    }
                    else
                    {
                        double end = CurrentNode == null ? 0 : Math.Max(nodeEarliestSeconds,
                            CurrentNode.SourceTimeSeconds + (CurrentNode.DurationSeconds ?? 0));
                        if (node == null && scheduled == null && horizon >= end)
                        {
                            clock.SetTime(Math.Max(clock.Seconds, end));
                            if (awaitingContinuation) Buffering = true;
                            else RequestEnd();
                        }
                        else
                            clock.SetTime(horizon);
                        return;
                    }
                }
            }
            catch (Exception error)
            {
                Fail("story_advance_failed", error.Message, CurrentNode?.Source);
            }
        }

        void Enter(StoryNode node)
        {
            CurrentNode = node;
            branchScope = StoryScheduler.Scope(node.BranchScope);
            nextNodeId = string.IsNullOrEmpty(node.NextNodeId) ? EdgeTarget(node.NodeId, null) : node.NextNodeId;
            nodeEarliestSeconds = clock.Seconds;
            RememberDialogue(node);
            NotifyNode(node);

            switch (node.Type)
            {
                case "choice":
                    nextNodeId = null;
                    ChangePause(StoryPlayerState.WaitingForChoice, paused: true);
                    break;
                case "wait":
                    nodeEarliestSeconds += node.DurationSeconds ?? 0;
                    break;
                case "end":
                    RequestEnd();
                    break;
            }
        }

        void RememberDialogue(StoryNode node)
        {
            if (node.Type is ("dialogue" or "narration") && !invalidSpeakerBindings.ContainsKey(node.NodeId))
                visitedNodes.Add(node);
        }

        void RestoreHistory(List<string> savedNodes)
        {
            if (savedNodes != null)
            {
                foreach (var id in savedNodes)
                    if (FindNode(id) is StoryNode node) RememberDialogue(node);
                return;
            }
            if (CurrentNode == null) return;

            // Older saves have only a cursor and choice selections. Recover the route to that cursor.
            var followed = new HashSet<string>(StringComparer.Ordinal);
            string entryId = string.IsNullOrEmpty(Script.EntryNodeId) ? Script.Nodes[0].NodeId : Script.EntryNodeId;
            var entry = FindNode(entryId);
            while (entry != null && followed.Add(entry.NodeId))
            {
                RememberDialogue(entry);
                if (entry == CurrentNode) return;
                if (entry.Type == "choice")
                {
                    if (!selectedChoices.TryGetValue(entry.NodeId, out var selected)) break;
                    var choice = choices[entry.NodeId].FirstOrDefault(option => option.ChoiceId == selected);
                    entry = choice == null ? null : ChoiceTarget(choice);
                }
                else
                    entry = FindNode(string.IsNullOrEmpty(entry.NextNodeId) ? EdgeTarget(entry.NodeId, null) : entry.NextNodeId);
            }
            visitedNodes.Clear();
            RememberDialogue(CurrentNode);
        }

        void NotifyNode(StoryNode node)
        {
            if (invalidSpeakerBindings.TryGetValue(node.NodeId, out var issue))
                Report("dialogue_skipped", "warning", issue.Message, node.Source, nodeId: node.NodeId);
            else
                dispatcher.ShowNode(node);
            NodeEntered?.Invoke(node);
        }

        void Consume(StoryScheduledEvent scheduled)
        {
            scheduler.Consume(scheduled.Event.EventId);
            dispatchedIds.Add(scheduled.Event.EventId);
        }

        void Dispatch(StoryScheduledEvent scheduled, double atSeconds, bool restoring)
        {
            var performance = scheduled.Event;
            if (invalidEventBindings.TryGetValue(performance.EventId, out var issue))
            {
                ReportDispatchResult(performance, new StoryDispatchResult(StoryDispatchStatus.Skipped, issue.Message));
                RecordDispatch(scheduled);
                return;
            }

            bool isVoice = scheduled.Track.Type == "voice";
            int generation = voiceGeneration;
            if (isVoice) pendingVoices.Add(performance.EventId);
            StoryDispatchResult result;
            try
            {
                double elapsed = Math.Max(0, atSeconds - performance.StartSeconds);
                result = dispatcher.Dispatch(scheduled.Track, performance, elapsed, restoring, OnCompleted);
            }
            catch (Exception error)
            {
                result = new StoryDispatchResult(StoryDispatchStatus.Failed, error.Message);
            }
            if (result.Status != StoryDispatchStatus.Pending)
            {
                pendingVoices.Remove(performance.EventId);
                ReportDispatchResult(performance, result);
                if (!restoring && result.Status == StoryDispatchStatus.Completed)
                    EventExecuted?.Invoke(scheduled);
            }
            RecordDispatch(scheduled);

            void OnCompleted(StoryDispatchResult outcome)
            {
                if (generation != voiceGeneration || isVoice && !pendingVoices.Remove(performance.EventId)) return;
                ReportDispatchResult(performance, outcome);
                if (!restoring && outcome.Status == StoryDispatchStatus.Completed)
                    EventExecuted?.Invoke(scheduled);
                FinishIfDrained();
            }
        }

        void RecordDispatch(StoryScheduledEvent scheduled)
        {
            CurrentEvent = scheduled;
            EventDispatched?.Invoke(scheduled);
        }

        void ReportDispatchResult(StoryEvent performance, StoryDispatchResult result)
        {
            if (result.Status == StoryDispatchStatus.Skipped || result.Status == StoryDispatchStatus.Failed)
            {
                string detail = result.Message ?? $"Event '{performance.EventId}' could not play.";
                string code = result.Status == StoryDispatchStatus.Skipped ? "event_skipped" : "event_failed";
                Report(code, result.Status == StoryDispatchStatus.Skipped ? "warning" : "error", detail,
                    performance.Source, performance.EventId);
            }
        }

        bool DeclineRestore(string code, string message)
        {
            Report(code, "warning", message);
            return false;
        }

        void ValidateProgress(StoryProgressSnapshot snapshot, string requestedInstance)
        {
            if (snapshot.StoryInstanceId != requestedInstance ||
                !StoryScriptValidator.ValidTime(snapshot.CurrentScriptTimeSeconds) ||
                !StoryScriptValidator.ValidTime(snapshot.NextNodeEarliestSeconds) ||
                !KnownNode(snapshot.CurrentNodeId) || !KnownNode(snapshot.NextNodeId) ||
                !Enum.IsDefined(typeof(StoryPlayerState), snapshot.PlayerState) ||
                snapshot.PlayerState == StoryPlayerState.Idle || snapshot.PlayerState == StoryPlayerState.Loading ||
                snapshot.PlayerState == StoryPlayerState.Failed)
                throw new InvalidOperationException("The saved progress does not match this StoryScript.");
            if (snapshot.PlayerState == StoryPlayerState.WaitingForChoice &&
                FindNode(snapshot.CurrentNodeId)?.Type != "choice")
                throw new InvalidOperationException("The saved choice menu refers to a missing choice node.");
            if (snapshot.SelectedChoices == null || snapshot.DispatchedEventIds == null ||
                snapshot.PendingVoiceEventIds == null)
                throw new InvalidOperationException("The saved progress is missing its event or choice cursor.");

            foreach (var selection in snapshot.SelectedChoices)
            {
                var option = choices[selection.Key].FirstOrDefault(choice => choice.ChoiceId == selection.Value);
                if (option == null || ChoiceTarget(option) == null)
                    throw new InvalidOperationException($"Saved choice '{selection.Value}' is unavailable.");
            }
            var events = new HashSet<string>(StringComparer.Ordinal);
            foreach (string eventId in snapshot.DispatchedEventIds)
                if (scheduler.Find(eventId) == null || !events.Add(eventId))
                    throw new InvalidOperationException($"Invalid saved event cursor '{eventId}'.");
            foreach (string eventId in snapshot.PendingVoiceEventIds)
                if (!events.Contains(eventId) || scheduler.Find(eventId)?.Track.Type != "voice" ||
                    invalidEventBindings.ContainsKey(eventId))
                    throw new InvalidOperationException($"Invalid saved voice '{eventId}'.");
        }

        void RestartCursor()
        {
            scheduler = new StoryScheduler(Script.Tracks);
            CurrentNode = null;
            CurrentEvent = null;
            nextNodeId = string.IsNullOrEmpty(Script.EntryNodeId) ? Script.Nodes[0].NodeId : Script.EntryNodeId;
            branchScope = StoryScheduler.Scope(FindNode(nextNodeId)?.BranchScope);
            clock.SetTime(0);
            nodeEarliestSeconds = 0;
            reachedEnd = false;
            Buffering = false;
            selectedChoices.Clear();
            dispatchedIds.Clear();
            visitedNodes.Clear();
        }

        void Prepare()
        {
            prepared = true;
            dispatcher.Prepare(Script);
        }

        void RequestEnd()
        {
            reachedEnd = true;
            nextNodeId = null;
            FinishIfDrained();
        }

        void FinishIfDrained()
        {
            if (!reachedEnd || pendingVoices.Count != 0 || State != StoryPlayerState.Playing) return;
            voiceGeneration++;
            try { if (prepared) dispatcher.Complete(clock.Seconds); }
            catch (Exception error) { Report("presentation_cleanup_failed", "error", error.Message); }
            ChangeState(StoryPlayerState.Completed);
        }

        void InterruptVoices()
        {
            voiceGeneration++;
            pendingVoices.Clear();
            dispatcher.StopVoice();
        }

        void ResetPresentation()
        {
            voiceGeneration++;
            pendingVoices.Clear();
            if (!prepared) return;
            prepared = false;
            try { dispatcher.Reset(); }
            catch (Exception error) { Report("presentation_cleanup_failed", "error", error.Message); }
        }

        bool ChangePause(StoryPlayerState state, bool paused)
        {
            try
            {
                dispatcher.SetPaused(paused);
                return ChangeState(state);
            }
            catch (Exception error)
            {
                return Fail("presentation_pause_failed", error.Message);
            }
        }

        bool ChangeState(StoryPlayerState state)
        {
            if (State != state)
            {
                State = state;
                StateChanged?.Invoke(state);
            }
            return state != StoryPlayerState.Failed;
        }

        bool Fail(string code, string message, StorySourceReference source = null)
        {
            Report(code, "error", message, source);
            ResetPresentation();
            return ChangeState(StoryPlayerState.Failed);
        }

        void Report(string code, string severity, string message, StorySourceReference source = null,
            string eventId = null, string nodeId = null) =>
            Report(new StoryDiagnostic
            {
                Code = code, Severity = severity, Message = message, Source = source, Stage = "runtime",
                EventId = eventId, NodeId = nodeId
            });

        void Report(StoryDiagnostic issue)
        {
            diagnostics.Add(issue);
            Diagnostic?.Invoke(issue);
        }

        StoryNode FindNode(string nodeId) =>
            !string.IsNullOrEmpty(nodeId) && nodes.TryGetValue(nodeId, out var node) ? node : null;

        bool KnownNode(string nodeId) => string.IsNullOrEmpty(nodeId) || FindNode(nodeId) != null;

        double NodeTime(StoryNode node) =>
            Math.Max(clock.Seconds, Math.Max(node.SourceTimeSeconds, nodeEarliestSeconds));

        string EdgeTarget(string nodeId, string choiceId) =>
            edges.TryGetValue((nodeId, choiceId), out string target) ? target : null;

        StoryNode FindChoiceTarget(string choiceId)
        {
            if (State != StoryPlayerState.WaitingForChoice) return null;
            var choice = choices[CurrentNode.NodeId].FirstOrDefault(option => option.ChoiceId == choiceId);
            return choice == null ? null : ChoiceTarget(choice);
        }

        StoryNode ChoiceTarget(StoryChoice choice) => FindNode(string.IsNullOrEmpty(choice.TargetNodeId)
            ? EdgeTarget(choice.NodeId, choice.ChoiceId)
            : choice.TargetNodeId);

        static bool RestoresState(string trackType) => trackType is "background" or "actor_layout" or
            "camera" or "expression" or "bgm" or "body_motion" or "face_motion" or "state_change" or "actor_behavior";
    }
}
