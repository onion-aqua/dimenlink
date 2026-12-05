using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Campus.Story;
using UnityEngine;
using UnityEngine.Networking;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.Scripting;

namespace Campus.Showcase
{
    [DefaultExecutionOrder(250)]
    public sealed class B7Presentation : MonoBehaviour
    {
        [Serializable]
        sealed class Packet
        {
            public int version = 1;
            public string type, requestId, characterId, action, expression, effect, gaze, scene, path, error, turnId, phase;
            public string faceAnimationId, cameraIntent;
            public bool sampleCallBody;
            public bool call, wardrobe, browsing, headFocus, exploration, near, stickActive;
            public bool landscape;
            public bool waitingForInput, rosterChanging;
            public string state;
            public string callPlace, callTime, callBackgroundId;
            public string direction, explorationPlace, explorationScene, explorationTime;
            public string remoteStageRelease, packagedStageDirectory;
            public string outfitId, previewId, headId;
            public SavedWardrobeLook[] savedWardrobeLooks;
            public string scriptId, storyInstanceId, storyRevisionId, scriptRevisionId, choiceId, playbackState;
            public bool rollingStory;
            public string worldId;
            public long worldRuntimeEpoch;
            public bool livingWorld;
            public string encounterBackgroundId, encounterActorId, encounterOutfitId, encounterId, beatId;
            public string nodeId, eventId, eventType, text;
            public string speechStreamId, speechNodeId, speechEpoch;
            public int speechSampleRate, speechChannels, speechReadyFrames, speechConsumedFrames, speechUnderrunFrames;
            public int speechInitialBufferMs;
            public string actorSlotId;
            public EncounterParticipant[] participants;
            public string[] audienceCharacterIds;
            public bool liquidCaptions, darkCaptions, liquidControls;
            public StoryGlassSettings glassMaterial;
            public RenderQuality renderQuality;
            public double currentSeconds;
            public string[] outfits;
            public WardrobeCharacter[] wardrobeCharacters;
            public float level, viewBottom, viewTop, viewLeft, viewRight, moveX, moveY;
            public Snapshot snapshot;
        }

        [Serializable]
        sealed class RenderQuality
        {
            public int sceneQuality, lightingQuality, characterQuality;
        }

        [Serializable]
        sealed class CallBodySample
        {
            public double time, length, sampledAt;
            public bool loop;
            public int frame, triggers, boneCount;
            public string turn;
        }

        [Serializable]
        sealed class CallBoneSample
        {
            public string name;
            public Vector3 position;
            public Quaternion rotation, localRotation;
        }

        static readonly string[] CallSampleBones =
        {
            "Hips", "Spine2", "LeftForeArm", "RightForeArm", "LeftHand", "RightHand", "LeftFoot", "RightFoot"
        };

        [Serializable]
        sealed class EncounterParticipant
        {
            public string characterId, outfitId, actorSlotId;
        }

        [Serializable]
        sealed class WardrobeCharacter
        {
            public string id, name;
        }

        [Serializable]
        sealed class Snapshot
        {
            public string outfitId, headId, scene, expression, gaze;
            public bool close;
            public float yaw, pitch, distance;
        }

        ShowcaseApp app;
        AudioSource audioSource;
        AudioClip clip;
        Coroutine playback;
        Transform head;
        Transform callFaceAnchor;
        ShowcaseCallEyeEffects callEyes;
        ShowcaseFaceDecals callDecals;
        ExternalAvatarFacePlayer callExternalFace;
        ShowcaseCallEffects callEffects;
        Dictionary<string, StoryAsset> callClips;
        StoryAssetRegistry callAssets;
        bool callInputWaiting, callTapEnabled;
        StoryCameraBackdrop callBackdrop;
        string activeCallBackgroundId;
        Quaternion headBeforeCallGaze;
        bool callGazeApplied;
        string gaze = "none";
        float nextSnapshot;
        bool restored, closing, call, wardrobe;
        bool exploration, visitorNear;
        Coroutine outfitChange;
        Packet pendingBehavior;
        readonly HashSet<string> callTurns = new HashSet<string>(StringComparer.Ordinal);
        string activeCallTurn;
        int activeCallPhase;
        bool callTurnFinished;
        ShowcaseStorySession story;
        ShowcaseEncounterPresentation encounter;
        AssetBundle sharedStageAssets;
        string activeEncounter;
        string worldId;
        long worldRuntimeEpoch;
        bool changingEncounterActor;
        readonly HashSet<string> acceptedEncounterBeats = new(StringComparer.Ordinal);
        UniversalRenderPipelineAsset renderPipeline;
        (float Scale, int Msaa, int MainShadows, int AdditionalShadows, float ShadowDistance) originalRenderQuality;

        void Awake()
        {
            gameObject.name = "B7Presentation";
            app = GetComponent<ShowcaseApp>();
            audioSource = GetComponent<AudioSource>() ?? gameObject.AddComponent<AudioSource>();
            audioSource.playOnAwake = false;
        }

        void Start()
        {
            app.SetReactionVoice(false);
            Emit(new Packet { type = "hello" });
        }

