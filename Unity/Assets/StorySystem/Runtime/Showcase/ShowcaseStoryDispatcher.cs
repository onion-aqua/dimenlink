using System;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Story
{
    sealed class ShowcaseStoryDispatcher : IStoryEventDispatcher, IStoryActorProgress, IDisposable
    {
        readonly Dictionary<string, (ShowcaseCallEffects player, Transform temporaryAnchor, double end)> storyEffects = new();
        bool effectsPaused;
        readonly ShowcaseApp app;
        readonly StoryAssetRegistry registry;
        readonly StoryActorRuntimeRegistry actors;
        readonly bool editorVerification;
        Action<StoryNode> show;
        readonly StoryAudioChannels audio;
        StoryGeneratedAudio generatedAudio;
        StoryStreamingAudio encounterSpeech;
        readonly bool encounter;
        double encounterTime;
        readonly Camera camera;
        readonly CameraPose initialCamera;
        readonly bool initialSunset;
        StorySceneStage sceneStage;
        StoryCameraBackdrop backdrop;
        double tweenStart, tweenDuration;
        CameraPose tweenFrom, tweenTo;
        StoryEase cameraEase;
        bool hasTween, prepared, disposed;
        bool generatedPerformance, useGeneratedCast;
        StoryActorRuntime dialogueSpeaker, priorDialogueSpeaker;
        StoryActorRuntime cameraSpeaker, pendingCameraSpeaker;
        readonly HashSet<string> directedCameraNodes = new();
        string activeShot, activeSide, activePitch;
        string activeDirectorShot;
        StoryActorRuntime openingSpeaker;
        StoryActorRuntime encounterBeatSpeaker;
        StoryActorRuntime entranceCameraActor;
        StageMotion entranceMotion, exitMotion;
        JObject handheldCatalog;
        const string HandheldResources = "StorySystem/Handheld/";
        bool hasStageCues;
        const double MotionCameraLead = .28;
        StoryActorRuntime motionSpeaker;
        Bounds motionHeadBounds;
        double motionCameraStart;
        CameraPose motionCameraFrom, motionCameraTo;
        bool motionCameraFramed;

        sealed class StageMotion
        {
            internal AnimationClip Clip;
            internal float Start, Length, Distance;
            internal Vector3 Direction;
            internal float[] Progress;
        }

        void LoadStageMotions()
        {
            const string path = "StorySystem/StageTransitions/";
            var manifest = Resources.Load<TextAsset>(path + "provenance");
            if (manifest == null) return;
            foreach (var row in JObject.Parse(manifest.text)["entries"])
            {
                string id = (string)row["sourceId"];
                var travel = row["travel"];
                if (travel == null) continue;
                float start = (float)travel["start"];
                var motion = new StageMotion
                {
                    Clip = Resources.Load<AnimationClip>(path + id),
                    Start = start,
                    Length = (float)travel["end"] - start,
                    Distance = (float)travel["distance"],
                    Direction = new Vector3((float)travel["x"], 0, (float)travel["z"]),
                    Progress = travel["progress"].Values<float>().ToArray()
                };
                if (id == "mot_all_chr_cmmn_enter-001_in") entranceMotion = motion;
                else if (id == "mot_all_chr_cmmn_exit-001_in") exitMotion = motion;
            }
        }

        struct CameraPose
        {
            public Vector3 Position;
            public Quaternion Rotation;
            public float FieldOfView, Near, Far;

            public static CameraPose Read(Camera camera) => new()
            {
                Position = camera.transform.position, Rotation = camera.transform.rotation,
                FieldOfView = camera.fieldOfView, Near = camera.nearClipPlane, Far = camera.farClipPlane
            };

            public void Apply(Camera camera)
            {
                if (camera == null) return;
                camera.transform.SetPositionAndRotation(Position, Rotation);
                camera.fieldOfView = FieldOfView;
                camera.nearClipPlane = Near;
                camera.farClipPlane = Far;
            }

            public static CameraPose Mix(CameraPose from, CameraPose to, float amount) => new()
            {
                Position = Vector3.LerpUnclamped(from.Position, to.Position, amount),
                Rotation = Quaternion.SlerpUnclamped(from.Rotation, to.Rotation, amount),
                FieldOfView = Mathf.LerpUnclamped(from.FieldOfView, to.FieldOfView, amount),
                Near = Mathf.LerpUnclamped(from.Near, to.Near, amount),
                Far = Mathf.LerpUnclamped(from.Far, to.Far, amount)
            };
        }

        public ShowcaseStoryDispatcher(ShowcaseApp app, StoryAssetRegistry registry,
            StoryActorRuntimeRegistry actors, Action<StoryNode> show, bool editorVerification = false,
            StoryGeneratedAudio generatedAudio = null, bool encounter = false)
        {
            this.app = app;
            this.registry = registry;
            this.actors = actors;
            this.editorVerification = editorVerification;
            this.generatedAudio = generatedAudio;
            this.encounter = encounter;
            this.show = show;
            camera = app.viewerCamera;
            initialCamera = CameraPose.Read(camera);
            initialSunset = app.IsSunset;
            audio = new StoryAudioChannels(app.gameObject);
        }

        internal void BeginEncounterBeat(StoryGeneratedAudio nextAudio, StoryActorRuntime speaker,
            StoryStreamingAudio speech = null)
        {
            generatedAudio = nextAudio;
            encounterBeatSpeaker = speaker;
            encounterSpeech = speech;
        }

        internal void SetEncounterBackground(StoryAsset asset) => SetBackground(asset.LoadAsset<Texture2D>());

        internal void HideEncounterBackground() => backdrop?.Hide();

        bool UsingBackdrop => backdrop?.IsVisible == true;

        internal void FrameEncounterActor(StoryActorRuntime actor)
        {
            pendingCameraSpeaker = null;
            FrameSpeaker(actor, encounterTime, "speaker_upper_body", null, null);
            PositionBackdrop();
        }

        internal void RefreshEncounterFrame(StoryActorRuntime fallback)
        {
            if (cameraSpeaker != null && !string.IsNullOrEmpty(activeShot))
            {
                FrameSpeaker(cameraSpeaker, encounterTime, activeShot, activeSide, activePitch);
                PositionBackdrop();
            }
            else if (fallback != null)
                FrameEncounterActor(fallback);
            else
                CenterEncounterBackground();
        }

        internal void FrameEncounterWaiting(StoryActorRuntime actor)
        {
            pendingCameraSpeaker = null;
            FrameSpeaker(cameraSpeaker is { IsPresent: true } ? cameraSpeaker : actor, encounterTime, "knee_up", null, null);
            PositionBackdrop();
        }

        internal void CenterEncounterBackground()
        {
            camera.transform.SetPositionAndRotation(app.transform.TransformPoint(new Vector3(0, 1.34f, 3.2f)),
                app.transform.rotation * Quaternion.Euler(5, 180, 0));
            camera.fieldOfView = 41f;
            PositionBackdrop();
        }

        internal void EndEncounterBeat(double duration)
        {
            ClearStoryEffects();
            encounterTime += duration;
            prepared = false;
            audio.Reset();
            generatedAudio = null;
            encounterBeatSpeaker = null;
            encounterSpeech = null;
        }

        internal void FinishEncounter()
        {
            ClearStoryEffects();
            dialogueSpeaker = priorDialogueSpeaker = cameraSpeaker = pendingCameraSpeaker = null;
            encounterTime = 0;
            foreach (var actor in actors.Actors)
            {
                actor.ResetGaze();
                actor.Reactions?.EndStoryPerformance();
                actor.ExpressionEventId = null;
            }
        }

        public void Prepare(StoryScript script)
        {
            if (disposed) throw new ObjectDisposedException(nameof(ShowcaseStoryDispatcher));
            if (app == null || camera == null)
                throw new InvalidOperationException("剧情舞台还未就绪。");
            prepared = true;
            generatedPerformance = encounter || script.Source?.Type == "generated";
            foreach (var actor in actors.Actors)
                actor.HeadTurnScale = generatedPerformance ? .5f : 1f;
            directedCameraNodes.Clear();
            if (generatedPerformance) RegisterCameraCues(script);
            useGeneratedCast = !encounter && generatedPerformance && script.Actors.Count > 1 &&
                !script.Tracks.Any(track => track.Type == "actor_layout");
            openingSpeaker = null;
            if (generatedPerformance && !encounter)
                foreach (var node in script.Nodes)
                    if (node.Type == "dialogue" && actors.TryGet(node.SpeakerSlotId, out openingSpeaker)) break;
            if (!encounter)
            {
                dialogueSpeaker = priorDialogueSpeaker = null;
                cameraSpeaker = pendingCameraSpeaker = entranceCameraActor = null;
                activeDirectorShot = null;
                hasStageCues = generatedPerformance && script.Tracks.Any(track => track.Events.Any(cue =>
                    cue.Operation is "story_enter" or "story_exit"));
                if (hasStageCues && entranceMotion == null) LoadStageMotions();
            }
            foreach (var binding in script.Actors)
            {
                if (!actors.TryGet(binding.SlotId, out var actor) || actor.Reactions == null ||
                    (!encounter && !actor.Reactions.BeginStoryPerformance()))
                    throw new InvalidOperationException("角色动作图还未就绪 " + binding.SlotId);
                if (!encounter) actor.SetLayout(actor.InitialLayout);
                if (!encounter && generatedPerformance) actor.SetPresence(false);
            }
            if (encounter)
            {
                foreach (var actor in actors.Actors)
                    if (actor.IsPresent && !actor.Reactions.IsStoryPerformance && !actor.Reactions.BeginStoryPerformance())
                        throw new InvalidOperationException("角色动作图还未就绪 " + actor.ActorSlotId);
                return;
            }
            app.SetStoryStage(true);
            app.SetSunset(false);
            if (script.Scene is { } scene)
            {
                if (!string.IsNullOrEmpty(scene.RuntimeSceneId))
                {
                    if (!TryLiveStage(null, scene.RuntimeSceneId, out var reason))
                        throw new InvalidOperationException(reason);
                }
                else
                    TryLiveStage(scene.BackgroundSourceId, null, out _);
            }
            if (sceneStage == null) PlaceGeneratedCast();
            if (generatedPerformance)
                foreach (var actor in actors.Actors) actor.MarkStage();
        }

        internal void RegisterCameraCues(StoryScript script)
        {
            foreach (var track in script.Tracks.Where(track => track.Type == "camera"))
                foreach (var cue in track.Events)
                    if ((string)cue.Data?["dialogueAnchorNodeId"] is string node &&
                        (cue.Data["cameraIntent"] != null || cue.Data["encounterFraming"] != null))
                        directedCameraNodes.Add(node);
        }

        void PlaceGeneratedCast()
        {
            if (!useGeneratedCast) return;
            var cast = actors.Actors.ToArray();
            var points = StorySceneStage.CastPoints(sceneStage, cast.Select(actor => actor.ReadLayout().Position).ToArray());
            for (int i = 0; i < cast.Length; i++) cast[i].SetCastPoint(points[i]);
        }

        public void ShowNode(StoryNode node)
        {
            if (!encounter && generatedPerformance && actors.TryGet(node.SpeakerSlotId, out var speaker))
            {
                if (!hasStageCues) speaker.SetPresence(true);
                if (entranceCameraActor != null)
                {
                    entranceCameraActor = null;
                    cameraSpeaker = null;
                }
            }
            show?.Invoke(node);
            if (encounterSpeech != null && encounterSpeech.NodeId == node.NodeId)
                audio.PlayStream(encounterSpeech, encounterBeatSpeaker);
            if (generatedPerformance && node.Type is ("dialogue" or "narration"))
            {
                ApplyDialogueAttention(node);
                QueueSpeakerCamera(node);
            }
            if (node.Type is "dialogue" or "narration")
                Debug.Log($"STORY_NODE id={node.NodeId} time={node.SourceTimeSeconds:F3} line={node.Source?.Line}");
        }

        bool QueueSpeakerCamera(StoryNode node)
        {
            if (node.Type != "dialogue" || !actors.TryGet(node.SpeakerSlotId, out var speaker)) return false;
            if (directedCameraNodes.Contains(node.NodeId)) return true;
            activeDirectorShot = null;
            pendingCameraSpeaker = speaker;
            return true;
        }

        internal void RestoreSpeakerCamera(IReadOnlyList<StoryNode> visited)
        {
            if (generatedPerformance && !encounter && !hasStageCues)
                foreach (var node in visited)
                    if (actors.TryGet(node.SpeakerSlotId, out var actor)) actor.SetPresence(true);
            if (!generatedPerformance || pendingCameraSpeaker != null) return;
            for (int i = visited.Count - 1; i >= 0; i--)
                if (QueueSpeakerCamera(visited[i])) return;
        }

        void ApplyDialogueAttention(StoryNode node)
        {
            actors.TryGet(node.SpeakerSlotId, out var source);
            if (source != null && source.IsPresent && dialogueSpeaker != source)
            {
                priorDialogueSpeaker = dialogueSpeaker;
                dialogueSpeaker = source;
            }

            var partner = priorDialogueSpeaker;
            if (source != null && (partner == null || !partner.IsPresent))
                foreach (var actor in actors.Actors)
                    if (actor != source && actor.IsPresent)
                    {
                        partner = actor;
                        break;
                    }
            if (encounter && node.Data?["targetCharacterIds"] is JArray targets)
            {
                partner = null;
                foreach (string target in targets.Values<string>())
                    if (actors.TryGet(target, out var intended) && intended != source && intended.IsPresent)
                    {
                        partner = intended;
                        break;
                    }
            }
            foreach (var actor in actors.Actors)
            {
                if (!actor.IsPresent) continue;
                var target = actor == dialogueSpeaker ? partner : dialogueSpeaker;
                if (target?.IsPresent == false) target = null;
                actor.SetDialogueAttention(target, actor == source && node.Type == "dialogue",
                    encounterTime + node.SourceTimeSeconds, node.DurationSeconds.GetValueOrDefault());
            }
        }

        public StoryDispatchResult Dispatch(StoryTrack track, StoryEvent performance, double elapsed,
            bool restoring, Action<StoryDispatchResult> completed)
        {
            if (!prepared)
                return new(StoryDispatchStatus.Skipped, "剧情舞台已释放。");
            var start = encounterTime + performance.StartSeconds;
            var time = start + elapsed;
            StoryActorRuntime actor = null;
            if (!string.IsNullOrEmpty(track.ActorSlotId) &&
                (!actors.TryGet(track.ActorSlotId, out actor) || actor.Reactions == null))
                return new(StoryDispatchStatus.Skipped, "剧情角色槽未就绪 " + track.ActorSlotId);

            if (encounter && track.Type is ("background" or "actor_layout"))
                return new(StoryDispatchStatus.Skipped, "沿用当前偶遇场景与角色站位。");

            switch (track.Type)
            {
                case "actor_layout":
                    return actor == null ? MissingActor() : ActorLayoutEvent(actor, performance, time);
                case "actor_behavior" when !encounter && generatedPerformance && performance.Operation is ("story_enter" or "story_exit"):
                    if (actor == null) return MissingActor();
                    StageMove(actor, performance.Operation == "story_enter", start, time, performance.DurationSeconds ?? 1);
                    return Done();
                case "actor_behavior" when !encounter && generatedPerformance && performance.Operation == "story_handheld":
                    return actor == null ? MissingActor() : HandheldEvent(actor, performance, start, time);
                case "actor_behavior" when performance.Operation == "story_effect":
                case "effect" when performance.Operation == "effect":
                    return PlayStoryEffect(track, performance, actor, start, elapsed);
                case "actor_behavior" when performance.Operation == "story_return_to_idle":
                    if (actor == null) return MissingActor();
                    actor.Reactions.ReturnStoryBodyToIdle();
                    return Done();
                case "actor_behavior" when encounter && performance.Operation == "story_practice":
                    return PracticeMotionEvent(actor, performance, start, time);
                case "actor_behavior" when performance.Operation == "story_gaze":
                    if (actor == null) return MissingActor();
                    actor.Reactions.SampleStoryPerformance(time);
                    string targetSlot = (string)performance.Data?["targetActorSlotId"];
                    StoryActorRuntime target = null;
                    if (targetSlot != null && (!actors.TryGet(targetSlot, out target) || target == actor))
                        return new(StoryDispatchStatus.Skipped, "剧情视线目标不可用。");
                    var stageCenter = new Vector3(0, 1.45f, 1.7f);
                    var point = (string)performance.Data?["stagePointId"] == "stage_center"
                        ? (Vector3?)(encounter ? actor.PointInActorSpace(stageCenter) :
                            sceneStage?.WorldPoint(stageCenter) ?? app.transform.TransformPoint(stageCenter)) : null;
                    return actor.SetGaze(target, (string)performance.Data?["targetBone"] == "Chest", point,
                        (bool?)performance.Data?["stop"] == true, start,
                        performance.DurationSeconds ?? 0) ? Done() :
                        new(StoryDispatchStatus.Skipped, "剧情视线缺少头部绑定。");
                case "camera":
                    if (encounter || generatedPerformance && performance.Data?["cameraIntent"] != null)
                        return DispatchDialogueCamera(performance, time);
                    if (!registry.TryResolve("camera", "inline", "camera.inline", null, null,
                            editorVerification, out _, out var cameraReason))
                        return new(StoryDispatchStatus.Skipped, cameraReason);
                    SampleCamera(time);
                    return CameraEvent(performance, elapsed);
                case "bgm" when performance.Operation == "bgmstop":
                    audio.StopTrack("bgm");
                    return Done();
                case "background" when performance.SourceAssetId == null && performance.RuntimeAssetId == null:
                    return new(StoryDispatchStatus.Skipped, "背景布局缺少可解析的资源 ID。");
                case "voice" when StoryGeneratedAudio.IsGenerated(performance):
                    return generatedAudio == null
                        ? new(StoryDispatchStatus.Skipped, "生成语音仓库不可用，使用字幕。")
                        : generatedAudio.TryGet(performance.EventId, out var voiceClip, out var voiceReason,
                            out int firstNonSilentFrame)
                            ? audio.Play(track, performance, voiceClip, false, elapsed, actor, completed,
                                generatedAudio.ReportPlayback, firstNonSilentFrame)
                            : FailedGeneratedVoice(voiceReason);
                case "background":
                case "voice":
                case "bgm":
                case "sfx":
                    break;
                case "body_motion":
                case "face_motion":
                case "expression":
                    if (actor == null) return MissingActor();
                    break;
                default:
                    return new(StoryDispatchStatus.Skipped, performance.Operation + " 的执行语义尚未确认。");
            }

            if (track.Type == "background" &&
                TryLiveStage(performance.SourceAssetId, performance.RuntimeAssetId, out _))
                return Done();

            if (!registry.TryResolve(track.Type, performance.SourceAssetId, performance.RuntimeAssetId,
                    actor?.CharacterId, actor?.OutfitId, editorVerification, out var asset, out string reason))
                return new(StoryDispatchStatus.Skipped, reason);

            switch (track.Type)
            {
                case "background":
                    if (camera == null) return new(StoryDispatchStatus.Skipped, "剧情相机已销毁。");
                    if (sceneStage != null)
                    {
                        var current = ReadCameraPose();
                        ClearLiveStage();
                        PlaceGeneratedCast();
                        ApplyCameraPose(current);
                    }
                    SetBackground((Texture2D)asset.Asset);
                    break;
                case "body_motion":
                case "face_motion":
                    var clip = (AnimationClip)asset.Asset;
                    bool loop = performance.Loop ?? asset.Loop;
                    var length = performance.DurationSeconds.GetValueOrDefault();
                    bool facial = track.Type == "face_motion";
                    if (facial && restoring && length > 0 && elapsed >= length) return Done();
                    double speed = (double?)performance.Data?["clip"]?["_timeScale"] ?? 1;
                    if (speed <= 0 || double.IsInfinity(speed) || double.IsNaN(speed)) speed = 1;
                    var offset = performance.ClipInSeconds ?? 0;
                    bool returnToIdle = (bool?)performance.Data?["returnToIdle"] == true;
                    if (encounter && !facial &&
                        actor.Reactions.IsCurrentStoryBodyClip(clip, asset.SourceId, offset, loop, speed, returnToIdle))
                        return new(StoryDispatchStatus.Skipped, "角色正在保持同一个动作。");
                    if (generatedPerformance && !facial && !loop)
                        length = Math.Max(length, (clip.length - offset) / speed);
                    double transition = performance.TransitionSeconds ?? (generatedPerformance ? .25 : .15);
                    if (!facial && restoring && elapsed >= (length > 0 ? length : clip.length / speed))
                        transition = 0;
                    actor.Reactions.SampleStoryPerformance(time);
                    actor.SampleStageMove(time);
                    double clipStart = !facial && generatedPerformance && !encounter
                        ? PrepareMotionCamera(actor, performance, clip, start, offset, length, speed)
                        : start;
                    if (!actor.Reactions.PlayStoryClip(clip, asset.SourceId, facial,
                            clipStart, offset, length, transition, loop, speed, returnToIdle))
                        return new(StoryDispatchStatus.Failed, "角色无法播放已登记动画 " + asset.SourceId);
                    break;
                case "expression":
                    actor.Reactions.SampleStoryPerformance(time);
                    var emotion = encounter ? performance.Data?["emotionPresentation"] : null;
                    if (actor.Reactions.Emotions?.TryPlayStory(asset.RuntimeKey, start,
                            performance.DurationSeconds.GetValueOrDefault(),
                            strength: (float?)emotion?["targetIntensity"],
                            fadeInSeconds: (float?)emotion?["transitionMs"] / 1000f,
                            fadeOutSeconds: (float?)emotion?["decayMs"] / 1000f) != true)
                        return new(StoryDispatchStatus.Failed, "角色缺少已登记表情绑定 " + asset.RuntimeKey);
                    actor.ExpressionEventId = performance.EventId;
                    break;
                case "voice":
                case "bgm":
                case "sfx":
                    return audio.Play(track, performance, (AudioClip)asset.Asset,
                        track.Type != "voice" && (performance.Loop ?? asset.Loop), elapsed, actor, completed);
            }
            Debug.Log($"STORY_EVENT type={track.Type} id={asset.SourceId} time={performance.StartSeconds:F3} " +
                      $"slot={actor?.ActorSlotId} event={performance.EventId}");
            return Done();
        }

        StoryDispatchResult PracticeMotionEvent(StoryActorRuntime actor, StoryEvent performance,
            double start, double time)
        {
            if (actor == null) return MissingActor();
            string sourceId = performance.SourceAssetId;
            var clip = string.IsNullOrEmpty(sourceId)
                ? null : Resources.Load<AnimationClip>("StorySystem/EncounterPractice/" + sourceId);
            if (clip == null)
                return new(StoryDispatchStatus.Skipped, "练习动作资源不可用 " + sourceId);

            bool loop = performance.Loop ?? clip.isLooping;
            double duration = performance.DurationSeconds.GetValueOrDefault();
            if (duration <= 0) duration = clip.length;
            actor.Reactions.SampleStoryPerformance(time);
            if (actor.Reactions.IsCurrentStoryBodyClip(clip, sourceId, performance.ClipInSeconds ?? 0,
                    loop, 1, (bool?)performance.Data?["returnToIdle"] == true))
                return new(StoryDispatchStatus.Skipped, "角色正在保持训练动作。");
            if (!actor.Reactions.PlayStoryClip(clip, sourceId, false, start,
                    performance.ClipInSeconds ?? 0, duration, performance.TransitionSeconds ?? .28,
                    loop, 1, (bool?)performance.Data?["returnToIdle"] == true))
                return new(StoryDispatchStatus.Failed, "角色无法播放练习动作 " + sourceId);
            Debug.Log($"STORY_EVENT type=practice_motion id={sourceId} slot={actor.ActorSlotId} event={performance.EventId}");
            return Done();
        }

        public void Tick(double time)
        {
            if (!prepared) return;
            SampleStage(encounterTime + time);
            foreach (var key in storyEffects.Where(entry => entry.Value.end <= encounterTime + time)
                         .Select(entry => entry.Key).ToArray())
                ClearStoryEffect(key);
            audio.Update();
        }

        StoryDispatchResult PlayStoryEffect(StoryTrack track, StoryEvent performance, StoryActorRuntime actor,
            double start, double elapsed)
        {
            string source = performance.SourceAssetId;
            var setting = performance.Data?["setting"] as JObject;
            string id = performance.Operation == "story_effect" ? (string)performance.Data?["effectId"] : source switch
            {
                "eff_ps_adv_flower-001_in" => ShowcaseCallEffects.Flowers,
                "eff_ps_adv_tears-filled-005-l_lp" => "watery_eyes_held_left",
                "eff_ps_adv_tears-filled-005-r_lp" => "watery_eyes_held_right",
                _ => null
            };
            if (string.IsNullOrEmpty(id))
                return new(StoryDispatchStatus.Skipped, "剧情特效尚未绑定 " + source);
            double duration = performance.DurationSeconds ?? 1.5;
            if (duration <= elapsed) return Done();

            string key = performance.Operation == "story_effect" ? track.ActorSlotId : performance.EventId;
            ClearStoryEffect(key);
            Transform temporary = null;
            var anchor = actor == null ? null : ShowcaseCallEffects.FindFaceAnchor(actor.Model, actor.OutfitId);
            if (anchor == null && id == ShowcaseCallEffects.Flowers && (int?)setting?["targetType"] == 0)
            {
                temporary = new GameObject("Story Effect " + id).transform;
                temporary.SetParent(app.transform, false);
                var pose = StoryActorPose.Read(setting["transform"] as JObject);
                temporary.localPosition = pose.Position;
                temporary.localRotation = pose.Rotation;
                temporary.localScale = pose.Scale;
                anchor = temporary;
            }
            if (anchor == null) return MissingActor();
            actor?.Reactions?.SampleStoryPerformance(start + elapsed);
            var player = new ShowcaseCallEffects(anchor, actor?.Reactions?.FaceDecals, actor?.OutfitId);
            if (!player.TryPlay(id, (float)elapsed))
            {
                if (temporary != null) UnityEngine.Object.Destroy(temporary.gameObject);
                return new(StoryDispatchStatus.Skipped, "角色缺少剧情特效绑定 " + id);
            }
            player.SetPaused(effectsPaused);
            storyEffects.Add(key, (player, temporary, start + duration));
            Debug.Log($"STORY_EVENT type=effect id={id} slot={track.ActorSlotId} event={performance.EventId}");
            return Done();
        }

        void ClearStoryEffect(string key)
        {
            if (!storyEffects.Remove(key, out var effect)) return;
            effect.player.Clear();
            if (effect.temporaryAnchor != null) UnityEngine.Object.Destroy(effect.temporaryAnchor.gameObject);
        }

        void ClearStoryEffects()
        {
            foreach (var key in storyEffects.Keys.ToArray()) ClearStoryEffect(key);
        }

        StoryDispatchResult FailedGeneratedVoice(string reason)
        {
            generatedAudio.ReportPlayback?.Invoke("speechWavFailed", "wav_decode", 0, 0, 0);
            return new(StoryDispatchStatus.Skipped, reason);
        }

        void SampleStage(double time, bool restore = false)
        {
            SampleCamera(time);
            bool lightingChanged = encounter ? app.RefreshExplorationActorLighting() : sceneStage?.RefreshActorLighting() == true;
            foreach (var actor in actors.Actors)
            {
                actor.SampleStageMove(time);
                actor.SampleHandheld(time);
                if (!actor.IsPresent) continue;
                if (lightingChanged) actor.RefreshSceneLighting(app);
                actor.SampleLayout(time);
                if (actor.Reactions != null && (restore || !actor.Reactions.IsStoryPaused ||
                    actor.Reactions.StoryTime != time))
                    actor.Reactions.SampleStoryPerformance(time, smoothTracking: !restore);
            }
            CutToSpeaker(time);
            SampleMotionCamera(time);
            PositionBackdrop();
        }

        StoryDispatchResult HandheldEvent(StoryActorRuntime actor, StoryEvent cue, double start, double time)
        {
            if (handheldCatalog == null)
            {
                var asset = Resources.Load<TextAsset>(HandheldResources + "catalog");
                if (asset != null) handheldCatalog = JObject.Parse(asset.text);
            }
            string actionId = (string)cue.Data?["propAction"] ?? "";
            var action = handheldCatalog?["actions"]?[actionId];
            if (action == null || !action["outfits"].Values<string>().Contains(actor.OutfitId))
                return new(StoryDispatchStatus.Skipped, "当前角色没有对应的手持道具动作。");

            string kind = (string)action["kind"];
            var models = handheldCatalog["models"];
            string variant = kind;
            if (kind == "phone")
                variant = models[actor.CharacterId] != null ? actor.CharacterId : "cmmn";
            var prefab = Resources.Load<GameObject>(HandheldResources + variant + "/model");
            var clip = Resources.Load<AnimationClip>(HandheldResources + (string)action["clip"]);
            var grip = handheldCatalog["anchors"][actor.OutfitId]?[(string)action["grip"]];
            if (prefab == null || clip == null || grip == null)
                return new(StoryDispatchStatus.Skipped, "手持道具缺少模型、动作或手部绑定。");
            actor.SampleStageMove(time);
            if (!actor.IsPresent)
                return new(StoryDispatchStatus.Skipped, "角色还未入场。");

            double duration = (double)action["duration"];
            double offset = (double)action["offset"];
            double speed = (double)action["sampleSeconds"] / duration;
            bool release = (bool?)action["release"] == true;
            bool loop = (bool?)action["loop"] == true;
            actor.Reactions.SampleStoryPerformance(time);
            Vector3? phoneOffset = kind == "phone" ? StoryActorPose.Vector(action["gripOffset"], Vector3.zero) : null;
            if (!actor.SetHandheld(prefab, grip, phoneOffset, start + ((double?)action["showAt"] ?? 0),
                    release ? start + (double)action["hideAt"] : double.PositiveInfinity,
                    release ? start + duration : double.PositiveInfinity, app))
                return new(StoryDispatchStatus.Skipped, "角色的手部骨骼未就绪。");

            if (!actor.Reactions.PlayStoryClip(clip, actionId, false, start, offset,
                    loop ? double.PositiveInfinity : duration, .20, loop, speed, returnToIdle: release))
            {
                actor.ClearHandheld();
                return new(StoryDispatchStatus.Failed, "手持道具动作无法播放。");
            }
            actor.SampleHandheld(time);
            Debug.Log($"STORY_HANDHELD slot={actor.ActorSlotId} action={actionId} variant={variant} grip={action["grip"]} time={start:F3}");
            return Done();
        }

        void StageMove(StoryActorRuntime actor, bool entering, double start, double time, double duration)
        {
            duration = Math.Max(.1, duration);
            actor.SampleStageMove(time);
            if (!entering) actor.ClearHandheld();
            var mark = actor.StagePosition;
            var motion = entering ? entranceMotion : exitMotion;
            float travel = motion?.Distance ?? 1f;
            var side = actor.ActorRoot.transform.right * (actor.ReadLayout().Position.x > 0 ? 1 : -1);
            var passage = sceneStage?.StagePassage(mark, travel, actors.Actors) ?? mark + side * travel;
            actor.BeginStageMove(entering, passage, motion?.Direction ?? Vector3.forward,
                motion?.Progress, start, duration, time);
            var clip = motion?.Clip;
            if (clip != null && (passage - mark).sqrMagnitude >= .09f)
                actor.Reactions.PlayStoryClip(clip, clip.name, false, start, motion.Start, duration, .12, false,
                    motion.Length / duration, returnToIdle: true);
            if (entering && activeDirectorShot == null && (cameraSpeaker == null || !cameraSpeaker.IsPresent) &&
                FrameSpeaker(actor, time, "knee_up", null, null))
                entranceCameraActor = actor;
            if (!entering && cameraSpeaker == actor) FrameSpeaker(actor, time, "knee_up", null, null);
            Debug.Log($"STORY_STAGE_TRANSITION slot={actor.ActorSlotId} entering={entering} time={start:F3} " +
                $"duration={duration:F3} travel={Vector3.Distance(mark, passage):F2} clip={clip?.name}");
        }

        double PrepareMotionCamera(StoryActorRuntime actor, StoryEvent cue, AnimationClip clip,
            double start, double offset, double duration, double speed)
        {
            if (actor != cameraSpeaker && cue.Data?["dialogueAnchorNodeId"] == null) return start;
            motionSpeaker = null;
            if (!actor.TryHeadMotion(clip, offset, duration, speed, out var bounds)) return start;
            motionSpeaker = actor;
            motionHeadBounds = bounds;
            motionCameraStart = start;
            motionCameraFramed = false;
            return start + MotionCameraLead;
        }

        void SampleMotionCamera(double time)
        {
            if (activeDirectorShot != null || motionSpeaker == null || cameraSpeaker != motionSpeaker || !motionSpeaker.IsPresent) return;
            var clearance = sceneStage?.CameraClearance;
            if (!motionCameraFramed)
            {
                var shot = activeShot ?? "chest_up";
                if (!StorySceneStage.TrySpeakerCamera(motionSpeaker, actors.Actors, camera.aspect, camera.nearClipPlane,
                        clearance, out var pose, out var fov, shot, activeSide, activePitch, motionHeadBounds) &&
                    !StorySceneStage.TrySpeakerCamera(motionSpeaker, actors.Actors, camera.aspect, camera.nearClipPlane,
                        clearance, out pose, out fov, "waist_up", null, null, motionHeadBounds))
                {
                    motionSpeaker = null;
                    return;
                }
                motionCameraFrom = CameraPose.Read(camera);
                motionCameraTo = motionCameraFrom;
                motionCameraTo.Position = pose.position;
                motionCameraTo.Rotation = pose.rotation;
                motionCameraTo.FieldOfView = fov;
                motionCameraFramed = true;
                Debug.Log($"STORY_MOTION_CAMERA slot={motionSpeaker.ActorSlotId} start={motionCameraStart:F3} " +
                    $"lead={MotionCameraLead:F2} headSpan={motionHeadBounds.size:F2}");
            }
            float amount = Mathf.Clamp01((float)((time - motionCameraStart) / MotionCameraLead));
            var frame = CameraPose.Mix(motionCameraFrom, motionCameraTo, Mathf.SmoothStep(0, 1, amount));
            float radius = SceneCameraClearance.Radius(camera.nearClipPlane, frame.FieldOfView, camera.aspect);
            if (amount >= 1 || clearance == null || clearance.PositionClear(frame.Position, radius) &&
                clearance.CanMove(camera.transform.position, frame.Position, radius))
                frame.Apply(camera);
            if (amount >= 1) motionSpeaker = null;
        }

        bool CutToSpeaker(double time)
        {
            var speaker = pendingCameraSpeaker;
            pendingCameraSpeaker = null;
            if (speaker == null || speaker == cameraSpeaker) return false;
            return FrameSpeaker(speaker, time, "speaker_upper_body", null, null);
        }

        bool FrameSpeaker(StoryActorRuntime speaker, double time, string shot, string side, string pitch)
        {
            if (TryFrameSpeaker(speaker, time, shot, side, pitch)) return true;
            if (side != null && TryFrameSpeaker(speaker, time, shot, null, pitch)) return true;
            if (pitch is "high" or "low" && TryFrameSpeaker(speaker, time, shot, null, null)) return true;
            string fallback = shot != "chest_up" ? "chest_up" : encounter ? "speaker_upper_body" : "face_closeup";
            return TryFrameSpeaker(speaker, time, fallback, null, null);
        }

        bool TryFrameSpeaker(StoryActorRuntime speaker, double time, string shot, string side, string pitch)
        {
            var clearance = sceneStage?.CameraClearance ??
                (encounter && !UsingBackdrop ? app.ExplorationCameraClearance : null);
            if (camera == null || !StorySceneStage.TrySpeakerCamera(speaker, actors.Actors, camera.aspect,
                    camera.nearClipPlane, clearance, out var framing, out float fieldOfView, shot, side, pitch))
                return false;
            hasTween = false;
            cameraSpeaker = speaker;
            activeShot = shot;
            activeSide = side;
            activePitch = pitch;
            var pose = CameraPose.Read(camera);
            pose.Position = framing.position;
            pose.Rotation = framing.rotation;
            pose.FieldOfView = fieldOfView;
            pose.Far = Mathf.Max(pose.Far, sceneStage?.FarClip ?? pose.Far);
            pose.Apply(camera);
            Debug.Log($"STORY_SPEAKER_CAMERA slot={speaker.ActorSlotId} time={time:F3} fov={fieldOfView:F1} " +
                $"shot={shot} side={side ?? "natural"} pitch={pitch ?? "natural"} mode={(encounter ? "encounter" : "story")}");
            return true;
        }

        StoryDispatchResult DispatchDialogueCamera(StoryEvent performance, double time)
        {
            var data = performance.Data;
            string shot = (string)data?["cameraIntent"] ?? (string)data?["encounterFraming"];
            if (!encounter && (string)data?["directorShotId"] is { Length: > 0 } directorShot)
                return DispatchDirectorCamera(data, directorShot, shot, time);
            activeDirectorShot = null;
            if (shot == "stage_wide") shot = "speaker_upper_body";
            if (!DialogueCameraFraming.SpeakerShot(shot) || encounter && shot == "face_closeup")
                return new(StoryDispatchStatus.Skipped, "此景别不适用于当前对话。");
            if (!registry.TryResolve("camera", "inline", "camera.inline", null, null, out _, out var reason))
                return new(StoryDispatchStatus.Skipped, reason);
            var subject = encounterBeatSpeaker;
            if (!encounter && !actors.TryGet((string)data["targetActorSlotId"] ?? "", out subject)) return MissingActor();
            if (subject == null) return MissingActor();
            if (!encounter && generatedPerformance && !hasStageCues) subject.SetPresence(true);
            entranceCameraActor = null;
            string side = encounter ? null : (string)data["cameraSide"];
            string pitch = encounter ? null : (string)data["cameraPitch"];
            pendingCameraSpeaker = null;
            if (subject == cameraSpeaker && activeShot == shot && activeSide == side && activePitch == pitch)
                return Done();
            if (FrameSpeaker(subject, time, shot, side, pitch)) return Done();
            return new(StoryDispatchStatus.Skipped, "当前位置没有通畅的说话人镜头。");
        }

        StoryDispatchResult DispatchDirectorCamera(JObject data, string shotId, string framing, double time)
        {
            pendingCameraSpeaker = null;
            entranceCameraActor = null;
            var pattern = (string)data["directorPatternId"];
            if (activeDirectorShot == shotId)
            {
                Debug.Log($"CANON_SHOT id={shotId} mode=hold pattern={pattern} time={time:F3}");
                return Done();
            }

            actors.TryGet((string)data["targetActorSlotId"] ?? "", out var focus);
            bool framed = false;
            string actual = framing;
            if (sceneStage != null && framing == "environment" &&
                sceneStage.TryEnvironmentCamera(camera, actors.Actors, out var environment))
            {
                ApplyDirectorPose(environment, 34f);
                framed = true;
            }
            else if (sceneStage != null && framing == "two_shot" &&
                actors.TryGet((string)data["secondaryActorSlotId"] ?? "", out var partner) &&
                sceneStage.TryTwoActorCamera(camera, focus, partner, out var pair, out float fieldOfView))
            {
                ApplyDirectorPose(pair, fieldOfView);
                framed = true;
            }
            if (!framed)
            {
                actual = DialogueCameraFraming.SpeakerShot(framing) ? framing : "waist_up";
                if (focus?.IsPresent != true)
                    actors.TryGet((string)data["speakerSlotId"] ?? "", out focus);
                framed = FrameSpeaker(focus, time, actual, null, null);
                if (framed) actual = activeShot;
            }
            if (!framed) return new(StoryDispatchStatus.Skipped, "当前站位缺少可用的导演机位。");
            activeDirectorShot = shotId;
            Debug.Log($"CANON_SHOT id={shotId} mode=cut pattern={pattern} requested={framing} framing={actual} " +
                      $"focus={focus?.ActorSlotId} speaker={(string)data["speakerSlotId"]} time={time:F3}");
            return Done();
        }

        void ApplyDirectorPose(Pose pose, float fieldOfView)
        {
            cameraSpeaker = null;
            hasTween = false;
            camera.transform.SetPositionAndRotation(pose.position, pose.rotation);
            camera.fieldOfView = fieldOfView;
        }

        void SampleCamera(double time)
        {
            if (hasTween && camera != null)
            {
                float amount = Mathf.Clamp01((float)((time - tweenStart) / tweenDuration));
                ApplyCameraPose(CameraPose.Mix(tweenFrom, tweenTo, cameraEase.Evaluate(amount)), moving: amount < 1);
                hasTween = amount < 1;
            }
        }

        StoryDispatchResult CameraEvent(StoryEvent performance, double elapsed)
        {
            if (camera == null) return new(StoryDispatchStatus.Skipped, "剧情相机已销毁。");
            var data = performance.Data;
            var current = ReadCameraPose();
            if (data?["setting"] is JObject setting)
            {
                hasTween = false;
                pendingCameraSpeaker = null;
                if (generatedPerformance && performance.EventId == "stage:camera")
                {
                    if (openingSpeaker?.IsPresent != true) return Done();
                    if (openingSpeaker != cameraSpeaker &&
                        !FrameSpeaker(openingSpeaker, performance.StartSeconds, "speaker_upper_body", null, null))
                        return new(StoryDispatchStatus.Skipped, "当前位置没有通畅的开场镜头。");
                }
                else
                {
                    cameraSpeaker = null;
                    ApplyCameraPose(ReadCamera(setting, current));
                }
            }
            else if (data?["to"] is JObject end)
            {
                if (!StoryEase.TryRead(data["ease"], out var ease, out string failure))
                    return InvalidEase(performance, failure);
                tweenFrom = ReadCamera(data["from"] as JObject, current);
                tweenTo = ReadCamera(end, tweenFrom);
                tweenStart = performance.StartSeconds;
                tweenDuration = performance.DurationSeconds ?? 0;
                cameraEase = ease;
                hasTween = tweenDuration > elapsed;
                float amount = hasTween ? Mathf.Clamp01((float)(elapsed / tweenDuration)) : 1;
                ApplyCameraPose(CameraPose.Mix(tweenFrom, tweenTo, cameraEase.Evaluate(amount)));
                cameraSpeaker = pendingCameraSpeaker = null;
            }
            else return new(StoryDispatchStatus.Skipped, "镜头指令缺少参数。");
            Debug.Log($"STORY_EVENT type=camera id={performance.EventId} time={performance.StartSeconds:F3}");
            return Done();
        }

        CameraPose ReadCameraPose()
        {
            var pose = CameraPose.Read(camera);
            if (sceneStage != null)
            {
                pose.Position = sceneStage.StoryPoint(pose.Position);
                pose.Rotation = sceneStage.StoryRotation(pose.Rotation);
            }
            return pose;
        }

        void ApplyCameraPose(CameraPose pose, bool moving = false)
        {
            if (sceneStage != null)
            {
                var original = pose.Position;
                var clearance = sceneStage.CameraClearance;
                float radius = SceneCameraClearance.Radius(pose.Near, Mathf.Max(80f, pose.FieldOfView), camera.aspect);
                if (!sceneStage.TryCameraPoint(original, radius, out pose.Position)) return;
                var previous = camera.transform.position;
                if (moving && clearance.PositionClear(previous, radius) &&
                    !clearance.CanMove(previous, pose.Position, radius)) return;
                pose.Rotation = sceneStage.WorldRotation(pose.Rotation);
                pose.Far = Mathf.Max(pose.Far, sceneStage.FarClip);
                var placed = sceneStage.StoryPoint(pose.Position);
                float before = new Vector2(original.x, original.z).magnitude;
                float after = new Vector2(placed.x, placed.z).magnitude;
                if (before > after && after > .1f)
                {
                    float halfAngle = Mathf.Atan(Mathf.Tan(pose.FieldOfView * .5f * Mathf.Deg2Rad) * before / after);
                    pose.FieldOfView = Mathf.Min(80f, halfAngle * 2f * Mathf.Rad2Deg);
                }
            }
            pose.Apply(camera);
        }

        bool TryLiveStage(string sourceId, string runtimeId, out string reason)
        {
            string sceneId = runtimeId?.StartsWith("scene.", StringComparison.Ordinal) == true ? runtimeId : null;
            // Older scripts can label an exact 3D source as a background track.
            if (sceneId != null)
                sourceId = null;
            if (!registry.TryResolve("scene", sourceId, sceneId, null, null, editorVerification, out var asset, out reason))
                return false;
            if (sceneStage?.Id == asset.AssetId) return true;

            var current = sceneStage == null ? new CameraPose
            {
                Position = new Vector3(0, 1.34f, 3.2f),
                Rotation = Quaternion.Euler(5, 180, 0),
                FieldOfView = 41f,
                Near = .02f,
                Far = initialCamera.Far
            } : ReadCameraPose();
            ClearLiveStage();
            sceneStage = new StorySceneStage(app, camera, asset);
            cameraSpeaker = null;
            activeDirectorShot = null;
            pendingCameraSpeaker = generatedPerformance ? dialogueSpeaker : null;
            foreach (var actor in actors.Actors)
                actor.SetSceneStage(sceneStage, app);
            PlaceGeneratedCast();
            backdrop?.Hide();
            if (!generatedPerformance ||
                !FrameSpeaker(dialogueSpeaker ?? openingSpeaker, 0, "speaker_upper_body", null, null))
                ApplyCameraPose(current);
            return true;
        }

        void ClearLiveStage()
        {
            if (sceneStage == null) return;
            sceneStage.Dispose();
            sceneStage = null;
            foreach (var actor in actors.Actors)
                actor.SetSceneStage(null, app);
        }

        CameraPose ReadCamera(JObject data, CameraPose initial)
        {
            var transform = data?["transform"] as JObject;
            initial.Position = StoryActorPose.Vector(transform?["position"], initial.Position);
            if (transform?["rotation"] != null)
                initial.Rotation = Quaternion.Euler(StoryActorPose.Vector(transform["rotation"], initial.Rotation.eulerAngles));
            if ((float?)data?["focalLength"] is float focal && focal > 0)
                initial.FieldOfView = Camera.FocalLengthToFieldOfView(focal, 24f);
            if ((float?)data?["minHorizontalFieldOfView"] is float minimum && minimum > 0)
                initial.FieldOfView = Mathf.Max(initial.FieldOfView,
                    Camera.HorizontalToVerticalFieldOfView(minimum, camera.aspect));
            initial.Near = Mathf.Clamp((float?)data?["nearClipPlane"] ?? initial.Near, .01f, 1f);
            initial.Far = Mathf.Max((float?)data?["farClipPlane"] ?? initial.Far, initial.Near + 1);
            return initial;
        }

        static StoryDispatchResult ActorLayoutEvent(StoryActorRuntime actor, StoryEvent performance, double time)
        {
            var data = performance.Data;
            if (data?["transform"] is JObject transform)
                actor.SetLayout(StoryActorPose.Read(transform));
            else if (data?["from"] is JObject start && data["to"] is JObject end)
            {
                if (!StoryEase.TryRead(data["ease"], out var ease, out string failure))
                    return InvalidEase(performance, failure);
                actor.StartLayout(StoryActorPose.Read(start), StoryActorPose.Read(end), performance.StartSeconds,
                    performance.DurationSeconds.GetValueOrDefault(), ease.Evaluate, time);
            }
            else return new(StoryDispatchStatus.Skipped, "角色布局指令缺少位置参数。");
            Debug.Log($"STORY_EVENT type=actor_layout id={performance.EventId} time={performance.StartSeconds:F3} slot={actor.ActorSlotId}");
            return Done();
        }

        static StoryDispatchResult InvalidEase(StoryEvent performance, string message) =>
            new(StoryDispatchStatus.Skipped, $"{performance.EventId} {message}");

        void SetBackground(Texture2D image)
        {
            backdrop ??= StoryCameraBackdrop.Create(camera) ?? throw new InvalidOperationException("找不到剧情背景着色器。");
            backdrop.Show(image);
        }

        void PositionBackdrop() => backdrop?.FitCamera();

        public List<StoryActorProgressSnapshot> CaptureActorProgress()
        {
            var snapshots = new List<StoryActorProgressSnapshot>(actors.Actors.Count);
            foreach (var actor in actors.Actors)
            {
                if (actor.ActorRoot == null || actor.Reactions == null) continue;
                var pose = actor.ReadLayout();
                snapshots.Add(new StoryActorProgressSnapshot
                {
                    ActorSlotId = actor.ActorSlotId,
                    CharacterId = actor.CharacterId,
                    OutfitId = actor.OutfitId,
                    LocalPosition = new[] { pose.Position.x, pose.Position.y, pose.Position.z },
                    LocalRotation = new[] { pose.Rotation.x, pose.Rotation.y, pose.Rotation.z, pose.Rotation.w },
                    LocalScale = new[] { pose.Scale.x, pose.Scale.y, pose.Scale.z },
                    BodySourceId = actor.Reactions.ActiveMotionId,
                    FaceSourceId = actor.Reactions.StoryFaceId,
                    ExpressionEventId = actor.Reactions.Emotions?.Expression == "neutral" ? null : actor.ExpressionEventId,
                    Voices = audio.CaptureVoice(actor.ActorSlotId)
                });
            }
            return snapshots;
        }

        public List<StoryVoiceProgressSnapshot> CaptureOffstageVoices() => audio.CaptureVoice("");

        public void ApplyActorProgress(double time, IReadOnlyList<StoryActorProgressSnapshot> snapshots,
            List<StoryVoiceProgressSnapshot> offstageVoices)
        {
            SampleStage(encounterTime + time, restore: true);
            if (encounter) return;
            if (snapshots != null)
                foreach (var state in snapshots)
                {
                    if (!actors.TryGet(state.ActorSlotId, out var actor) ||
                        actor.CharacterId != state.CharacterId || actor.OutfitId != state.OutfitId) continue;
                    if (!useGeneratedCast && state.LocalPosition is { Length: 3 } p && state.LocalRotation is { Length: 4 } r &&
                        state.LocalScale is { Length: 3 } s)
                        actor.ApplyLayout(new StoryActorPose(new Vector3(p[0], p[1], p[2]),
                            new Quaternion(r[0], r[1], r[2], r[3]), new Vector3(s[0], s[1], s[2])));
                    audio.ApplyVoicePositions(actor.ActorSlotId, state.Voices);
                }
            audio.ApplyVoicePositions("", offstageVoices);
        }

        public void SetPaused(bool paused)
        {
            effectsPaused = paused;
            foreach (var effect in storyEffects.Values) effect.player.SetPaused(paused);
            audio.SetPaused(paused);
            foreach (var actor in actors.Actors)
                if (actor.Reactions != null) actor.Reactions.IsStoryPaused = paused;
        }

        public void SetPlaybackSpeed(float speed) => audio.SetPlaybackSpeed(speed);

        public void StopVoice() => audio.StopTrack("voice");

        public void Complete(double time)
        {
            if (!prepared) return;
            ClearStoryEffects();
            if (encounterSpeech == null) audio.Reset();
            SampleStage(encounterTime + time, restore: !encounter);
            if (encounter) return;
            foreach (var actor in actors.Actors)
            {
                actor.ClearHandheld();
                actor.ResetGaze();
                actor.Reactions?.CompleteStoryPerformance();
                actor.ExpressionEventId = null;
            }
        }

        public void Reset()
        {
            ClearStoryEffects();
            effectsPaused = false;
            if (!prepared) return;
            prepared = hasTween = false;
            if (encounter)
            {
                audio.Reset();
                return;
            }
            cameraSpeaker = pendingCameraSpeaker = null;
            activeDirectorShot = null;
            motionSpeaker = null;
            audio.Reset();
            ClearLiveStage();
            foreach (var actor in actors.Actors)
            {
                actor.ClearHandheld();
                if (actor.Reactions != null) actor.Reactions.EndStoryPerformance();
                actor.ResetGaze();
                actor.ExpressionEventId = null;
                actor.SetLayout(actor.InitialLayout);
            }
            backdrop?.Hide();
            initialCamera.Apply(camera);
        }

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            Reset();
            audio.Dispose();
            show = null;
            backdrop?.Dispose();
            if (app != null)
            {
                if (encounter) FinishEncounter();
                else
                {
                    app.SetSunset(initialSunset);
                    app.SetStoryStage(false);
                }
            }
        }

        static StoryDispatchResult Done() => new(StoryDispatchStatus.Completed);

        static StoryDispatchResult MissingActor() => new(StoryDispatchStatus.Skipped, "剧情事件缺少角色槽。");
    }
}
