using System;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

namespace Campus.Showcase
{
    /// <summary>Authored idle and interaction clips on this skeleton, evaluated before secondary physics.</summary>
    public sealed partial class ShowcaseReactionPlayer : MonoBehaviour
    {
        public bool IsReady {get;private set;}
        public bool IsReacting {get;private set;}
        public bool IsCallMotionPlaying { get; private set; }
        internal float CallMotionWeight => IsCallMotionPlaying
            ? mixer.GetInputWeight(1) + mixer.GetInputWeight(2) : 0;
        internal (double time, float length, bool loop) ReadCallBodyClip()
        {
            if (!IsCallMotionPlaying || !action.IsValid()) return (0, 0, false);
            var clip = action.GetAnimationClip();
            return (action.GetTime(), clip.length, clip.isLooping);
        }
        public bool VoiceEnabled {get;set;}=true;
        public int TriggerCount {get;private set;}
        public string ActiveMotionId {get;private set;}="";
        public string ActiveVoiceId {get;private set;}="";
        public string ActiveReactionName {get;private set;}="";
        public string ActiveBehaviorAction { get; private set; } = "idle";
        public float IdleTime => (float)idleTime;
        public int IdleCycleCount {get;private set;}
        public int ReactionCount => profile?.reactions?.Length??0;
        public int PoseEvaluatedFrame {get;private set;}=-1;
        public AudioSource ActiveSpeechSource
        {
            get
            {
                if (IsStoryPerformance) return IsDialogueTapVoicePlaying ? voice : storyVoice;
                return externalVoice != null && externalVoice.isPlaying ? externalVoice : voice;
            }
        }
        public ShowcaseFaceDetailPlayer FaceDetails {get;set;}
        internal ShowcaseFaceDecals FaceDecals { get; set; }
        public ShowcaseEmotionPlayer Emotions { get; set; }
        public ShowcaseSecondaryMotionPlayer SecondaryMotion {get;set;}
        public ShowcaseOriginalPhysicsPlayer OriginalPhysics {get;set;}
        public event Action<string,string> ReactionStarted;
        public event Action ReactionStopped;
        // Live facial layers restore before the graph and capture after every evaluation,
        // including explicit stop/reset. This also covers curves that Unity treats as constant.
        public event Action AuthoredPoseEvaluating;
        public event Action AuthoredPoseEvaluated;

        ShowcaseReactionProfile profile;
        AudioSource voice,externalVoice;
        Animator animator;
        ShowcasePoseTracking poseTracking;
        ShowcaseHeldPoseIdle heldPoseIdle;
        internal float HeldPoseIdleWeight { get; private set; }
        PlayableGraph graph;
        AnimationMixerPlayable mixer;
        AnimationClipPlayable idle,action,fadingCallAction;
        AnimationLayerMixerPlayable callFaceLayer;
        AnimationClipPlayable callFace, previousCallFace;
        float callFaceWeight, previousCallFaceWeight;
        bool callFaceReleasing;
        internal string ActiveCallFaceId { get; private set; }
        internal float CallFaceLayerWeight => callFaceWeight + previousCallFaceWeight * (1 - callFaceWeight);
        SkinnedMeshRenderer[] surfaces;
        Mesh hitMesh;
        float elapsed,holdDuration,nextAllowed;
        float callFadeElapsed,callFadeDuration,callFadeWeight;
        string fadingCallMotionId;
        double idleTime;
        int nextReaction,nextVoice;
        bool applicationPaused;
        const float FadeIn=.18f,FadeOut=.32f,Cooldown=.3f;
        const float CallFadeIn = .22f, CallFadeOut = .55f;