        [Preserve]
        public void Receive(string json)
        {
            var packet = JsonUtility.FromJson<Packet>(json);
            if (packet == null || packet.version != 1 || closing) return;
            if (packet.type == "restore" && !restored && story == null)
            {
                ApplyRenderQuality(packet.renderQuality);
                app.RemoteStageRelease = packet.remoteStageRelease;
                app.PackagedStageDirectory = packet.packagedStageDirectory;
                StartCoroutine(string.IsNullOrEmpty(packet.scriptId) ? Restore(packet) : RestoreStory(packet));
                return;
            }
            if (story != null)
            {
                if (restored) ReceiveStory(packet);
                return;
            }
            if (!restored || (!app.IsReady && encounter == null)) return;
            if (packet.type != null && packet.type.StartsWith("encounter", StringComparison.Ordinal) &&
                !string.IsNullOrEmpty(worldId) &&
                (packet.worldId != worldId || packet.worldRuntimeEpoch != worldRuntimeEpoch)) return;
            switch (packet.type)
            {
                case "presentationLayout":
                    app.SetPresentationLayout(packet.landscape);
                    encounter?.RefreshDisplayLayout();
                    break;
                case "wardrobeOutfit":
                    if (wardrobe && !exploration) SelectWardrobeActor(packet);
                    break;
                case "wardrobeEquip":
                    if (wardrobe && !exploration) EquipWardrobeOutfit(packet);
                    break;
                case "wardrobeHead":
                    if (wardrobe && !exploration && outfitChange == null && !app.IsLoading)
                        outfitChange = StartCoroutine(EquipWardrobeHead(packet));
                    else Reply(packet, "wardrobeError", "outfit_unavailable");
                    break;
                case "wardrobeFrame":
                    if (wardrobe && !exploration) app.SetWardrobeViewingRegion(packet.viewBottom, packet.viewTop,
                        packet.viewLeft, packet.viewRight, packet.browsing, packet.headFocus);
                    break;
                case "wardrobeReset":
                    if (wardrobe && !exploration) app.ResetView();
                    break;
                case "wardrobeRefresh":
                    if (wardrobe && outfitChange == null)
                    {
                        app.RefreshWardrobeCatalog();
                        Reply(packet, "wardrobeCatalog");
                    }
                    break;
                case "wardrobeThumbnail":
                    if (wardrobe) StartCoroutine(RenderWardrobeThumbnail(packet));
                    break;
                case "exploreMove":
                    if (exploration && encounter?.IsTalking != true) app.MoveInExploration(packet.direction);
                    break;
                case "exploreStick":
                    if (exploration && encounter?.IsTalking != true)
                        app.SetExplorationStick(packet.stickActive, new Vector2(packet.moveX, packet.moveY));
                    break;
                case "exploreGreet":
                    if (encounter?.IsNear == true) Emit(new Packet
                        { type = "encounterActorTapped", characterId = encounter.CharacterId });
                    else if (exploration && encounter == null && app.GreetExplorationActor()) Reply(packet, "exploreGreeted");
                    break;
                case "encounterBegin":
                case "encounterPlay":
                case "encounterEnd":
                case "encounterRoster":
                case "encounterUi":
                    ReceiveEncounter(packet);
                    break;
                case "exploreWardrobe":
                    if (exploration && app.IsDressingRoom)
                    {
                        exploration = false;
                        app.EndWardrobeExploration();
                        Reply(packet, "wardrobeCatalog");
                    }
                    break;
                case "query":
                    if (call && packet.sampleCallBody) StartCoroutine(ReplyWithCallBody(packet));
                    else Reply(packet, "state");
                    break;
                case "scene":
                    if (packet.scene != "day" && packet.scene != "sunset") { Reply(packet, "error", "unknown_scene"); break; }
                    app.SetSunset(packet.scene == "sunset");
                    Reply(packet, "snapshot");
                    break;
                case "behavior":
                    ApplyBehavior(packet);
                    break;
                case "clearCallBehavior":
                    if (call) ClearCallBehavior(packet.turnId);
                    break;
                case "finishCallBehavior":
                    if (call) FinishCallBehavior(packet.turnId);
                    break;
                case "playAudio":
                    StopAudio();
                    if (!string.IsNullOrEmpty(packet.path)) playback = StartCoroutine(PlayAudio(packet));
                    break;
                case "stopAudio": StopAudio(); break;
                case "callLevel":
                    if (call)
                    {
                        app.Reactions?.FaceDetails?.SetPlaybackLevel(packet.level);
                        callExternalFace?.SetPlaybackLevel(packet.level);
                    }
                    break;
                case "callInputWaiting":
                    if (call)
                    {
                        callInputWaiting = packet.waitingForInput;
                        RefreshCallTap();
                    }
                    break;
                case "close":
                    if (call)
                    {
                        callInputWaiting = false;
                        RefreshCallTap();
                        ClearCallBehavior(immediate: true);
                    }
                    if (activeEncounter != null) FinishEncounter(null, "Interrupted");
                    closing = true;
                    if (outfitChange != null) StopCoroutine(outfitChange);
                    app.DressingRoom?.StopVoice();
                    StopAudio();
                    Reply(packet, "closed");
                    break;
                default: Reply(packet, "error", "unknown_command"); break;
            }
        }

        void ApplyRenderQuality(RenderQuality quality)
        {
            if (quality == null) return;
            app.SetOutline(quality.characterQuality != 0);
            if (GraphicsSettings.currentRenderPipeline is not UniversalRenderPipelineAsset pipeline) return;
            if (renderPipeline == null)
            {
                renderPipeline = pipeline;
                originalRenderQuality = (pipeline.renderScale, pipeline.msaaSampleCount, pipeline.mainLightShadowmapResolution,
                    pipeline.additionalLightsShadowmapResolution, pipeline.shadowDistance);
            }

            var defaults = originalRenderQuality;
            pipeline.renderScale = defaults.Scale * (quality.sceneQuality switch { 0 => .75f, 2 => 1.15f, _ => 1f });
            pipeline.msaaSampleCount = quality.sceneQuality == 0 ? 1 : defaults.Msaa;
            pipeline.mainLightShadowmapResolution = ShadowResolution(defaults.MainShadows, quality.lightingQuality);
            pipeline.additionalLightsShadowmapResolution = ShadowResolution(defaults.AdditionalShadows, quality.lightingQuality);
            pipeline.shadowDistance = defaults.ShadowDistance *
                (quality.lightingQuality switch { 0 => .6f, 2 => 1.5f, _ => 1f });
            Debug.Log($"PRESENTATION_RENDER_QUALITY scale={pipeline.renderScale} msaa={pipeline.msaaSampleCount} " +
                $"shadows={pipeline.mainLightShadowmapResolution}/{pipeline.additionalLightsShadowmapResolution} " +
                $"distance={pipeline.shadowDistance} outline={app.IsOutlineEnabled}");
        }

        static int ShadowResolution(int resolution, int quality) => quality switch
        {
            0 => resolution / 2,
            2 => resolution * 2,
            _ => resolution
        };

