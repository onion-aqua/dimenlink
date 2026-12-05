using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using UnityEngine;

namespace Campus.Story
{
    [DefaultExecutionOrder(-40)]
    public sealed class ShowcaseStorySession : MonoBehaviour
    {
        public StoryPlayer Player { get; private set; }
        public float PlaybackSpeed => Player?.PlaybackSpeed ?? 1f;
        public bool IsLoading { get; private set; }
        public string Error { get; private set; }
        public string ProgressNotice { get; private set; }
        public IReadOnlyCollection<StoryActorRuntime> Actors => actors.Actors;
        public bool TryGetActor(string slotId, out StoryActorRuntime actor) => actors.TryGet(slotId, out actor);
        public string ActorStatus => Actors.Count > 0
            ? string.Join("  |  ", Actors.Select(actor =>
                $"{actor.ActorSlotId} · {actor.OutfitId} · {actor.Reactions?.ActiveBehaviorAction ?? "idle"} · {actor.Reactions?.StoryFaceId}"))
            : "角色尚未就绪";
        public Action ExitRequested { get; set; }
        public Action<StoryPlayer> BeforeExit { get; set; }
        internal bool ExitOnCompletion { get; set; }

        ShowcaseApp app;
        ShowcaseStoryDispatcher dispatcher;
        StoryGeneratedAudio generatedAudio;
        StoryCaptionView view;
        Coroutine loading, continuation;
        bool reportedBuffering;
        double lastStoryFrameAt;
        readonly StoryActorRuntimeRegistry actors = new();
#if UNITY_EDITOR
        double previewStarted = -1, previewTimelineStart, previewDuration;
#endif

        sealed class ActorBinding
        {
            public StoryActor Actor;
            public ShowcaseCharacter CatalogEntry;
            public ResourceRequest Prefab, Motion, Face, Physics;
        }

        internal sealed class SelectedScript : IStoryScriptRepository
        {
            readonly StoryScript script;
            public SelectedScript(StoryScript script) => this.script = script;
            public StoryScript Load(string scriptId) => scriptId == script.ScriptId
                ? script : throw new InvalidOperationException("找不到剧本 " + scriptId);
        }

        sealed class LocalProgress : IStoryProgressStore
        {
            const string Key = "Campus.Story.Progress.";

            public StoryProgressSnapshot Load(string instanceId)
            {
                string json = PlayerPrefs.GetString(Key + instanceId, "");
                return json.Length == 0 ? null : StoryJson.Read<StoryProgressSnapshot>(json);
            }

            public void Save(StoryProgressSnapshot snapshot)
            {
                PlayerPrefs.SetString(Key + snapshot.StoryInstanceId, StoryJson.Write(snapshot));
                PlayerPrefs.Save();
            }
        }

        void Awake() => app = GetComponent<ShowcaseApp>();

        public void Load(StoryScript script, string instanceId = null, bool restore = false, string revisionDirectory = null,
            bool requirePackagedAudio = false, bool liquidCaptions = false, bool darkCaptions = false,
            bool liquidControls = false, StoryGlassSettings glassSettings = null)
            => StartLoad(script, instanceId, restore, editorVerification: false, revisionDirectory, requirePackagedAudio,
                liquidCaptions, darkCaptions, liquidControls, glassSettings);

        #if UNITY_EDITOR
        public void LoadForVerification(StoryScript script, string instanceId = null, bool restore = false, string revisionDirectory = null)
            => StartLoad(script, instanceId, restore, editorVerification: true, revisionDirectory);

        public bool PreviewAnimation(string eventId)
        {
            if (Player?.State != StoryPlayerState.Ready || dispatcher == null) return false;
            foreach (var track in Player.Script.Tracks)
            {
                if (track.Type is not ("body_motion" or "face_motion" or "expression")) continue;
                var performance = track.Events.Find(item => item.EventId == eventId);
                if (performance == null) continue;
                dispatcher.Reset();
                dispatcher.Prepare(Player.Script);
                var result = dispatcher.Dispatch(track, performance, 0, restoring: false, _ => { });
                if (result.Status != StoryDispatchStatus.Completed)
                {
                    dispatcher.Reset();
                    return false;
                }
                previewStarted = Time.realtimeSinceStartupAsDouble;
                previewTimelineStart = performance.StartSeconds;
                previewDuration = Math.Max(.6, performance.DurationSeconds ?? 1.5);
                return true;
            }
            return false;
        }
        #endif