        public void Initialize(ShowcaseReactionProfile source,AudioSource otherVoice)
        {
            if(IsReady||source==null||source.idle==null)return;
            profile=source;externalVoice=otherVoice;surfaces=GetComponentsInChildren<SkinnedMeshRenderer>();
            hitMesh=new Mesh{name="ClickBoundsScratch"};
            voice=gameObject.AddComponent<AudioSource>();voice.playOnAwake=false;voice.spatialBlend=0;voice.loop=false;voice.volume=.85f;voice.pitch=1;
            animator=GetComponent<Animator>();if(animator==null)animator=gameObject.AddComponent<Animator>();
            poseTracking = new ShowcasePoseTracking(gameObject);
            heldPoseIdle = ShowcaseHeldPoseIdle.Create(gameObject, profile);
            animator.applyRootMotion=false;animator.fireEvents=false;animator.cullingMode=AnimatorCullingMode.AlwaysAnimate;
            graph=PlayableGraph.Create("Showcase authored idle and reactions");graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
            mixer=AnimationMixerPlayable.Create(graph,3);
            idle=AnimationClipPlayable.Create(graph,profile.idle);idle.SetSpeed(0);idle.SetTime(0);idle.SetApplyFootIK(false);idle.SetApplyPlayableIK(false);
            graph.Connect(idle,0,mixer,0);mixer.SetInputWeight(0,1);
            var output=AnimationPlayableOutput.Create(graph,"Character motion",animator);output.SetSourcePlayable(mixer);
            graph.Play();IsReady=true;EvaluateAuthoredPose();
        }

        public string GetReactionName(int index)
        {
            if(index<0||index>=ReactionCount)return "";
            return ReactionName(profile.reactions[index]);
        }

        static string ReactionName(ShowcaseReactionProfile.Reaction selected)
        {
            if(selected==null)return "";
            return !string.IsNullOrEmpty(selected.displayName)?selected.displayName:
                !string.IsNullOrEmpty(selected.sourceMotionId)?selected.sourceMotionId:selected.clip!=null?selected.clip.name:"";
        }

        public bool HitTest(Ray ray)
        {
            if(!IsReady||!isActiveAndEnabled)return false;
            foreach(var renderer in surfaces)
            {
                if(renderer==null||!renderer.enabled||renderer.name.StartsWith("Outline_",StringComparison.Ordinal))continue;
                renderer.BakeMesh(hitMesh);if(hitMesh.vertexCount==0)continue;hitMesh.RecalculateBounds();
                var localRay=new Ray(renderer.transform.InverseTransformPoint(ray.origin),renderer.transform.InverseTransformDirection(ray.direction));
                if(hitMesh.bounds.IntersectRay(localRay))return true;
            }
            return false;
        }

        public bool TryReact()
        {
            if(ReactionCount==0)return false;
            int selected=nextReaction%ReactionCount;
            if(!TryReact(selected))return false;
            nextReaction=(selected+1)%ReactionCount;
            return true;
        }

        /// <summary>Explicit selection does not alter the ordinary click-cycle order.</summary>
        public bool TryReact(int index) => TryStartReaction(index, true);

        public bool TryPlayAuthoredMotion(string actionId)
        {
            if (actionId == "idle")
            {
                if (ActiveBehaviorAction != "idle") StopReaction(false);
                return true;
            }
            if (string.IsNullOrEmpty(actionId) || !IsReady) return false;
            int index = Array.FindIndex(profile.reactions, reaction => reaction != null && reaction.clip != null &&
                !reaction.isGenerated && (reaction.sourceMotionId == actionId ||
                    actionId == "nod" && (reaction.sourceMotionId?.Contains("_yes-", StringComparison.Ordinal) ?? false)));
            if (!TryStartReaction(index, false)) return false;
            ActiveBehaviorAction = actionId;
            return true;
        }

        public bool TryPlayCallMotion(string actionId, bool replayHeld = false)
        {
            if (!IsReady || string.IsNullOrEmpty(actionId) || actionId == "idle") return false;
            var selected = System.Linq.Enumerable.FirstOrDefault(profile.CallReactions, reaction => reaction.sourceMotionId == actionId);
            return TryPlayCallMotion(selected, actionId, replayHeld);
        }

        internal bool TryPlayCallMotion(AnimationClip clip, string actionId, bool restart = false)
        {
            var selected = new ShowcaseReactionProfile.Reaction { clip = clip, sourceMotionId = actionId };
            return TryPlayCallMotion(selected, actionId, replayHeld: false, restart: restart);
        }