        IEnumerator Restore(Packet packet)
        {
            worldId = packet.worldId;
            worldRuntimeEpoch = packet.worldRuntimeEpoch;
            app.SavedWardrobeLooks = packet.savedWardrobeLooks;
            call = packet.call;
            wardrobe = packet.wardrobe;
            exploration = wardrobe && !call && packet.exploration;
            bool livingWorld = exploration && packet.livingWorld;
            bool advEncounter = livingWorld && !string.IsNullOrEmpty(packet.encounterBackgroundId);
            AssetBundle stageBundle = null;
            GameObject stageModel = null;
            if (exploration && !advEncounter && !string.IsNullOrEmpty(packet.explorationPlace) &&
                packet.explorationPlace != "dressing_room")
            {
                yield return LoadSharedStageAssets();
                string key = ShowcaseApp.ExplorationAssetKey(packet.explorationPlace, packet.explorationScene, packet.explorationTime);
                string path = app.RemoteStagePath(key);
                if (path != null && File.Exists(path))
                {
                    var load = AssetBundle.LoadFromFileAsync(path);
                    yield return load;
                    stageBundle = load.assetBundle;
                    if (stageBundle != null)
                    {
                        var read = stageBundle.LoadAssetAsync<GameObject>(key);
                        yield return read;
                        stageModel = read.asset as GameObject;
                    }
                }
                if (stageModel == null)
                {
                    var load = Resources.LoadAsync<GameObject>("Showcase/Exploration/" + key);
                    yield return load;
                    stageModel = load.asset as GameObject;
                }
            }
            bool stageReady;
            try
            {
                stageReady = !wardrobe || advEncounter || (exploration
                    ? app.EnterExplorationPlace(packet.explorationPlace, packet.explorationScene, packet.explorationTime, stageModel)
                    : app.EnterWardrobe());
                if (stageReady && stageModel != null)
                    Debug.Log($"REMOTE_STAGE_LOADED key={stageModel.name} release={app.RemoteStageRelease}");
            }
            finally { stageBundle?.Unload(false); }
            if (!stageReady)
            {
                string error = packet.explorationPlace switch
                {
                    "classroom" => "classroom_unavailable",
                    null or "" or "dressing_room" => "dressing_room_unavailable",
                    _ => "exploration_scene_unavailable"
                };
                Reply(packet, "error", error);
                yield break;
            }
            if (livingWorld)
            {
                yield return RestoreEncounter(packet, advEncounter);
                yield break;
            }
            var state = call || wardrobe ? null : packet.snapshot;
            if (state != null && (string.IsNullOrEmpty(state.outfitId) || state.distance <= 0)) state = null;
            string characterId = packet.characterId;
            if (!app.SelectHostCharacter(call || wardrobe ? packet.outfitId : state?.outfitId, characterId))
            {
                if (!wardrobe)
                {
                    Reply(packet, "error", "character_unavailable");
                    yield break;
                }
                var first = app.WardrobeEntries()[0];
                characterId = first.CharacterId;
                app.SelectWardrobeOutfit(first.id);
            }
            yield return null;
            while (app.IsLoading) yield return null;
            if (!app.IsReady || app.CurrentEntry?.CharacterId != characterId)
            {
                Reply(packet, "error", "character_load_failed");
                yield break;
            }
            var model = app.CurrentCharacter;
            if (wardrobe && !app.HasWardrobeOutfit(packet.outfitId) && app.CanLoadWardrobeOutfit(packet.outfitId, characterId))
                yield return app.WearWardrobeOutfit(packet.outfitId, _ => { });
            if (wardrobe && !string.IsNullOrEmpty(packet.headId))
                yield return app.EquipWardrobeHead(packet.headId, _ => { });
            head = model.GetComponentsInChildren<Transform>().FirstOrDefault(bone => bone.name == "Head" || bone.name == "Bip001 Head");
            if (head != null && app.Reactions != null)
            {
                app.Reactions.AuthoredPoseEvaluating += RestoreCallGaze;
                app.Reactions.AuthoredPoseEvaluated += ApplyCallGaze;
            }
            if (call)
            {
                var nativeFace = app.Reactions?.FaceDetails;
                callExternalFace = model.GetComponent<ExternalAvatarFacePlayer>();
                if (nativeFace?.IsReady != true && callExternalFace?.IsReady != true)
                {
                    Reply(packet, "error", "face_binding_unavailable");
                    yield break;
                }
                var faceAnchor = ShowcaseCallEffects.FindFaceAnchor(model, app.CurrentCharacterId);
                if (app.ApplyCallLighting()) callFaceAnchor = faceAnchor;
                else Debug.LogWarning("Video call could not load the wardrobe lighting preset.");
                if (nativeFace?.IsReady == true)
                {
                    nativeFace.EnableCallLayers();
                    callEyes = model.AddComponent<ShowcaseCallEyeEffects>();
                    callEyes.Initialize(characterId, nativeFace.FaceSurface);
                    app.Reactions.Emotions.BindCallEyes(callEyes);
                }
                else callExternalFace.EnableCallLayers();
                callDecals = app.Reactions.FaceDecals;
                callEffects = new ShowcaseCallEffects(faceAnchor, callDecals, app.CurrentCharacterId);
                app.SetCallShot("chest_up", head);
                var registry = Resources.LoadAsync<StoryAssetRegistry>(StoryAssetRegistry.ResourcePath);
                yield return registry;
                callAssets = registry.asset as StoryAssetRegistry;
                SetCallBackground(packet, callAssets);
                callClips = callAssets?.Entries
                    .Where(asset => (asset.Type is "body_motion" or "face_motion") && asset.IsPlaybackAvailable &&
                        asset.CharacterId == characterId && asset.OutfitIds.Contains(app.CurrentCharacterId) &&
                        asset.Asset is AnimationClip)
                    .ToDictionary(asset => asset.AssetId, StringComparer.Ordinal);
                app.SetInterfaceBlocked(this, true);
            }
            else if (state != null)
            {
                app.SetSunset(state.scene != "day");
                app.SetCloseView(state.close);
                app.RestoreOrbit(state.yaw, state.pitch, state.distance);
                SetExpression(state.expression);
                gaze = state.gaze == "user" && head != null ? "user" : "none";
            }
            if (exploration) app.BeginExploration();
            yield return new WaitForEndOfFrame();
            restored = true;
            Reply(packet, "ready");
            if (exploration)
            {
                Reply(packet, "exploreReady");
                ReportProximity();
            }
        }

        void SetCallBackground(Packet packet, StoryAssetRegistry assets)
        {
            if (string.IsNullOrEmpty(packet.callBackgroundId)) return;
            if (assets == null || !assets.TryResolve("background", null, packet.callBackgroundId, null, null,
                    out var background, out _) || background.LoadAsset<Texture2D>() is not Texture2D image)
            {
                Debug.LogWarning($"Video call background unavailable: {packet.callBackgroundId}");
                return;
            }
            callBackdrop = StoryCameraBackdrop.Create(app.viewerCamera);
            if (callBackdrop == null) return;
            callBackdrop.Show(image);
            app.DisplayPedestal?.SetActive(false);
            activeCallBackgroundId = background.AssetId;
            Debug.Log($"CALL_BACKGROUND_READY character={packet.characterId} place={packet.callPlace} period={packet.callTime} asset={activeCallBackgroundId}");
        }