        void StartLoad(StoryScript script, string instanceId, bool restore, bool editorVerification, string revisionDirectory,
            bool requirePackagedAudio = false, bool liquidCaptions = false, bool darkCaptions = false,
            bool liquidControls = false, StoryGlassSettings glassSettings = null)
        {
            Release();
            Error = null;
            ProgressNotice = null;
            if (script == null || script.Actors == null || script.Actors.Count == 0)
            {
                Error = "剧本需要至少一个已声明的演员槽。";
                return;
            }
            IsLoading = true;
            var pendingLoad = StartCoroutine(LoadActors(script, instanceId ?? script.ScriptId, restore, editorVerification,
                revisionDirectory, requirePackagedAudio, liquidCaptions, darkCaptions, liquidControls, glassSettings));
            if (IsLoading) loading = pendingLoad;
        }

        IEnumerator LoadActors(StoryScript script, string instanceId, bool restore, bool editorVerification,
            string revisionDirectory, bool requirePackagedAudio, bool liquidCaptions, bool darkCaptions,
            bool liquidControls, StoryGlassSettings glassSettings)
        {
            var registry = StoryAssetRegistry.LoadDefault();
            if (registry == null)
            {
                Fail("找不到剧情资源注册表。");
                yield break;
            }
            if (app == null || app.viewerCamera == null || app.DressingRoom != null)
            {
                Fail("剧情舞台或相机尚未就绪。");
                yield break;
            }

            var bindings = new List<ActorBinding>(script.Actors.Count);
            var slots = new HashSet<string>(StringComparer.Ordinal);
            foreach (var actor in script.Actors)
            {
                if (string.IsNullOrWhiteSpace(actor?.SlotId) || !slots.Add(actor.SlotId) ||
                    string.IsNullOrWhiteSpace(actor.CharacterId) || string.IsNullOrWhiteSpace(actor.OutfitId))
                {
                    Fail("剧本角色槽、角色 ID 或服装 ID 无效。");
                    yield break;
                }
                if (!registry.TryResolve("character", actor.CharacterId, "character." + actor.OutfitId,
                        actor.CharacterId, actor.OutfitId, editorVerification, out var asset, out var explanation))
                {
                    Fail(explanation);
                    yield break;
                }
                var entry = app.FindStoryCharacter(actor.CharacterId, actor.OutfitId);
                if (entry == null || entry.resourcePath != asset.ResourcesPath)
                {
                    Fail("角色目录与剧情资源不一致 " + actor.OutfitId);
                    yield break;
                }
                bindings.Add(new ActorBinding { Actor = actor, CatalogEntry = entry });
            }

            foreach (var binding in bindings)
            {
                var entry = binding.CatalogEntry;
                binding.Prefab = Resources.LoadAsync<GameObject>(entry.resourcePath);
                binding.Motion = Resources.LoadAsync<ShowcaseReactionProfile>(ShowcaseApp.ReactionPath(entry));
                binding.Face = Resources.LoadAsync<ShowcaseFaceDetailProfile>("Showcase/FaceDetails/" + binding.Actor.CharacterId);
                binding.Physics = Resources.LoadAsync<ShowcaseOriginalPhysicsProfile>(ShowcaseApp.PhysicsPath(entry));
            }
            generatedAudio = new StoryGeneratedAudio();
            yield return generatedAudio.Load(script, revisionDirectory);
            if (requirePackagedAudio && generatedAudio.LoadError != null)
            {
                Fail(generatedAudio.LoadError);
                yield break;
            }
            foreach (var binding in bindings)
            {
                yield return binding.Prefab;
                yield return binding.Motion;
                yield return binding.Face;
                yield return binding.Physics;
                if (binding.Prefab.asset == null ||
                    binding.Motion.asset is not ShowcaseReactionProfile { idle: not null })
                {
                    Fail("角色模型或待机动画缺失 " + binding.Actor.OutfitId);
                    yield break;
                }
            }
            if (app == null || app.viewerCamera == null)
            {
                Fail("剧情相机已释放。");
                yield break;
            }

            try
            {
                foreach (var binding in bindings)
                {
                    var actor = new StoryActorRuntime(app, binding.Actor);
                    actors.Register(actor);
                    actor.Bind(app, binding.CatalogEntry, (GameObject)binding.Prefab.asset,
                        (ShowcaseReactionProfile)binding.Motion.asset, binding.Face.asset as ShowcaseFaceDetailProfile,
                        binding.Physics.asset as ShowcaseOriginalPhysicsProfile);
                    if (script.Source?.Type == "generated") actor.SetPresence(false);
                }
                Ready(script, instanceId, restore, editorVerification, registry, liquidCaptions, darkCaptions, liquidControls,
                    glassSettings);
            }
            catch (Exception error)
            {
                Fail(error.Message);
            }
            IsLoading = false;
            loading = null;
        }