        bool TryPlayCallMotion(ShowcaseReactionProfile.Reaction selected, string actionId, bool replayHeld, bool restart = false)
        {
            if (!restart && IsCallMotionPlaying && action.IsValid() && ActiveBehaviorAction == actionId &&
                (!replayHeld || elapsed < holdDuration)) return true;
            if (!TryStartReaction(selected, false, callMotion: true)) return false;
            ActiveBehaviorAction = actionId;
            return true;
        }

        internal bool TryPlayCallFace(AnimationClip clip, string id, bool restart = false)
        {
            if (!IsReady || !isActiveAndEnabled || applicationPaused || IsStoryPerformance || clip == null || clip.length <= 0)
                return false;
            if (!restart && callFace.IsValid() && ActiveCallFaceId == id) return true;
            if (!callFaceLayer.IsValid())
            {
                callFaceLayer = AnimationLayerMixerPlayable.Create(graph, 3);
                graph.Connect(mixer, 0, callFaceLayer, 0);
                callFaceLayer.SetInputWeight(0, 1);
                ((AnimationPlayableOutput)graph.GetOutput(0)).SetSourcePlayable(callFaceLayer);
            }

            RemovePreviousCallFace();
            if (callFace.IsValid())
            {
                graph.Disconnect(callFaceLayer, 2);
                previousCallFace = callFace;
                previousCallFaceWeight = callFaceWeight;
                graph.Connect(previousCallFace, 0, callFaceLayer, 1);
                callFaceLayer.SetInputWeight(1, previousCallFaceWeight);
            }
            callFace = AnimationClipPlayable.Create(graph, clip);
            callFace.SetSpeed(0);
            callFace.SetTime(0);
            graph.Connect(callFace, 0, callFaceLayer, 2);
            callFaceLayer.SetInputWeight(2, 0);
            callFaceWeight = 0;
            callFaceReleasing = false;
            ActiveCallFaceId = id;
            return true;
        }

        internal void ReleaseCallFace()
        {
            callFaceReleasing = true;
            ActiveCallFaceId = null;
        }

        void UpdateCallFace(float delta)
        {
            if (!callFace.IsValid()) return;
            AdvanceClip(callFace, callFace.GetTime() + delta);
            callFaceWeight = Mathf.MoveTowards(callFaceWeight, callFaceReleasing ? 0 : 1, delta / .16f);
            callFaceLayer.SetInputWeight(2, callFaceWeight);
            if (previousCallFace.IsValid())
            {
                AdvanceClip(previousCallFace, previousCallFace.GetTime() + delta);
                previousCallFaceWeight = Mathf.MoveTowards(previousCallFaceWeight, 0, delta / .16f);
                callFaceLayer.SetInputWeight(1, previousCallFaceWeight);
                if (previousCallFaceWeight == 0) RemovePreviousCallFace();
            }
            if (callFaceReleasing && CallFaceLayerWeight == 0) ResetCallFace();
        }

        void RemovePreviousCallFace()
        {
            if (!previousCallFace.IsValid()) return;
            graph.Disconnect(callFaceLayer, 1);
            callFaceLayer.SetInputWeight(1, 0);
            previousCallFace.Destroy();
            previousCallFace = default;
            previousCallFaceWeight = 0;
        }

        void ResetCallFace()
        {
            if (!callFaceLayer.IsValid()) return;
            RemovePreviousCallFace();
            graph.Disconnect(callFaceLayer, 2);
            callFace.Destroy();
            callFace = default;
            callFaceWeight = 0;
            ActiveCallFaceId = null;
            ((AnimationPlayableOutput)graph.GetOutput(0)).SetSourcePlayable(mixer);
            graph.Disconnect(callFaceLayer, 0);
            callFaceLayer.Destroy();
            callFaceLayer = default;
        }

        public void StopCallMotion()
        {
            if (!IsCallMotionPlaying) return;
            FadeCallAction(CallFadeOut);
            ActiveBehaviorAction = "idle";
        }