        IEnumerator RestoreStory(Packet packet)
        {
            StoryScript script;
            StoryPlaybackBuffer buffer = null;
            string revisionDirectory = null;
            string revisionId = packet.scriptRevisionId ?? packet.storyRevisionId;
            try
            {
                if (packet.rollingStory)
                {
                    buffer = new StoryPlaybackBuffer(revisionId);
                    script = buffer.ReadUpdate();
                    revisionDirectory = buffer.Directory;
                    if (script?.ScriptId != packet.scriptId) throw new InvalidOperationException("生成剧情的播放标识不一致。");
                }
                else
                    script = string.IsNullOrEmpty(revisionId) ? UnityStoryRepository.Load(packet.scriptId)
                        : UnityStoryRepository.LoadPrivateGenerated(packet.scriptId, revisionId, out revisionDirectory);
                if (revisionDirectory != null)
                {
                    packet.storyInstanceId ??= $"{packet.scriptId}.{revisionId}";
                    Debug.Log($"STORY_PACKAGE_READY script={packet.scriptId} revision={revisionId} directory={revisionDirectory}");
                }
            }
            catch (Exception error)
            {
                Emit(new Packet { type = "error", requestId = packet.requestId, error = error.Message });
                yield break;
            }
            yield return LoadSharedStageAssets();
            story = gameObject.AddComponent<ShowcaseStorySession>();
            story.ExitOnCompletion = revisionDirectory != null;
            Packet finalProgress = null;
            if (revisionDirectory != null)
                story.BeforeExit = player => { if (player != null) finalProgress = Progress("closed", player); };
            story.ExitRequested = () =>
            {
                closing = true;
                Emit(finalProgress ?? new Packet { type = "closed", scriptId = packet.scriptId,
                    storyInstanceId = packet.storyInstanceId, scriptRevisionId = revisionId });
            };
            story.Load(script, packet.storyInstanceId, restore: !packet.rollingStory, revisionDirectory: revisionDirectory,
                requirePackagedAudio: revisionDirectory != null, liquidCaptions: packet.liquidCaptions,
                darkCaptions: packet.darkCaptions, liquidControls: packet.liquidControls, glassSettings: packet.glassMaterial);
            while (story.IsLoading) yield return null;
            if (story.Error != null || story.Player == null)
            {
                Emit(new Packet { type = "error", requestId = packet.requestId, error = story.Error ?? "story_unavailable" });
                yield break;
            }
            if (buffer != null) story.Follow(buffer);
            if (story.Player.State == StoryPlayerState.Ready && story.ProgressNotice == null && !story.Player.Play())
            {
                Emit(new Packet { type = "error", requestId = packet.requestId, error = "story_play_failed" });
                yield break;
            }
            restored = true;
            Emit(new Packet { type = "ready", requestId = packet.requestId, scriptId = packet.scriptId,
                storyInstanceId = packet.storyInstanceId, scriptRevisionId = revisionId });
            if (revisionDirectory != null)
            {
                var player = story.Player;
                player.StateChanged += _ => { if (story.Player == player) Emit(Progress("storyProgress", player)); };
                Emit(Progress("storyProgress", player));
            }
            Debug.Log($"STORY_READY script={packet.scriptId} revision={revisionId}");

            Packet Progress(string type, StoryPlayer player) => new Packet
            {
                type = type, scriptId = packet.scriptId, scriptRevisionId = revisionId,
                storyInstanceId = packet.storyInstanceId, currentSeconds = player.CurrentTimeSeconds,
                playbackState = player.State.ToString()
            };
        }

        IEnumerator LoadSharedStageAssets()
        {
            if (sharedStageAssets != null || string.IsNullOrEmpty(app.PackagedStageDirectory)) yield break;
            string sharedPath = Path.Combine(app.PackagedStageDirectory, "campus-shared.bundle");
            if (!File.Exists(sharedPath)) yield break;
            var request = AssetBundle.LoadFromFileAsync(sharedPath);
            yield return request;
            sharedStageAssets = request.assetBundle;
        }

        void ReceiveStory(Packet packet)
        {
            switch (packet.type)
            {
                case "storyPlay": story.Player?.Play(); break;
                case "storyPause": story.Player?.Pause(); break;
                case "storyResume": story.Player?.Resume(); break;
                case "storyStop": story.Player?.Stop(); break;
                case "storySkip": story.Player?.Skip(); break;
                case "storyChoose": story.Player?.Choose(packet.choiceId); break;
                case "storySave": story.Player?.SaveProgress(); break;
                case "storyRestore": story.RestoreProgress(packet.storyInstanceId); break;
                case "close": story.Exit(); break;
            }
        }

        IEnumerator RestoreEncounter(Packet packet, bool adv)
        {
            if (!adv) app.BeginExploration(actorPresent: false);
            encounter = gameObject.AddComponent<ShowcaseEncounterPresentation>();
            string failure = null;
            try { encounter.Initialize(packet.encounterBackgroundId, packet.liquidCaptions, packet.darkCaptions,
                packet.glassMaterial, packet.explorationScene); }
            catch (Exception error) { failure = error.Message; }
            if (failure != null)
            {
                Reply(packet, "error", failure);
                yield break;
            }
            encounter.ActorTapped = characterId => Emit(new Packet
                { type = "encounterActorTapped", characterId = characterId });
            yield return LoadEncounterActor(packet);
            yield return new WaitForEndOfFrame();
            restored = true;
            Reply(packet, "ready");
            Reply(packet, "exploreReady");
            ReportProximity();
        }

        IEnumerator LoadEncounterActor(Packet packet)
        {
            changingEncounterActor = true;
            string failure = null;
            if (packet.participants is { Length: > 0 })
                yield return encounter.LoadParticipants(PacketRoster(packet), error => failure = error);
            else
                yield return encounter.LoadActor(packet.encounterActorId, packet.encounterOutfitId ?? packet.outfitId,
                    error => failure = error);
            changingEncounterActor = false;
            Emit(new Packet
            {
                type = "encounterPresence", requestId = packet.requestId,
                characterId = encounter.CharacterId, error = failure, participants = EncounterParticipants()
            });
            if (restored) ReportProximity();
        }

        static StoryActor[] PacketRoster(Packet packet) => packet.participants?.Select(item => item == null ? null : new StoryActor
        {
            CharacterId = item.characterId, OutfitId = item.outfitId, SlotId = item.actorSlotId
        }).ToArray() ?? Array.Empty<StoryActor>();