        void Ready(StoryScript script, string instanceId, bool restore, bool editorVerification,
            StoryAssetRegistry registry, bool liquidCaptions, bool darkCaptions, bool liquidControls,
            StoryGlassSettings glassSettings)
        {
            view = new StoryCaptionView(this, app.uiFont, app.viewerCamera, liquidCaptions, darkCaptions, liquidControls,
                glassSettings: glassSettings);
            app.SetInterfaceBlocked(this, true);
            dispatcher = new ShowcaseStoryDispatcher(app, registry, actors, view.ShowNode, editorVerification, generatedAudio);
            var store = new LocalProgress();
            Player = new StoryPlayer(new SelectedScript(script), dispatcher, store);
            Player.Diagnostic += LogDiagnostic;
            Player.StateChanged += OnPlayerStateChanged;
            if (!Player.LoadScript(script.ScriptId, instanceId))
                throw new InvalidOperationException(Player.Diagnostics.LastOrDefault()?.Message ?? "剧本未通过校验。");
            app.SetStoryStage(true);
            foreach (var actor in Actors)
                Debug.Log($"STORY_ACTOR_READY slot={actor.ActorSlotId} character={actor.CharacterId} outfit={actor.OutfitId}");
            if (!restore) return;
            var saved = store.Load(instanceId);
            if (saved == null || saved.PlayerState is StoryPlayerState.Completed or StoryPlayerState.Stopped) return;
            if (RestoreProgress(instanceId)) return;
            if (Player.State != StoryPlayerState.Ready)
                throw new InvalidOperationException(Player.Diagnostics.LastOrDefault()?.Message ?? "保存的剧情进度无法恢复。");
            ProgressNotice = "该进度的剧本版本不可用。选择播放可从头开始。";
            Debug.Log("STORY_PROGRESS_RESTART_REQUIRED script=" + script.ScriptId);
        }

        internal bool RestoreProgress(string instanceId)
        {
            if (Player?.RestoreProgress(instanceId) != true) return false;
            dispatcher.RestoreSpeakerCamera(Player.VisitedNodes);
            return true;
        }

        internal void Follow(StoryPlaybackBuffer buffer)
        {
            if (buffer.Complete) return;
            Player.ExpectContinuation();
            continuation = StartCoroutine(FollowUpdates(buffer));
        }

        IEnumerator FollowUpdates(StoryPlaybackBuffer buffer)
        {
            var interval = new WaitForSecondsRealtime(.15f);
            while (!buffer.Complete)
            {
                yield return interval;
                StoryScript update;
                try { update = buffer.ReadUpdate(); }
                catch (Exception error)
                {
                    Debug.LogWarning("STORY_CONTINUATION_FAILED " + error.Message);
                    Player.EndContinuation();
                    break;
                }
                if (update == null) continue;
                yield return generatedAudio.Load(update, buffer.Directory);
                dispatcher.RegisterCameraCues(update);
                Player.Extend(update, buffer.Complete);
            }
            continuation = null;
        }