        void FadeCallAction(float duration)
        {
            if (!action.IsValid()) return;
            float weight = mixer.GetInputWeight(1);
            graph.Disconnect(mixer, 1);
            mixer.SetInputWeight(1, 0);
            if (weight > 0)
            {
                if (fadingCallAction.IsValid()) weight += mixer.GetInputWeight(2);
                RemoveFadingCallAction();
                fadingCallAction = action;
                fadingCallMotionId = ActiveMotionId;
                graph.Connect(fadingCallAction, 0, mixer, 2);
                mixer.SetInputWeight(2, weight);
                callFadeWeight = weight;
                callFadeDuration = duration;
                callFadeElapsed = 0;
            }
            else action.Destroy();
            action = default;
        }

        void RemoveFadingCallAction()
        {
            if (!fadingCallAction.IsValid()) return;
            graph.Disconnect(mixer, 2);
            mixer.SetInputWeight(2, 0);
            fadingCallAction.Destroy();
            fadingCallAction = default;
            fadingCallMotionId = null;
        }

        bool TryStartReaction(int index, bool playVoice) =>
            index >= 0 && index < ReactionCount && TryStartReaction(profile.reactions[index], playVoice);

        bool TryStartReaction(ShowcaseReactionProfile.Reaction selected, bool playVoice, bool callMotion = false)
        {
            if(!IsReady||!isActiveAndEnabled||applicationPaused||
                !callMotion&&(IsReacting||Time.unscaledTime<nextAllowed)||
                playVoice&&externalVoice!=null&&externalVoice.isPlaying||selected?.clip==null)return false;
            if(callMotion && IsCallMotionPlaying) FadeCallAction(CallFadeIn);
            RemoveAction();
            action=AnimationClipPlayable.Create(graph,selected.clip);action.SetSpeed(0);action.SetTime(0);action.SetApplyFootIK(false);action.SetApplyPlayableIK(false);
            graph.Connect(action,0,mixer,1);mixer.SetInputWeight(0,1-mixer.GetInputWeight(2));mixer.SetInputWeight(1,0);
            elapsed=0;holdDuration=selected.clip.length;IsReacting=true;TriggerCount++;
            IsCallMotionPlaying = callMotion;
            ActiveMotionId=selected.sourceMotionId??"";ActiveReactionName=ReactionName(selected);
            if (!IsDialogueTapVoicePlaying) ActiveVoiceId = "";
            if (playVoice && VoiceEnabled && TryPlayReactionVoice())
                holdDuration = Mathf.Max(holdDuration, voice.clip.length + .08f);
            ReactionStarted?.Invoke(ActiveMotionId,ActiveVoiceId);return true;
        }

        bool TryPlayReactionVoice()
        {
            if (profile.voices == null || profile.voices.Length == 0) return false;
            int voiceIndex = nextVoice++ % profile.voices.Length;
            voice.clip = profile.voices[voiceIndex];
            if (voice.clip == null) return false;
            voice.Play();
            ActiveVoiceId = profile.voiceSourceIds != null && voiceIndex < profile.voiceSourceIds.Length
                ? profile.voiceSourceIds[voiceIndex] : voice.clip.name;
            return true;
        }