        void ReceiveEncounter(Packet packet)
        {
            if (encounter == null) return;
            if (packet.type == "encounterRoster")
            {
                if (string.IsNullOrEmpty(packet.encounterId))
                {
                    if (!changingEncounterActor && !encounter.IsTalking) StartCoroutine(LoadEncounterActor(packet));
                }
                else if (packet.encounterId == activeEncounter)
                    EncounterReply(packet, "encounterPresence", encounter.SetPresentParticipants(PacketRoster(packet))
                        ? null : "encounter_roster_unavailable");
                return;
            }
            if (string.IsNullOrEmpty(packet.encounterId)) return;
            switch (packet.type)
            {
                case "encounterUi" when activeEncounter == packet.encounterId:
                    encounter.SetWaitingForInput(packet.state == "WaitingForPlayer" && !packet.rosterChanging);
                    if (packet.state == "Generating") encounter.ShowReplyStatus(packet.text);
                    else if (packet.state is "WaitingForPlayer" or "Failed" or "Ending") encounter.HideCaption();
                    break;
                case "encounterBegin":
                    if (activeEncounter == packet.encounterId)
                        EncounterReply(packet, "encounterReady");
                    else if (!changingEncounterActor && activeEncounter == null &&
                            (string.IsNullOrEmpty(packet.characterId) ||
                             encounter.Participants.Any(instance => instance.CharacterId == packet.characterId)) &&
                             encounter.Begin(packet.encounterBackgroundId, packet.characterId, packet.encounterId))
                    {
                        activeEncounter = packet.encounterId;
                        EncounterReply(packet, "encounterReady");
                    }
                    else EncounterReply(packet, "encounterReady", "encounter_actor_unavailable");
                    break;
                case "encounterPlay" when activeEncounter == packet.encounterId:
                    if (acceptedEncounterBeats.Contains(packet.beatId)) break;
                    if (!string.IsNullOrEmpty(packet.turnId) && !string.IsNullOrEmpty(packet.beatId))
                        encounter.RecordHistoryTurn(packet.turnId, packet.text);
                    var speech = new StoryStreamingAudio.Request
                    {
                        Id = packet.speechStreamId, NodeId = packet.speechNodeId, SampleRate = packet.speechSampleRate,
                        Channels = packet.speechChannels, InitialBufferMilliseconds = packet.speechInitialBufferMs,
                        Report = (type, error, ready, consumed, underrun) =>
                            EncounterSpeechReply(packet, type, error, ready, consumed, underrun)
                    };
                    if (!string.IsNullOrEmpty(packet.turnId) && !string.IsNullOrEmpty(packet.beatId) &&
                        encounter.Play(packet.scriptId, packet.scriptRevisionId,
                            node => EncounterReply(packet, "encounterReceipt", node: node),
                            item => EncounterReply(packet, "encounterReceipt", performance: item),
                            (state, error) => EncounterReply(packet, "encounterBeatEnded", error, state.ToString()),
                            packet.characterId, speech))
                        acceptedEncounterBeats.Add(packet.beatId);
                    else
                    {
                        if (!string.IsNullOrEmpty(speech.Id))
                            speech.Report("speechStreamFailed", "pcm_stream_beat_unavailable", 0, 0, 0);
                        EncounterReply(packet, "encounterBeatEnded", "encounter_beat_unavailable", "Failed");
                    }
                    break;
                case "encounterEnd" when activeEncounter == packet.encounterId:
                    FinishEncounter(packet, encounter.IsPlaying ? "Interrupted" : "Completed");
                    break;
            }
        }

        void FinishEncounter(Packet packet, string state)
        {
            encounter.End();
            EncounterReply(packet ?? new Packet { encounterId = activeEncounter }, "encounterEnded", state: state);
            activeEncounter = null;
            acceptedEncounterBeats.Clear();
        }

        void EncounterSpeechReply(Packet packet, string type, string error, int ready, int consumed, int underrun)
        {
            if (packet.encounterId != activeEncounter) return;
            var slot = encounter.SpeakingSlotId ?? packet.characterId;
            Emit(new Packet
            {
                type = type, requestId = packet.requestId, encounterId = packet.encounterId,
                turnId = packet.turnId, beatId = packet.beatId, actorSlotId = slot,
                characterId = encounter.CharacterForSlot(slot) ?? packet.characterId ?? encounter.CharacterId,
                nodeId = packet.speechNodeId, speechNodeId = packet.speechNodeId, speechStreamId = packet.speechStreamId,
                speechEpoch = packet.speechEpoch, speechSampleRate = packet.speechSampleRate, speechChannels = packet.speechChannels,
                speechReadyFrames = ready, speechConsumedFrames = consumed, speechUnderrunFrames = underrun, error = error
            });
        }

        void EncounterReply(Packet packet, string type, string error = null, string state = null,
            StoryNode node = null, StoryScheduledEvent performance = null)
        {
            string slot = node?.SpeakerSlotId ?? performance?.Track.ActorSlotId;
            if (slot == null && performance != null) slot = encounter.SpeakingSlotId;
            bool group = encounter.IsGroup;
            var reply = new Packet
            {
                type = type, requestId = packet.requestId, encounterId = packet.encounterId,
                characterId = encounter.CharacterForSlot(slot) ?? (group && type == "encounterReceipt" ? null : encounter.CharacterId),
                actorSlotId = slot, turnId = packet.turnId, beatId = packet.beatId,
                playbackState = state, error = error, nodeId = node?.NodeId, text = node?.Text,
                eventId = performance?.Event.EventId, eventType = performance?.Track.Type,
                participants = type is ("encounterReady" or "encounterPresence") || group && type == "encounterReceipt"
                    ? EncounterParticipants() : null,
                audienceCharacterIds = group && type == "encounterReceipt"
                    ? encounter.Participants.Select(instance => instance.CharacterId).ToArray() : null
            };
#if UNITY_EDITOR
            if (group && type is ("encounterReady" or "encounterReceipt" or "encounterPresence"))
                Debug.Log("ENCOUNTER_GROUP_PACKET " + JsonUtility.ToJson(reply));
#endif
            Emit(reply);
        }

        EncounterParticipant[] EncounterParticipants() => encounter.Participants.Select(instance => new EncounterParticipant
        {
            characterId = instance.CharacterId, outfitId = instance.OutfitId, actorSlotId = instance.ActorSlotId
        }).ToArray();

        void ReportProximity()
        {
            visitorNear = encounter?.IsNear ?? app.IsNearExplorationActor;
            Emit(new Packet { type = "exploreProximity", near = visitorNear });
            Debug.Log((app.ExplorationPlace switch
            {
                "classroom" => "CLASSROOM_EXPLORE_NEAR ",
                "dressing_room" => "WARDROBE_EXPLORE_NEAR ",
                _ => $"CAMPUS_EXPLORE_NEAR place={app.ExplorationPlace} near="
            }) + visitorNear);
        }

        IEnumerator RenderWardrobeThumbnail(Packet packet)
        {
            string id = packet.previewId;
            if (string.IsNullOrEmpty(id) || !System.Text.RegularExpressions.Regex.IsMatch(id, "^img_cos_[a-z0-9_-]+$"))
                yield break;

            var load = AssetBundle.LoadFromFileAsync(Path.Combine(Application.persistentDataPath, "wardrobe-sources", id + ".unity3d"));
            yield return load;
            var bundle = load.assetBundle;
            bool saved = false;
            if (bundle != null)
            {
                try
                {
                    var read = bundle.LoadAllAssetsAsync<Texture2D>();
                    yield return read;
                    var texture = read.allAssets.OfType<Texture2D>().FirstOrDefault(image => image.name == id);
                    if (texture != null) saved = SaveWardrobeThumbnail(id, texture);
                }
                finally { bundle.Unload(true); }
            }
            Reply(packet, saved ? "wardrobeThumbnailReady" : "wardrobeThumbnailError");
        }

