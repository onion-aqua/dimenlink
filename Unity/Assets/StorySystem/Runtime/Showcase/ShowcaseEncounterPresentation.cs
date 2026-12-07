using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Story
{
    internal sealed class ShowcaseEncounterPresentation : MonoBehaviour
    {
        readonly StoryActorRuntimeRegistry actors = new();
        readonly List<StoryActorRuntime> participants = new();
        readonly List<StoryActorRuntime> present = new();
        readonly List<StoryActorRuntime> staging = new();
        readonly List<StoryScheduledEvent> executed = new();
        readonly List<StoryHistoryPanel.Conversation> historyTurns = new();
        static readonly WaitForEndOfFrame RenderedFrame = new();

        ShowcaseApp app;
        StoryAssetRegistry registry;
        ShowcaseStoryDispatcher dispatcher;
        StoryCaptionView captions;
        StoryActorRuntime actor;
        StoryPlayer player;
        StoryGeneratedAudio voice;
        StoryStreamingAudio streamingVoice;
        StoryNode visibleDialogue;
        StoryHistoryPanel.Conversation historyTurn;
        string historyScope;
        Coroutine beat;
        GameObject hiddenPedestal;
        Renderer[] hiddenExplorationRenderers;
        WardrobePlanarReflections hiddenExplorationReflections;
        bool advStage, resumeOnWake, suspended, waitingForInput;
        double lastFrame;
        StoryActorRuntime practiceActor;
        AudioSource practiceVoice;
        string practiceType;
        bool practiceAttempted;
        const string PracticePath = "StorySystem/EncounterPractice/";

        [Serializable]
        sealed class PracticeBindings
        {
            public PracticeBinding[] entries;
        }

        [Serializable]
        sealed class PracticeBinding
        {
            public string sourceId;
            public string[] outfitIds;
        }

        internal string CharacterId => actor?.CharacterId;
        internal bool IsNear => actor != null && (advStage || app.IsNearExplorationActor);
        internal IReadOnlyList<StoryActorRuntime> Participants => present;
        internal bool IsGroup => participants.Count > 1;
        internal string CharacterForSlot(string slotId) => actors.TryGet(slotId, out var binding) ? binding.CharacterId : null;
        internal bool IsTalking { get; private set; }
        internal bool IsPlaying => beat != null;
        internal string SpeakingSlotId { get; private set; }
        internal Action<string> ActorTapped { get; set; }

        internal void HideCaption() => captions.HideEncounterCaption();
        internal void ShowReplyStatus(string message) => captions.ShowEncounterReplyStatus(message);

        internal void Initialize(string backgroundId, bool liquidCaptions, bool darkCaptions,
            StoryGlassSettings glassSettings, string scene = null)
        {
            app = GetComponent<ShowcaseApp>();
            registry = StoryAssetRegistry.LoadDefault();
            if (app == null || app.viewerCamera == null || registry == null)
                throw new InvalidOperationException("偶遇舞台或资源注册表尚未就绪。");

            advStage = !string.IsNullOrEmpty(backgroundId);
            string place = (scene ?? backgroundId ?? "").Split('-')[0];
            if (place.StartsWith("env_3d_", StringComparison.Ordinal) ||
                place.StartsWith("env_2d_", StringComparison.Ordinal))
                place = place.Substring("env_3d_".Length);
            practiceType = place switch
            {
                "lesson_danceroom" or "adv_danceroom" => "da",
                "lesson_vocalroom" or "adv_vocalroom" => "vo",
                "lesson_visualroom" or "adv_visualroom" => "vi",
                "adv_trainingroom" => "ex",
                _ => null
            };
            StoryAsset background = null;
            if (advStage && !registry.TryResolve("background", backgroundId, null, null, null,
                    out background, out var reason))
                throw new InvalidOperationException(reason);

            captions = new StoryCaptionView(null, app.uiFont, app.viewerCamera, liquidCaptions,
                darkCaptions, liquidControls: liquidCaptions, characterForSlot: CharacterForSlot,
                glassSettings: glassSettings, playerProvider: () => player, encounterHistory: () => historyTurns,
                playbackToggle: TogglePlayback, playbackSkip: SkipPlayback, playbackSpeed: SetPlaybackSpeed,
                exitAction: End, encounterHistoryScope: () => historyScope);
            dispatcher = new ShowcaseStoryDispatcher(app, registry, actors, ShowDialogue, encounter: true);
            if (advStage)
            {
                app.SetEncounterCamera(true);
                dispatcher.CenterEncounterBackground();
                dispatcher.SetEncounterBackground(background);
                if (app.DisplayPedestal is { activeSelf: true } pedestal)
                {
                    hiddenPedestal = pedestal;
                    pedestal.SetActive(false);
                }
            }
            app.EncounterActorTap = TapActor;
        }

        internal IEnumerator LoadActor(string characterId, string outfitId, Action<string> finished) =>
            LoadParticipants(string.IsNullOrEmpty(characterId) ? Array.Empty<StoryActor>() : new[]
            {
                new StoryActor { SlotId = characterId, CharacterId = characterId, OutfitId = outfitId }
            }, finished);

        internal IEnumerator LoadParticipants(StoryActor[] roster, Action<string> finished)
        {
            if (IsTalking || roster.Length > 2 || roster.Any(binding => binding == null ||
                    string.IsNullOrEmpty(binding.CharacterId) || binding.SlotId != binding.CharacterId ||
                    string.IsNullOrEmpty(binding.OutfitId)) ||
                roster.Select(binding => binding.SlotId).Distinct(StringComparer.Ordinal).Count() != roster.Length)
            {
                finished("偶遇演员列表无效。");
                yield break;
            }

            var next = new List<StoryActorRuntime>(roster.Length);
            foreach (var binding in roster)
            {
                if (actors.TryGet(binding.SlotId, out var existing) && existing.OutfitId == binding.OutfitId)
                {
                    next.Add(existing);
                    continue;
                }

                StoryActorRuntime loaded = null;
                string error = null;
                yield return LoadActorBinding(binding, (instance, failure) => (loaded, error) = (instance, failure));
                if (loaded == null)
                {
                    ClearStaging();
                    finished(error);
                    yield break;
                }
                next.Add(loaded);
            }

            StopPractice();
            var priorActor = actor;
            dispatcher.FinishEncounter();
            foreach (var prior in participants)
                if (!next.Contains(prior)) actors.Remove(prior.ActorSlotId);
            foreach (var instance in staging) actors.Register(instance);
            staging.Clear();
            participants.Clear();
            participants.AddRange(next);
            present.Clear();
            present.AddRange(next);
            actor = participants.FirstOrDefault();
            if (actor != priorActor) practiceAttempted = false;
            for (int i = 0; i < participants.Count; i++)
            {
                var instance = participants[i];
                float side = participants.Count == 1 ? 0 : i == 0 ? -1 : 1;
                instance.SetLayout(new StoryActorPose(new Vector3(side * .53f, 0, 0),
                    Quaternion.Euler(0, -side * 13f, 0), Vector3.one));
                instance.ActorRoot.SetActive(true);
                Debug.Log($"ENCOUNTER_ACTOR_READY character={instance.CharacterId} outfit={instance.OutfitId} " +
                    $"slot={instance.ActorSlotId} model={instance.Model.GetInstanceID()} appearance={instance.AppearanceOutfitId}");
            }
            app.SetExplorationActorPresent(actor != null);
            app.SetExplorationEncounterActors(participants.Count > 1
                ? participants.Select(instance => instance.ActorRoot.transform).ToArray() : null);
            if (advStage)
            {
                dispatcher.CenterEncounterBackground();
                if (actor != null) dispatcher.FrameEncounterActor(actor);
            }
            finished(null);
        }

        internal bool SetPresentParticipants(StoryActor[] roster)
        {
            if (!IsGroup || !IsTalking || IsPlaying || roster.Length == 0 || roster.Length > participants.Count)
                return false;
            var next = new List<StoryActorRuntime>(roster.Length);
            foreach (var binding in roster)
            {
                if (binding == null || !actors.TryGet(binding.SlotId, out var instance) ||
                    instance.CharacterId != binding.CharacterId || instance.OutfitId != binding.OutfitId || next.Contains(instance))
                    return false;
                next.Add(instance);
            }
            present.Clear();
            present.AddRange(next);
            foreach (var instance in participants)
                instance.SetPresence(present.Contains(instance));
            dispatcher.FrameEncounterActor(present.Contains(actor) ? actor : present[0]);
            return true;
        }

        internal void RefreshDisplayLayout()
        {
            if (dispatcher == null) return;
            if (IsTalking)
            {
                dispatcher.RefreshEncounterFrame(actor);
                return;
            }
            if (!advStage) return;
            if (actor != null) dispatcher.FrameEncounterActor(actor);
            else dispatcher.CenterEncounterBackground();
        }

        IEnumerator LoadActorBinding(StoryActor binding, Action<StoryActorRuntime, string> finished)
        {
            var characterId = binding.CharacterId;
            var outfitId = binding.OutfitId;
            if (!registry.TryResolve("character", characterId, "character." + outfitId,
                    characterId, outfitId, out var asset, out var reason))
            {
                finished(null, reason);
                yield break;
            }
            var entry = app.FindStoryCharacter(characterId, outfitId);
            if (entry == null || entry.resourcePath != asset.ResourcesPath)
            {
                finished(null, "人物服装不在当前演出目录 " + outfitId);
                yield break;
            }
            var look = app.SavedLookFor(characterId);
            var motion = Resources.LoadAsync<ShowcaseReactionProfile>(ShowcaseApp.ReactionPath(entry));
            var face = Resources.LoadAsync<ShowcaseFaceDetailProfile>("Showcase/FaceDetails/" + characterId);
            ShowcaseCharacter appearance = entry;
            GameObject model = null;
            WardrobePackedOutfit packed = null;
            yield return app.LoadAppearance(entry, look, (outfit, prefab, pack) => (appearance, model, packed) = (outfit, prefab, pack));
            var physics = packed?.physics;
            if (physics == null)
            {
                var request = Resources.LoadAsync<ShowcaseOriginalPhysicsProfile>(ShowcaseApp.PhysicsPath(appearance));
                yield return request;
                physics = request.asset as ShowcaseOriginalPhysicsProfile;
            }
            yield return motion;
            yield return face;

            string error = null;
            StoryActorRuntime instance = null;
            try
            {
                if (model == null || motion.asset is not ShowcaseReactionProfile { idle: not null } reaction)
                    throw new InvalidOperationException("角色模型或待机动画缺失 " + outfitId);
                instance = new StoryActorRuntime(app, binding, app.ExplorationActorAnchor);
                instance.Bind(app, entry, model, reaction, face.asset as ShowcaseFaceDetailProfile, physics, appearance);
                instance.ActorRoot.SetActive(false);
                staging.Add(instance);
            }
            catch (Exception failure)
            {
                instance?.Dispose();
                instance = null;
                error = failure.Message;
            }
            if (instance != null)
            {
                if (look != null) yield return instance.EquipSavedLook(app, appearance, look);
                if (!advStage) instance.ApplyExplorationLighting(app);
            }
            finished(instance, error);
        }

        bool TapActor(Ray ray)
        {
            if (IsTalking || !IsNear) return false;
            var tapped = participants.FirstOrDefault(instance => instance.Reactions.HitTest(ray));
            if (tapped == null) return false;
            ActorTapped?.Invoke(tapped.CharacterId);
            return true;
        }

        internal bool Begin(string backgroundId, string characterId, string encounterId = null)
        {
            if (IsTalking || !IsNear) return false;
            if (practiceActor != null)
            {
                if (practiceVoice != null) practiceVoice.Stop();
                practiceActor.Reactions.SetStoryVoice(null);
                practiceActor.Reactions.FadeStoryBodyToIdle();
            }
            historyTurns.Clear();
            historyTurn = null;
            historyScope = encounterId;
            IsTalking = true;
            app.SetEncounterCamera(true);
            app.SetInterfaceBlocked(this, true);
            if (advStage) dispatcher.CenterEncounterBackground();
            else ShowExplorationBackdrop(backgroundId);
            dispatcher.FrameEncounterActor(present.FirstOrDefault(instance => instance.CharacterId == characterId) ?? actor);
            return true;
        }

        internal void SetWaitingForInput(bool waiting)
        {
            waiting &= IsTalking && !IsPlaying;
            if (waitingForInput == waiting) return;
            waitingForInput = waiting;
            app.SetWaitingActorTap(waiting ? TapWaitingActor : null);
            if (waiting) dispatcher.FrameEncounterWaiting(actor);
            else
                foreach (var instance in present) instance.Reactions.StopDialogueTap();
        }

        void TapWaitingActor(Ray ray)
        {
            if (suspended || IsPlaying) return;
            StoryActorRuntime target = null;
            var region = ShowcaseReactionPlayer.TapRegion.None;
            float nearest = float.PositiveInfinity;
            foreach (var instance in present)
            {
                var hit = instance.Reactions.HitDialogueTap(ray, out float distance);
                if (hit == ShowcaseReactionPlayer.TapRegion.None || distance >= nearest) continue;
                target = instance;
                region = hit;
                nearest = distance;
            }
            if (target == null) return;
            foreach (var instance in present)
                if (instance != target) instance.Reactions.StopDialogueTap();
            target.Reactions.PlayDialogueTap(region, registry, target.CharacterId, target.OutfitId, true);
        }

        void ShowExplorationBackdrop(string backgroundId)
        {
            var environment = app.ExplorationEnvironment;
            if (environment == null || string.IsNullOrEmpty(backgroundId) ||
                !registry.TryResolve("background", backgroundId, null, null, null, out var background, out _)) return;

            dispatcher.SetEncounterBackground(background);
            hiddenExplorationRenderers = environment.GetComponentsInChildren<Renderer>()
                .Where(renderer => renderer.enabled).ToArray();
            foreach (var renderer in hiddenExplorationRenderers) renderer.enabled = false;
            if (environment.TryGetComponent<WardrobePlanarReflections>(out var reflections) && reflections.enabled)
            {
                hiddenExplorationReflections = reflections;
                reflections.enabled = false;
            }
            Debug.Log($"ENCOUNTER_BACKDROP_SHOWN source={backgroundId}");
        }

        void RestoreExplorationBackdrop()
        {
            if (hiddenExplorationRenderers == null) return;
            dispatcher.HideEncounterBackground();
            foreach (var renderer in hiddenExplorationRenderers)
                if (renderer != null) renderer.enabled = true;
            hiddenExplorationRenderers = null;
            if (hiddenExplorationReflections != null) hiddenExplorationReflections.enabled = true;
            hiddenExplorationReflections = null;
            Debug.Log("ENCOUNTER_BACKDROP_HIDDEN");
        }

        internal bool Play(string scriptId, string revisionId, Action<StoryNode> dialogue,
            Action<StoryScheduledEvent> performance, Action<StoryPlayerState, string> finished)
            => Play(scriptId, revisionId, dialogue, performance, finished, null);

        internal bool Play(string scriptId, string revisionId, Action<StoryNode> dialogue,
            Action<StoryScheduledEvent> performance, Action<StoryPlayerState, string> finished, string expectedSpeaker,
            StoryStreamingAudio.Request speech = null)
        {
            if (!IsTalking || beat != null) return false;
            StoryScript script;
            string directory;
            try
            {
                script = UnityStoryRepository.LoadPrivateGenerated(scriptId, revisionId, out directory);
            }
            catch (Exception error)
            {
                if (!string.IsNullOrEmpty(speech?.Id))
                    speech.Report("speechStreamFailed", "pcm_stream_script_unavailable", 0, 0, 0);
                finished(StoryPlayerState.Failed, error.Message);
                return true;
            }
            return Play(script, directory, dialogue, performance, finished, expectedSpeaker, speech);
        }

        internal bool Play(StoryScript script, string directory, Action<StoryNode> dialogue,
            Action<StoryScheduledEvent> performance, Action<StoryPlayerState, string> finished)
            => Play(script, directory, dialogue, performance, finished, null);

        internal bool Play(StoryScript script, string directory, Action<StoryNode> dialogue,
            Action<StoryScheduledEvent> performance, Action<StoryPlayerState, string> finished, string expectedSpeaker,
            StoryStreamingAudio.Request speech = null)
        {
            if (!IsTalking || beat != null) return false;
            var speaker = script.Actors.Count == 1 ? script.Actors[0] : null;
            if (speaker == null || !actors.TryGet(speaker.SlotId, out var binding) || !present.Contains(binding) ||
                speaker.CharacterId != binding.CharacterId || speaker.OutfitId != binding.OutfitId ||
                !string.IsNullOrEmpty(expectedSpeaker) && expectedSpeaker != binding.CharacterId ||
                script.Choices.Count != 0 || script.Nodes.Any(node => node.Type is "choice" or "narration" ||
                    node.Type == "dialogue" && node.SpeakerSlotId != speaker.SlotId) ||
                IsGroup && (script.Nodes.Count(node => node.Type == "dialogue") != 1 ||
                    script.Tracks.Any(track => !string.IsNullOrEmpty(track.ActorSlotId) &&
                        present.All(instance => instance.ActorSlotId != track.ActorSlotId)) ||
                    script.Tracks.Any(track => track.Type == "voice" && track.ActorSlotId != speaker.SlotId) ||
                    script.Tracks.Where(track => track.Type == "voice").Sum(track => track.Events.Count) > 1))
            {
                if (!string.IsNullOrEmpty(speech?.Id))
                    speech.Report("speechStreamFailed", "pcm_stream_speaker_unavailable", 0, 0, 0);
                finished(StoryPlayerState.Failed, "偶遇剧本与当前人物或回合类型不一致。");
                return true;
            }
            AddPracticePerformance(script, speaker);
            if (!string.IsNullOrEmpty(speech?.Id))
            {
                var lines = script.Nodes.Where(node => node.Type == "dialogue").ToArray();
                if (lines.Length == 1 && lines[0].NodeId == speech.NodeId &&
                    !string.IsNullOrWhiteSpace(lines[0].Text) &&
                    !script.Tracks.Any(track => track.Type == "voice" && track.Events.Count != 0) &&
                    StoryStreamingAudio.CanRead(speech.Id, speech.SampleRate, speech.Channels))
                    streamingVoice = new StoryStreamingAudio(speech);
                else
                    speech.Report("speechStreamFailed", "pcm_stream_binding", 0, 0, 0);
            }
            SetWaitingForInput(false);
            StopPractice();
            SpeakingSlotId = binding.ActorSlotId;
            beat = StartCoroutine(PlayBeat(script, directory, dialogue, performance, finished, binding, speech?.Report));
            return true;
        }

        void AddPracticePerformance(StoryScript script, StoryActor speaker)
        {
            if (script == null || speaker == null || string.IsNullOrEmpty(practiceType) || script.Tracks == null)
                return;
            if (script.Tracks.Any(track => track != null && track.ActorSlotId == speaker.SlotId &&
                    track.Events != null && track.Events.Any(item => item != null &&
                        (item.Operation == "story_practice" ||
                         item.SourceAssetId?.StartsWith("mot_lesson_", StringComparison.Ordinal) == true))))
                return;

            string motionId = practiceType switch
            {
                "da" => "mot_lesson_chr_cmmn_cmmn-ex-idle-a-001_lp",
                "ex" => "mot_lesson_chr_cmmn_cmmn-ex-idle-c-001_lp",
                "vo" => "mot_lesson_chr_cmmn_cmmn-vo-idle-001_lp",
                "vi" => "mot_lesson_chr_cmmn_cmmn-vi-idle-ac-001_in",
                _ => null
            };
            var clip = string.IsNullOrEmpty(motionId)
                ? null : Resources.Load<AnimationClip>(PracticePath + motionId);
            if (clip == null) return;

            double duration = script.Nodes == null ? 0 : script.Nodes
                .Where(node => node != null)
                .Select(node => node.SourceTimeSeconds + node.DurationSeconds.GetValueOrDefault())
                .DefaultIfEmpty(0)
                .Max();
            bool loop = clip.isLooping;
            if (loop) duration = Math.Max(duration, clip.length);
            else duration = clip.length;

            string eventId = script.ScriptId + ":practice:" + motionId;
            script.Tracks.Add(new StoryTrack
            {
                TrackId = eventId,
                Type = "actor_behavior",
                ActorSlotId = speaker.SlotId,
                Events = new List<StoryEvent>
                {
                    new StoryEvent
                    {
                        EventId = eventId,
                        SourceAssetId = motionId,
                        Operation = "story_practice",
                        StartSeconds = 0,
                        DurationSeconds = duration,
                        Loop = loop,
                        Data = new JObject
                        {
                            ["encounterPractice"] = true,
                            ["returnToIdle"] = true
                        },
                        Source = new StorySourceReference
                        {
                            RawCommand = "encounterPractice",
                            BranchScope = "root"
                        }
                    }
                }
            });
            // The in-memory encounter extension is intentionally a new revision. Packaged audio
            // remains keyed by its original event IDs and is unaffected by the added motion.
            script.ScriptRevision = null;
            Debug.Log($"ENCOUNTER_PRACTICE_STORY actor={speaker.CharacterId} scene={practiceType} motion={motionId} duration={duration:F3}");
        }

        IEnumerator PlayBeat(StoryScript script, string directory, Action<StoryNode> dialogue,
            Action<StoryScheduledEvent> performance, Action<StoryPlayerState, string> finished, StoryActorRuntime speaker,
            Action<string, string, int, int, int> reportPlayback)
        {
            yield return null;
            voice = new StoryGeneratedAudio { ReportPlayback = reportPlayback };
            yield return voice.Load(script, directory);
            while (suspended) yield return null;
            if (voice.LoadError != null)
                Debug.LogWarning($"ENCOUNTER_VOICE_FALLBACK script={script.ScriptId} {voice.LoadError}");
            dispatcher.BeginEncounterBeat(voice, speaker, streamingVoice);
            player = new StoryPlayer(new ShowcaseStorySession.SelectedScript(script), dispatcher);
            player.EventExecuted += executed.Add;
            if (player.LoadScript(script.ScriptId) && player.Play())
            {
                Debug.Log($"ENCOUNTER_BEAT_STARTED script={script.ScriptId} slot={speaker.ActorSlotId} model={speaker.Model.GetInstanceID()}");
                lastFrame = Time.realtimeSinceStartupAsDouble;
                while (true)
                {
                    dispatcher.Tick(player.CurrentTimeSeconds);
                    yield return RenderedFrame;
                    if (visibleDialogue != null)
                    {
                        dialogue(visibleDialogue);
                        visibleDialogue = null;
                    }
                    captions.Refresh(player);
                    foreach (var item in executed) performance(item);
                    executed.Clear();
                    if (player.State is not (StoryPlayerState.Playing or StoryPlayerState.Paused) &&
                        (player.State != StoryPlayerState.Completed || streamingVoice is not { Finished: false })) break;

                    yield return null;
                    double now = Time.realtimeSinceStartupAsDouble;
                    double delta = now - lastFrame;
                    lastFrame = now;
                    player.Tick(delta);
                }
            }

            var state = player.State;
            var failure = state == StoryPlayerState.Failed ? player.Diagnostics.LastOrDefault()?.Message : null;
            var seconds = player.CurrentTimeSeconds;
            ReleaseBeat();
            Debug.Log($"ENCOUNTER_BEAT_ENDED script={script.ScriptId} state={state} seconds={seconds:F3}");
            finished(state, failure);
        }

        internal void RecordHistoryTurn(string turnId, string question)
        {
            if (historyTurn?.Id == turnId) return;
            historyTurn = new StoryHistoryPanel.Conversation(turnId, question);
            historyTurns.Add(historyTurn);
        }

        void ShowDialogue(StoryNode node)
        {
            if (node.Type != "dialogue" || string.IsNullOrWhiteSpace(node.Text)) return;
            if (historyTurn != null) historyTurn.Replies.Add(node);
            else
            {
                var dialogue = new StoryHistoryPanel.Conversation(node.NodeId, "");
                dialogue.Replies.Add(node);
                historyTurns.Add(dialogue);
            }
            captions.ShowNode(node);
            visibleDialogue = node;
        }

        void TogglePlayback()
        {
            switch (player?.State)
            {
                case StoryPlayerState.Playing:
                    player.Pause();
                    break;
                case StoryPlayerState.Paused:
                    player.Resume();
                    break;
                default:
                    player?.Play();
                    break;
            }
        }

        void SkipPlayback() => player?.Skip();

        void SetPlaybackSpeed(float speed)
        {
            if (player == null) return;
            player.SetPlaybackSpeed(speed);
            dispatcher.SetPlaybackSpeed(speed);
        }

        void ReleaseBeat()
        {
            dispatcher?.EndEncounterBeat(player?.CurrentTimeSeconds ?? 0);
            player = null;
            voice?.Dispose();
            voice = null;
            streamingVoice?.Fail("pcm_stream_interrupted");
            streamingVoice?.Dispose();
            streamingVoice = null;
            beat = null;
            SpeakingSlotId = null;
            resumeOnWake = false;
            visibleDialogue = null;
            executed.Clear();
        }

        internal void End()
        {
            if (!IsTalking) return;
            StopPractice();
            SetWaitingForInput(false);
            if (beat != null) StopCoroutine(beat);
            player?.Stop();
            ReleaseBeat();
            IsTalking = false;
            captions.HideEncounterCaption();
            dispatcher.FinishEncounter();
            app.SetInterfaceBlocked(this, false);
            present.Clear();
            present.AddRange(participants);
            foreach (var instance in participants) instance.SetPresence(true);
            if (advStage)
            {
                dispatcher.FrameEncounterActor(actor);
            }
            else
            {
                RestoreExplorationBackdrop();
                app.SetEncounterCamera(false);
            }
        }

        void Update()
        {
            if (player == null) captions?.TickVisuals();
            if (!suspended && practiceActor != null)
            {
                var reactions = practiceActor.Reactions;
                reactions.SampleWaitingStoryPose(Time.unscaledDeltaTime);
                if (string.IsNullOrEmpty(reactions.ActiveMotionId)) StopPractice();
                else if (IsTalking) return;
            }
            if (!IsTalking)
            {
                if (actor != null && app.RefreshExplorationActorLighting())
                    foreach (var instance in participants) instance.RefreshSceneLighting(app);
                if (!suspended && !practiceAttempted && practiceType != null && IsNear && !IsGroup)
                    StartPractice();
                return;
            }
            if (suspended) return;
            foreach (var instance in present)
            {
                var reactions = instance.Reactions;
                if (!reactions.IsStoryPerformance) continue;
                instance.AdvanceEncounterBreathing(Time.unscaledDeltaTime);
                if (player == null || player.State == StoryPlayerState.Completed)
                    reactions.SampleWaitingStoryPose(Time.unscaledDeltaTime);
            }
        }

        void StartPractice()
        {
            practiceAttempted = true;
            string suffix = practiceType switch
            {
                "da" => "ex-idle-a-001_lp",
                "ex" => "ex-idle-c-001_lp",
                "vo" => "vo-idle-001_lp",
                _ => "vi-idle-ac-001_in"
            };
            string id = "mot_lesson_chr_cmmn_cmmn-" + suffix;
            var manifest = Resources.Load<TextAsset>(PracticePath + "bindings");
            var binding = manifest != null ? JsonUtility.FromJson<PracticeBindings>(manifest.text)
                .entries.FirstOrDefault(entry => entry.sourceId == id) : null;
            if (binding == null || !Array.Exists(binding.outfitIds, outfit => outfit == actor.AppearanceOutfitId)) return;
            var body = Resources.Load<AnimationClip>(PracticePath + id);
            if (body == null || !actor.Reactions.BeginStoryPerformance()) return;

            var speech = Resources.Load<AudioClip>(PracticePath + "Voice/" + actor.CharacterId + "-" + practiceType);
            float duration = Mathf.Min(body.length, 4.5f);
            actor.Reactions.PlayStoryClip(body, id, false, 0, 0, duration, .28, false, 1, returnToIdle: true);
            practiceActor = actor;
            if (speech != null)
            {
                if (practiceVoice == null)
                {
                    practiceVoice = gameObject.AddComponent<AudioSource>();
                    practiceVoice.playOnAwake = false;
                    practiceVoice.volume = .75f;
                }
                practiceVoice.clip = speech;
                practiceVoice.Play();
                actor.Reactions.SetStoryVoice(practiceVoice);
            }
            Debug.Log($"ENCOUNTER_PRACTICE actor={actor.CharacterId} scene={practiceType} motion={id} voice={speech?.name ?? "none"}");
        }

        void StopPractice()
        {
            if (practiceActor == null) return;
            if (practiceVoice != null)
            {
                practiceVoice.Stop();
                practiceVoice.clip = null;
            }
            practiceActor.Reactions.EndStoryPerformance();
            practiceActor = null;
        }

        void OnApplicationPause(bool pause)
        {
            suspended = pause;
            if (pause)
            {
                StopPractice();
                if (waitingForInput)
                    foreach (var instance in present) instance.Reactions.StopDialogueTap();
                resumeOnWake = player?.Pause() == true;
                if (!resumeOnWake && IsTalking)
                {
                    dispatcher?.SetPaused(true);
                    resumeOnWake = true;
                }
            }
            else if (resumeOnWake)
            {
                lastFrame = Time.realtimeSinceStartupAsDouble;
                if (player?.Resume() != true) dispatcher?.SetPaused(false);
                resumeOnWake = false;
            }
        }

        void OnDestroy()
        {
            StopPractice();
            End();
            if (practiceVoice != null) Destroy(practiceVoice);
            if (app != null)
            {
                app.EncounterActorTap = null;
                app.SetEncounterCamera(false);
                app.SetExplorationEncounterActors(null);
            }
            dispatcher?.Dispose();
            if (hiddenPedestal != null) hiddenPedestal.SetActive(true);
            actors.DisposeAll();
            ClearStaging();
            captions?.Dispose();
        }

        void ClearStaging()
        {
            foreach (var instance in staging) instance.Dispose();
            staging.Clear();
        }
    }
}