        void Update()
        {
            if(!IsReady||applicationPaused||IsStoryPerformance)return;
            float delta=Time.unscaledDeltaTime;
            if(float.IsNaN(delta)||float.IsInfinity(delta)||delta<0)delta=0;
            if (dialogueTapPlaying && elapsed >= holdDuration) EndDialogueTapPose();
            AdvanceIdle(delta);
            UpdateCallFace(delta);
            if (((!VoiceEnabled && !dialogueTapVoice) || (externalVoice != null && externalVoice.isPlaying)) &&
                voice.isPlaying) voice.Stop();
            if(IsReacting)
            {
                float actionWeight = 0;
                if (action.IsValid())
                {
                    elapsed += delta;
                    if (IsCallMotionPlaying) elapsed = Mathf.Min(elapsed, Mathf.Max(holdDuration, CallFadeIn));
                    AdvanceClip(action, elapsed);
                    float entrance = IsCallMotionPlaying ? CallFadeIn : FadeIn;
                    actionWeight = Mathf.SmoothStep(0, 1, elapsed / entrance);
                    if (!IsCallMotionPlaying) actionWeight *= 1 - Mathf.SmoothStep(0, 1, (elapsed - holdDuration) / FadeOut);
                }
                float fadingWeight = 0;
                if (fadingCallAction.IsValid())
                {
                    callFadeElapsed += delta;
                    if (callFadeElapsed >= callFadeDuration) RemoveFadingCallAction();
                    else
                    {
                        AdvanceClip(fadingCallAction, fadingCallAction.GetTime() + delta);
                        fadingWeight = callFadeWeight * (1 - Mathf.SmoothStep(0, 1, callFadeElapsed / callFadeDuration));
                    }
                }
                if ((!action.IsValid() || (!IsCallMotionPlaying && elapsed >= holdDuration + FadeOut)) &&
                    !fadingCallAction.IsValid())
                {
                    StopReaction(false, preserveCallLipSync: IsCallMotionPlaying);
                    return;
                }
                fadingWeight = Mathf.Min(fadingWeight, 1 - actionWeight);
                mixer.SetInputWeight(0, 1 - actionWeight - fadingWeight);
                mixer.SetInputWeight(1, actionWeight);
                mixer.SetInputWeight(2, fadingWeight);
            }
            EvaluateAuthoredPose();
        }

        static void AdvanceClip(AnimationClipPlayable playable, double time) =>
            playable.SetTime(Math.Min(time, LastClipSample(playable.GetAnimationClip())));

        static double LastClipSample(AnimationClip clip) => Math.Max(0, clip.length - .00001);

        float HeldWeight(AnimationClipPlayable playable, float weight, StoryClip timing)
        {
            if (weight <= 0 || !playable.IsValid()) return 0;
            double length = playable.GetAnimationClip().length;
            double duration = length;
            double time = playable.GetTime();
            if (IsStoryPerformance)
            {
                duration = timing.Loop ? timing.Duration : Math.Min(timing.Duration, (length - timing.Offset) / timing.Speed);
                time = StoryTime - timing.Start;
            }
            double blend = Math.Min(.42, duration * .25);
            return blend <= 0 ? weight : weight * Mathf.SmoothStep(0, 1, (float)((time - duration + blend) / blend));
        }

        internal void RestoreUnfilteredPose() => poseTracking?.RestoreAuthored();

        static float CallFaceWeight(AnimationClipPlayable playable, float weight)
        {
            if (!playable.IsValid() || weight <= 0) return 0;
            var clip = playable.GetAnimationClip();
            double time = playable.GetTime();
            if (time >= LastClipSample(clip)) return 0;
            float release = Mathf.Min(CallFadeOut, clip.length * .4f);
            return weight * Mathf.SmoothStep(0, 1, (clip.length - (float)time) / release);
        }

        void RemoveAction()
        {
            if (!action.IsValid()) return;
            graph.Disconnect(mixer, 1);
            mixer.SetInputWeight(1, 0);
            action.Destroy();
            action = default;
        }

        void AdvanceIdle(float delta)
        {
            if (!idle.IsValid()) return;
            double length=profile.idle.length;
            float speed=profile.idlePlaybackSpeed;
            if(length<=.000001||float.IsNaN(speed)||float.IsInfinity(speed)||speed<=0)return;
            idleTime+=(double)delta*speed;
            if(profile.idleLoop)
            {
                double cycles=Math.Floor(idleTime/length);
                if(cycles>0)
                {
                    idleTime-=cycles*length;
                    IdleCycleCount=(int)Math.Min(int.MaxValue,IdleCycleCount+cycles);
                }
            }
            else idleTime=Math.Min(idleTime,length);
            // The graph is manual and both playables have speed zero. Time advances exactly once.
            idle.SetTime(idleTime);
        }