        bool SaveWardrobeThumbnail(string id, Texture2D texture)
        {
            var destination = Path.Combine(Application.persistentDataPath, "wardrobe-thumbnails");
            var partial = Path.Combine(destination, id + ".tmp");
            var previous = RenderTexture.active;
            var buffer = RenderTexture.GetTemporary(texture.width, texture.height, 0,
                RenderTextureFormat.ARGB32, RenderTextureReadWrite.sRGB);
            var image = new Texture2D(texture.width, texture.height, TextureFormat.RGBA32, false);
            try
            {
                Graphics.Blit(texture, buffer);
                RenderTexture.active = buffer;
                image.ReadPixels(new Rect(0, 0, texture.width, texture.height), 0, 0);
                Directory.CreateDirectory(destination);
                File.WriteAllBytes(partial, image.EncodeToPNG());
                var target = Path.Combine(destination, id + ".png");
                if (File.Exists(target)) File.Delete(target);
                File.Move(partial, target);
                return true;
            }
            catch (Exception error)
            {
                Debug.LogWarning("Wardrobe thumbnail " + id + ": " + error.Message);
                return false;
            }
            finally
            {
                RenderTexture.active = previous;
                RenderTexture.ReleaseTemporary(buffer);
                Destroy(image);
            }
        }

        void SelectWardrobeActor(Packet packet)
        {
            string role = app.CharacterForOutfit(packet.outfitId);
            if (outfitChange != null || !app.CanLoadWardrobeOutfit(packet.outfitId, role))
            {
                Reply(packet, "wardrobeError", "outfit_unavailable");
                return;
            }
            app.DressingRoom.PlaceAtStand();
            if (role != app.CurrentEntry?.CharacterId)
                app.SelectHostCharacter(packet.outfitId, role);
            outfitChange = StartCoroutine(WaitForOutfit(packet));
        }

        IEnumerator EquipWardrobeHead(Packet packet)
        {
            yield return null;
            bool equipped = false;
            yield return app.EquipWardrobeHead(packet.headId, success => equipped = success);
            outfitChange = null;
            Reply(packet, equipped ? "wardrobeEquipped" : "wardrobeError", equipped ? null : "head_load_failed");
            if (equipped) Debug.Log($"WARDROBE_HEAD_EQUIPPED {app.WornWardrobeHead} body={app.WornWardrobeOutfit}");
        }

        void EquipWardrobeOutfit(Packet packet)
        {
            string role = app.CurrentEntry?.CharacterId;
            if (outfitChange != null || role == null || !app.CanLoadWardrobeOutfit(packet.outfitId, role) ||
                role != app.CharacterForOutfit(packet.outfitId))
            {
                Reply(packet, "wardrobeError", "outfit_unavailable");
                return;
            }
            if (app.WornWardrobeOutfit == packet.outfitId)
            {
                Reply(packet, "wardrobeEquipped");
                return;
            }
            app.ResetView();
            outfitChange = StartCoroutine(app.DressingRoom.ChangeOutfit(app, packet.outfitId,
                phase =>
                {
                    packet.phase = phase;
                    Reply(packet, "wardrobePhase");
                    Debug.Log("WARDROBE_PHASE " + phase + " " + packet.outfitId);
                },
                success =>
                {
                    outfitChange = null;
                    Reply(packet, success ? "wardrobeEquipped" : "wardrobeError", success ? null : "outfit_load_failed");
                    if (success) Debug.Log("WARDROBE_EQUIPPED " + packet.outfitId);
                }));
        }

        IEnumerator WaitForOutfit(Packet packet)
        {
            yield return null;
            while (app.IsLoading && !closing) yield return null;
            if (closing) yield break;
            bool equipped = false;
            if (app.IsReady && app.CurrentEntry?.CharacterId == app.CharacterForOutfit(packet.outfitId))
                yield return app.WearWardrobeOutfit(packet.outfitId, success => equipped = success);
            bool headEquipped = true;
            if (equipped && packet.headId != null)
                yield return app.EquipWardrobeHead(packet.headId, success => headEquipped = success);
            outfitChange = null;
            if (!equipped) Reply(packet, "wardrobeError", "outfit_load_failed");
            else if (!headEquipped) Reply(packet, "wardrobeError", "head_load_failed");
            else Reply(packet, "wardrobePreview");
        }

        void ApplyBehavior(Packet packet)
        {
            var reactions = app.Reactions;
            if (call)
            {
                ApplyCallBehavior(packet, reactions);
                return;
            }
            reactions?.TryPlayAuthoredMotion(packet.action);
            SetExpression(packet.expression);
            gaze = packet.gaze == "user" && head != null ? "user" : "none";
            pendingBehavior = packet;
        }