        void Update()
        {
            if (Player == null || IsLoading) return;
#if UNITY_EDITOR
            if (previewStarted >= 0)
            {
                double elapsed = Time.realtimeSinceStartupAsDouble - previewStarted;
                if (Player.State == StoryPlayerState.Ready && elapsed < previewDuration)
                {
                    dispatcher.Tick(previewTimelineStart + elapsed);
                    return;
                }
                if (Player.State == StoryPlayerState.Ready) dispatcher.Reset();
                previewStarted = -1;
            }
#endif
            double now = Time.realtimeSinceStartupAsDouble;
            double elapsedSinceFrame = now - lastStoryFrameAt;
            lastStoryFrameAt = now;
            Player.Tick(elapsedSinceFrame);
            if (Player.Buffering != reportedBuffering)
            {
                reportedBuffering = Player.Buffering;
                Debug.Log($"STORY_BUFFERING active={reportedBuffering} seconds={Player.CurrentTimeSeconds:F3}");
            }
            if (Player.State != StoryPlayerState.Ready) ProgressNotice = null;
            dispatcher.Tick(Player.CurrentTimeSeconds);
            if (ExitOnCompletion && Player.State == StoryPlayerState.Completed)
            {
                Exit();
                return;
            }
            view.Refresh(Player);
        }

        void OnPlayerStateChanged(StoryPlayerState state)
        {
            if (state == StoryPlayerState.Playing)
                lastStoryFrameAt = Time.realtimeSinceStartupAsDouble;
        }

        public void SetPlaybackSpeed(float speed)
        {
            if (Player == null || PlaybackSpeed == speed) return;
            Player.SetPlaybackSpeed(speed);
            dispatcher.SetPlaybackSpeed(speed);
            Debug.Log($"STORY_PLAYBACK_SPEED speed={speed:F0} seconds={Player.CurrentTimeSeconds:F3}");
        }

        public void Exit()
        {
            SaveForExit();
            BeforeExit?.Invoke(Player);
            var callback = ExitRequested;
            Release();
            callback?.Invoke();
        }

        public void SaveForExit()
        {
            if (Player?.State is StoryPlayerState.Playing or StoryPlayerState.Paused or
                StoryPlayerState.WaitingForChoice or StoryPlayerState.Completed)
                Player.SaveProgress();
        }

        void Fail(string message)
        {
            Error = message;
            loading = null;
            Release();
            Debug.LogWarning("STORY_LOAD_FAILED " + message);
        }

        void LogDiagnostic(StoryDiagnostic item)
        {
            if (item.Severity == "error")
                Debug.LogWarning($"STORY_ERROR {item.Stage} {item.Code} source={item.Source?.File}:{item.Source?.Line} event={item.EventId} node={item.NodeId} {item.Message}");
        }

        void OnApplicationPause(bool paused)
        {
            if (!paused) return;
            if (Player?.State == StoryPlayerState.Playing) Player.Pause();
            SaveForExit();
        }

        void Release()
        {
#if UNITY_EDITOR
            previewStarted = -1;
#endif
            if (loading != null) StopCoroutine(loading);
            if (continuation != null) StopCoroutine(continuation);
            continuation = null;
            reportedBuffering = false;
            loading = null;
            IsLoading = false;
            var player = Player;
            Player = null;
            if (player != null)
            {
                player.Diagnostic -= LogDiagnostic;
                player.StateChanged -= OnPlayerStateChanged;
                player.Stop();
            }
            dispatcher?.Dispose();
            dispatcher = null;
            generatedAudio?.Dispose();
            generatedAudio = null;
            actors.DisposeAll();
            view?.Dispose();
            view = null;
            if (app != null) app.SetInterfaceBlocked(this, false);
        }

        void OnDestroy()
        {
            ExitRequested = null;
            Release();
        }
    }
}