        void EvaluateAuthoredPose(bool smoothTracking = true)
        {
            if(!graph.IsValid())return;
            SecondaryMotion?.RestoreAuthoredPose();OriginalPhysics?.RestoreAuthoredPose();
            poseTracking.RestoreAuthored();
            AuthoredPoseEvaluating?.Invoke();
            FaceDetails?.RestoreMotionPose();
            Emotions?.Restore();
            FaceDetails?.RestoreCallMotionFace();
            heldPoseIdle?.Restore();
            graph.Evaluate(0);
            float actionWeight = mixer.GetInputWeight(1);
            float fadingWeight = mixer.GetInputWeight(2);
            float heldWeight = IsStoryPerformance || IsCallMotionPlaying
                ? HeldWeight(action, actionWeight, storyBodyTiming) +
                  HeldWeight(fadingCallAction, fadingWeight, previousStoryBodyTiming)
                : 0;
            StoryBodyGestureWeight = IsStoryPerformance ? Mathf.Clamp01(actionWeight + fadingWeight - heldWeight) : 0;
            HeldPoseIdleWeight = heldPoseIdle != null ? heldWeight : 0;
            heldPoseIdle?.Apply(idleTime, HeldPoseIdleWeight);
            float actionFaceWeight = IsCallMotionPlaying ? CallFaceWeight(action, actionWeight) : actionWeight;
            float fadingFaceWeight = CallFaceWeight(fadingCallAction, fadingWeight);
            float releasedBodyFaceWeight = actionWeight + fadingWeight - actionFaceWeight - fadingFaceWeight;
            FaceDetails?.ApplyCallMotionFace(releasedBodyFaceWeight * (1 - CallFaceLayerWeight));
            FaceDecals?.Evaluate(ActiveMotionId, action.IsValid() ? (float)action.GetTime() : 0,
                actionFaceWeight, fadingCallMotionId,
                fadingCallAction.IsValid() ? (float)fadingCallAction.GetTime() : 0, fadingFaceWeight);
            PoseEvaluatedFrame=Time.frameCount;
            OriginalPhysics?.MarkAuthoredPoseEvaluated();
            Emotions?.Apply();
            AuthoredPoseEvaluated?.Invoke();
            poseTracking.Apply(Time.frameCount, Time.unscaledDeltaTime, smoothTracking);
        }

        public void StopReaction(bool resetSecondaryMotion = true, bool preserveCallLipSync = false)
        {
            dialogueTapPlaying = false;
            dialogueTapVoice = false;
            if(voice!=null)voice.Stop();
            bool wasReacting=IsReacting, wasCallMotion=IsCallMotionPlaying;
            IsReacting=false;elapsed=0;nextAllowed=Time.unscaledTime+Cooldown;
            IsCallMotionPlaying = false;
            ActiveMotionId=ActiveVoiceId=ActiveReactionName="";
            ActiveBehaviorAction = "idle";
            if(graph.IsValid())
            {
                if (!preserveCallLipSync) ResetCallFace();
                if (wasCallMotion) RemoveAction();
                RemoveFadingCallAction();
                mixer.SetInputWeight(0,1);mixer.SetInputWeight(1,0);EvaluateAuthoredPose();
            }
            if (!preserveCallLipSync) FaceDetails?.ResetLiveLayers();
            // This is also a reset notification when no interaction was active.
            if(IsReady||wasReacting)ReactionStopped?.Invoke();
            if(resetSecondaryMotion){SecondaryMotion?.ResetToCurrentPose();OriginalPhysics?.ResetToCurrentPose();}
        }

        public void ReapplyAuthoredPose()
        {
            if(!graph.IsValid())return;
            EvaluateAuthoredPose(smoothTracking: false);
            SecondaryMotion?.ResetToCurrentPose();OriginalPhysics?.ResetToCurrentPose();
        }

        void OnEnable()
        {
            if(!IsReady||!graph.IsValid())return;
            graph.Play();ReapplyAuthoredPose();
        }
        void OnDisable()
        {
            EndStoryPerformance();
            StopReaction();if(graph.IsValid())graph.Stop();PoseEvaluatedFrame=-1;
        }
        void OnApplicationPause(bool paused)
        {
            applicationPaused=paused;
            if (IsStoryPerformance) return;
            if(paused)StopReaction();else if(IsReady)ReapplyAuthoredPose();
        }
        void OnDestroy()
        {
            IsReady=false;if(graph.IsValid())graph.Destroy();if(hitMesh!=null)Destroy(hitMesh);
        }
    }
}