        void ApplyCallBehavior(Packet packet, ShowcaseReactionPlayer reactions)
        {
            if (string.IsNullOrEmpty(packet.turnId)) return;
            bool explicitIdle = string.IsNullOrEmpty(packet.phase) && packet.action == "idle";
            if (string.IsNullOrEmpty(packet.phase)) packet.phase = "start";
            int phase = packet.phase switch { "start" => 0, "middle" => 1, "end" => 2, _ => -1 };
            if (packet.phase.StartsWith("sentence:", StringComparison.Ordinal) &&
                int.TryParse(packet.phase.AsSpan("sentence:".Length), out int offset) && offset is > 0 and <= 4000)
                phase = offset + 2;
            if (phase < 0) return;
            if (packet.turnId == activeCallTurn)
            {
                if (callTurnFinished || phase <= activeCallPhase) return;
            }
            else
            {
                // The first packet can be a merged middle/end snapshot after Unity becomes ready.
                if (!callTurns.Add(packet.turnId)) return;
                callEffects?.Clear();
                if (activeCallTurn != null && !callTurnFinished)
                {
                    callEyes?.Clear();
                    reactions.Emotions?.ReleaseCallExpression();
                    reactions.ReleaseCallFace();
                    gaze = "none";
                }
                activeCallTurn = packet.turnId;
                callTurnFinished = false;
            }
            activeCallPhase = phase;
            RefreshCallTap();

            if (explicitIdle) reactions.StopCallMotion();
            else if (!string.IsNullOrEmpty(packet.action) && packet.action != "idle")
                TryPlayCallAction(reactions, packet.action);
            if (packet.faceAnimationId == "none") reactions.ReleaseCallFace();
            else if (!string.IsNullOrEmpty(packet.faceAnimationId) && callClips != null &&
                callClips.TryGetValue(packet.faceAnimationId, out var face) && face.Type == "face_motion")
                reactions.TryPlayCallFace((AnimationClip)face.Asset, face.AssetId);
            string expression = packet.expression;
            if (packet.effect is "tears" or "tears_left" or "tears_right" &&
                expression is null or "" or "neutral" or "sad" or "worried" or ShowcaseCallEyeEffects.Watery or ShowcaseCallEyeEffects.WateryLive)
                expression = ShowcaseEmotionPlayer.Crying;
            if (!string.IsNullOrEmpty(expression) && reactions.Emotions.TryPlay(expression, forCall: true))
                callEyes?.Apply(expression == ShowcaseEmotionPlayer.Crying ? ShowcaseCallEyeEffects.Watery : expression);
            if (!string.IsNullOrEmpty(packet.effect)) callEffects.TryPlay(packet.effect);
            if (DialogueCameraFraming.CallShot(packet.cameraIntent))
            {
                app.SetCallShot(packet.cameraIntent, head);
                Debug.Log($"CALL_CAMERA shot={packet.cameraIntent} turn={packet.turnId} phase={packet.phase}");
            }
            if (packet.gaze == "none" || (packet.gaze == "user" && head != null)) gaze = packet.gaze;

            // Acknowledge the selected tracks, including inherited ones, before another stage can change them.
            Debug.Log($"[CampusB7] behaviorApplied turn={packet.turnId} phase={packet.phase} " +
                $"action={reactions.ActiveBehaviorAction} expression={reactions.Emotions?.Expression ?? "neutral"} " +
                $"gaze={gaze} effect={callEffects.Active} faceAnimationId={reactions.ActiveCallFaceId}");
            Reply(packet, "behaviorApplied");
        }

        void TryPlayCallAction(ShowcaseReactionPlayer reactions, string id)
        {
            if (callClips != null && callClips.TryGetValue(id, out var asset) && asset.Type == "body_motion")
                reactions.TryPlayCallMotion((AnimationClip)asset.Asset, asset.SourceId);
            else reactions.TryPlayCallMotion(id);
        }

        void RefreshCallTap()
        {
            bool enabled = callInputWaiting && (activeCallTurn == null || callTurnFinished);
            if (enabled == callTapEnabled) return;
            callTapEnabled = enabled;
            app.SetWaitingActorTap(enabled ? TapCallActor : null);
            app.SetCallShot(enabled ? "knee_up" : "chest_up", head);
            if (!enabled) app.Reactions?.StopDialogueTap();
        }

        void TapCallActor(Ray ray)
        {
            if (app.Reactions is not { } reactions) return;
            var region = reactions.HitDialogueTap(ray, out _);
            if (region != ShowcaseReactionPlayer.TapRegion.None)
                reactions.PlayDialogueTap(region, callAssets, app.CurrentEntry.CharacterId, app.CurrentCharacterId, false);
        }

        void FinishCallBehavior(string turnId)
        {
            if (string.IsNullOrEmpty(turnId)) return;
            callTurns.Add(turnId);
            if (turnId != activeCallTurn || callTurnFinished) return;
            callTurnFinished = true;
            gaze = "none";
            app.Reactions?.Emotions?.ReleaseCallExpression();
            app.Reactions?.ReleaseCallFace();
            callEyes?.Clear();
            callEffects?.Clear(letFade: true);
            RefreshCallTap();
        }

        void ClearCallBehavior(string turnId = null, bool immediate = false)
        {
            if (!string.IsNullOrEmpty(turnId))
            {
                callTurns.Add(turnId);
                if (turnId != activeCallTurn) return;
            }
            activeCallTurn = null;
            gaze = "none";
            var reactions = app.Reactions;
            callEyes?.Clear();
            callEffects?.Clear();
            if (!immediate)
            {
                reactions?.Emotions?.ReleaseCallExpression();
                reactions?.ReleaseCallFace();
                reactions?.StopCallMotion();
                reactions?.FaceDetails?.SetPlaybackLevel(0);
                callExternalFace?.SetPlaybackLevel(0);
                RefreshCallTap();
                return;
            }
            reactions?.RestoreUnfilteredPose();
            RestoreCallGaze();
            reactions?.Emotions?.ResetExpression();
            reactions?.StopReaction(false);
            callDecals?.SetCallPanic(0);
            callDecals?.SetCallBlush(0);
            RefreshCallTap();
        }

        void SetExpression(string expression)
        {
            var emotions = app.Reactions?.Emotions;
            if (emotions != null && !emotions.TryPlay(expression, call)) emotions.TryPlay("neutral", call);
        }

        void LateUpdate()
        {
            if (!restored || closing || story != null) return;
            if (exploration && (encounter?.IsNear ?? app.IsNearExplorationActor) != visitorNear) ReportProximity();
            if (callDecals != null)
            {
                callDecals.SetCallPanic(app.Reactions.Emotions.CallPanicWeight);
                callDecals.SetCallBlush(app.Reactions.Emotions.CallBlushWeight);
            }
            if (app.Reactions != null && app.Reactions.PoseEvaluatedFrame == Time.frameCount && pendingBehavior != null)
            {
                Reply(pendingBehavior, "behaviorApplied");
                pendingBehavior = null;
            }
            if (callFaceAnchor != null) app.UpdateCallHeadLighting(callFaceAnchor);
            callBackdrop?.FitCamera();
            if (!call && !wardrobe && Time.unscaledTime >= nextSnapshot)
            {
                nextSnapshot = Time.unscaledTime + 2f;
                Reply(null, "snapshot");
            }
        }

        void ApplyCallGaze()
        {
            if (closing || gaze != "user" || head == null) return;
            headBeforeCallGaze = head.localRotation;
            callGazeApplied = true;
            var direction = app.transform.InverseTransformDirection(app.viewerCamera.transform.position - head.position);
            float turn = Mathf.Clamp(Mathf.Atan2(direction.x, direction.z) * Mathf.Rad2Deg, -18f, 18f);
            head.rotation = Quaternion.AngleAxis(turn, app.transform.up) * head.rotation;
        }

        void RestoreCallGaze()
        {
            if (!callGazeApplied) return;
            if (head != null) head.localRotation = headBeforeCallGaze;
            callGazeApplied = false;
        }

        void OnDestroy()
        {
            if (call && app != null) app.EndCallCamera();
            if (renderPipeline != null)
            {
                renderPipeline.renderScale = originalRenderQuality.Scale;
                renderPipeline.msaaSampleCount = originalRenderQuality.Msaa;
                renderPipeline.mainLightShadowmapResolution = originalRenderQuality.MainShadows;
                renderPipeline.additionalLightsShadowmapResolution = originalRenderQuality.AdditionalShadows;
                renderPipeline.shadowDistance = originalRenderQuality.ShadowDistance;
            }
            callBackdrop?.Dispose();
            if (app != null) app.Reactions?.RestoreUnfilteredPose();
            RestoreCallGaze();
            callEyes?.Clear();
            callDecals?.SetCallPanic(0);
            callDecals?.SetCallBlush(0);
            callEffects?.Clear();
            if (app != null && app.Reactions != null)
            {
                app.Reactions.AuthoredPoseEvaluating -= RestoreCallGaze;
                app.Reactions.AuthoredPoseEvaluated -= ApplyCallGaze;
            }
        }

        IEnumerator PlayAudio(Packet packet)
        {
            using (var request = UnityWebRequestMultimedia.GetAudioClip(new Uri(Path.GetFullPath(packet.path)).AbsoluteUri, AudioType.WAV))
            {
                yield return request.SendWebRequest();
                if (request.result == UnityWebRequest.Result.Success)
                {
                    clip = DownloadHandlerAudioClip.GetContent(request);
                    audioSource.clip = clip;
                    audioSource.Play();
                    Reply(packet, "audioStarted");
                    while (audioSource.isPlaying) yield return null;
                    audioSource.clip = null;
                    Destroy(clip);
                    clip = null;
                }
                else Reply(packet, "error", "audio_decode_failed");
            }
            playback = null;
        }

        void StopAudio()
        {
            if (playback != null) StopCoroutine(playback);
            playback = null;
            audioSource.Stop();
            audioSource.clip = null;
            if (clip != null) Destroy(clip);
            clip = null;
        }

        void OnApplicationPause(bool paused)
        {
            if (!paused || !restored || closing || story != null) return;
            if (call) ClearCallBehavior(immediate: true);
            app.DressingRoom?.StopVoice();
            StopAudio();
            Reply(null, "snapshot");
        }

        IEnumerator ReplyWithCallBody(Packet request)
        {
            yield return new WaitForEndOfFrame();
            if (closing || !call || app.CurrentCharacter == null || app.Reactions == null) yield break;
            var root = app.CurrentCharacter.transform;
            var bones = root.GetComponentsInChildren<Transform>(true);
            var pose = new List<CallBoneSample> { ReadCallBone("Root", root) };
            foreach (string bone in CallSampleBones)
            {
                var source = Array.Find(bones, transform => transform.name == bone);
                if (source != null) pose.Add(ReadCallBone(bone, source));
            }
            var body = app.Reactions.ReadCallBodyClip();
            var sample = new CallBodySample
            {
                time = body.time, length = body.length, loop = body.loop,
                sampledAt = Time.realtimeSinceStartupAsDouble, frame = Time.frameCount,
                triggers = app.Reactions.TriggerCount, turn = activeCallTurn, boneCount = pose.Count
            };
            Debug.LogFormat(LogType.Log, LogOption.NoStacktrace, null,
                "CALL_BODY_SAMPLE request={0} {1}", request.requestId, JsonUtility.ToJson(sample));
            foreach (var bone in pose)
                Debug.LogFormat(LogType.Log, LogOption.NoStacktrace, null,
                    "CALL_BODY_BONE request={0} {1}", request.requestId, JsonUtility.ToJson(bone));
            Reply(request, "state");
        }

        static CallBoneSample ReadCallBone(string name, Transform source) => new()
        {
            name = name, position = source.position, rotation = source.rotation, localRotation = source.localRotation
        };

        void Reply(Packet request, string type, string error = null)
        {
            if (call && type == "state" && app.Reactions?.FaceDetails is { IsReady: true } face)
            {
                var reactions = app.Reactions;
                Debug.Log(FormattableString.Invariant(
                    $"CALL_POSE_SAMPLE request={request?.requestId} body={reactions.ActiveBehaviorAction} face={reactions.ActiveCallFaceId ?? "none"} faceWeight={reactions.CallFaceLayerWeight:F3} speechBlend={face.SpeechBlend:F3} mouth={face.SpeechMouthWeight:F3}"));
            }
            bool includeWardrobe = wardrobe && (type == "ready" || type == "wardrobeCatalog");
            Emit(new Packet
            {
                type = type, requestId = request?.requestId, error = error,
                previewId = request?.previewId,
                turnId = request?.turnId, phase = request?.phase, gaze = gaze,
                outfits = includeWardrobe ? app.WardrobeOutfits() : null,
                wardrobeCharacters = includeWardrobe ? app.WardrobeEntries()
                    .GroupBy(entry => entry.CharacterId)
                    .Select(group => new WardrobeCharacter { id = group.Key, name = group.First().displayName }).ToArray() : null,
                characterId = app.IsReady ? app.CurrentEntry?.CharacterId : null,
                action = app.Reactions?.ActiveBehaviorAction ?? "idle",
                faceAnimationId = app.Reactions?.ActiveCallFaceId,
                expression = app.Reactions?.Emotions?.Expression ?? "neutral",
                effect = callEffects?.Active,
                callBackgroundId = activeCallBackgroundId,
                snapshot = !restored ? null : new Snapshot
                {
                    outfitId = wardrobe ? app.WornWardrobeOutfit : app.CurrentCharacterId,
                    headId = wardrobe ? app.WornWardrobeHead : null,
                    scene = app.IsSunset ? "sunset" : "day",
                    close = app.IsCloseView, yaw = app.OrbitYaw, pitch = app.OrbitPitch,
                    distance = app.OrbitDistance, expression = app.Reactions?.Emotions?.Expression ?? "neutral", gaze = gaze
                }
            });
        }

        void Emit(Packet packet)
        {
            if (!string.IsNullOrEmpty(worldId) && packet.type != null &&
                (packet.type.StartsWith("encounter", StringComparison.Ordinal) ||
                 packet.type.StartsWith("speechStream", StringComparison.Ordinal) ||
                 packet.type.StartsWith("speechWav", StringComparison.Ordinal)))
            {
                packet.worldId = worldId;
                packet.worldRuntimeEpoch = worldRuntimeEpoch;
            }
#if UNITY_ANDROID && !UNITY_EDITOR
            using (var player = new AndroidJavaClass("com.unity3d.player.UnityPlayer"))
            using (var activity = player.GetStatic<AndroidJavaObject>("currentActivity"))
                activity.Call("onUnityPacket", JsonUtility.ToJson(packet));
#endif
        }
    }
}
