using System;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

namespace Campus.Showcase
{
    public sealed partial class ShowcaseReactionPlayer
    {
        struct StoryClip
        {
            public double Start, Offset, Duration, Transition, Speed;
            public bool Loop, ReturnToIdle;

            public float Weight(double time, bool fadeOut)
            {
                if (time < Start) return 0;
                double elapsed = time - Start;
                if (fadeOut && elapsed >= Duration) return 0;
                if (Transition <= 0) return 1;
                float enter = Mathf.SmoothStep(0, 1, (float)(elapsed / Transition));
                float exit = fadeOut ? Mathf.SmoothStep(0, 1, (float)((Duration - elapsed) / Transition)) : 1;
                return enter * exit;
            }

            public void Sample(AnimationClipPlayable playable, double time)
            {
                double length = playable.GetAnimationClip().length;
                double elapsed = Math.Clamp(time - Start, 0, Duration);
                double position = Offset + elapsed * Speed;
                if (Loop && length > 0)
                {
                    // At a loop boundary, hold the frame before the wrap.
                    if (elapsed == Duration) position = Math.Max(0, position - .00001);
                    position %= length;
                }
                AdvanceClip(playable, position);
            }
        }

        AnimationLayerMixerPlayable storyLayer;
        AnimationMixerPlayable storyFaceMixer;
        AnimationClipPlayable storyFace, previousStoryFace;
        AudioSource storyVoice;
        internal bool StoryVoiceIsStreaming { get; private set; }
        StoryClip storyBodyTiming, previousStoryBodyTiming, storyFaceTiming, previousStoryFaceTiming;
        float storyPreviousWeight, storyPreviousFaceWeight;
        internal bool IsStoryPerformance { get; private set; }
        internal double StoryTime { get; private set; }
        public string StoryFaceId { get; private set; }
        internal bool IsStoryPaused { get; set; }
        internal float StoryBodyGestureWeight { get; private set; }
        internal void SetStoryVoice(AudioSource source, bool streaming = false)
        {
            storyVoice = source;
            StoryVoiceIsStreaming = streaming;
        }

        internal bool BeginStoryPerformance()
        {
            if (!IsReady || !isActiveAndEnabled || applicationPaused) return false;
            if (IsStoryPerformance) EndStoryPerformance();
            StopReaction(false);
            RemoveAction();
            Emotions?.ResetExpression();

            storyLayer = AnimationLayerMixerPlayable.Create(graph, 2);
            storyFaceMixer = AnimationMixerPlayable.Create(graph, 2);
            graph.Connect(mixer, 0, storyLayer, 0);
            graph.Connect(storyFaceMixer, 0, storyLayer, 1);
            storyLayer.SetInputWeight(0, 1);
            storyLayer.SetInputWeight(1, 0);
            ((AnimationPlayableOutput)graph.GetOutput(0)).SetSourcePlayable(storyLayer);
            IsStoryPerformance = true;
            IsStoryPaused = false;
            StoryTime = 0;
            return true;
        }

        internal bool PlayStoryClip(AnimationClip clip, string sourceId, bool facial, double start,
                                    double offset, double duration, double transition, bool loop, double speed,
                                    bool returnToIdle = false, bool restart = false)
        {
            if (!IsStoryPerformance || clip == null || clip.length <= 0) return false;
            if (!restart && !facial && IsCurrentStoryBodyClip(clip, sourceId, offset, loop, speed, returnToIdle))
                return true;

            var timing = new StoryClip
            {
                Start = start,
                Offset = offset,
                Duration = duration > 0 ? duration : clip.length / speed,
                Transition = Math.Max(transition, 0),
                Speed = speed,
                Loop = loop,
                ReturnToIdle = returnToIdle
            };
            timing.Transition = Math.Min(timing.Transition, timing.Duration * .5);
            var playable = AnimationClipPlayable.Create(graph, clip);
            playable.SetSpeed(0);
            playable.SetApplyFootIK(false);
            playable.SetApplyPlayableIK(false);
            if (facial)
            {
                RemoveStoryFace(1, ref previousStoryFace);
                if (storyFace.IsValid() && timing.Transition > 0)
                {
                    previousStoryFaceTiming = storyFaceTiming;
                    storyPreviousFaceWeight = storyFaceTiming.Weight(start, true);
                    graph.Disconnect(storyFaceMixer, 0);
                    previousStoryFace = storyFace;
                    graph.Connect(previousStoryFace, 0, storyFaceMixer, 1);
                }
                else RemoveStoryFace(0, ref storyFace);
                storyFace = playable;
                storyFaceTiming = timing;
                StoryFaceId = sourceId;
                graph.Connect(storyFace, 0, storyFaceMixer, 0);
            }
            else
            {
                RemoveFadingCallAction();
                if (action.IsValid() && timing.Transition > 0)
                {
                    previousStoryBodyTiming = storyBodyTiming;
                    storyPreviousWeight = mixer.GetInputWeight(1);
                    FadeCallAction((float)timing.Transition);
                }
                else RemoveAction();
                action = playable;
                storyBodyTiming = timing;
                ActiveMotionId = sourceId;
                ActiveBehaviorAction = sourceId;
                graph.Connect(action, 0, mixer, 1);
            }
            return true;
        }

        internal bool IsCurrentStoryBodyClip(AnimationClip clip, string sourceId, double offset, bool loop,
            double speed, bool returnToIdle) =>
            action.IsValid() && action.GetAnimationClip() == clip && ActiveMotionId == sourceId &&
            storyBodyTiming.Offset == offset && storyBodyTiming.Loop == loop && storyBodyTiming.Speed == speed &&
            storyBodyTiming.ReturnToIdle == returnToIdle;

        internal void SampleStoryPerformance(double time, bool smoothTracking = true)
        {
            if (!IsStoryPerformance) return;
            AdvanceIdle((float)Math.Max(0, time - StoryTime));
            StoryTime = time;
            float bodyWeight = 0;
            if (action.IsValid())
            {
                storyBodyTiming.Sample(action, time);
                bodyWeight = storyBodyTiming.Weight(time, storyBodyTiming.ReturnToIdle);
                if (storyBodyTiming.ReturnToIdle && time >= storyBodyTiming.Start + storyBodyTiming.Duration)
                    ReturnStoryBodyToIdle();
            }
            float previousWeight = 0;
            if (fadingCallAction.IsValid())
            {
                double transitionTime = time - storyBodyTiming.Start;
                if (transitionTime >= storyBodyTiming.Transition) RemoveFadingCallAction();
                else
                {
                    previousStoryBodyTiming.Sample(fadingCallAction, time);
                    previousWeight = Mathf.Min(1 - bodyWeight, storyPreviousWeight *
                        (1 - Mathf.SmoothStep(0, 1, (float)(transitionTime / storyBodyTiming.Transition))));
                }
            }
            mixer.SetInputWeight(0, 1 - bodyWeight - previousWeight);
            mixer.SetInputWeight(1, bodyWeight);
            mixer.SetInputWeight(2, previousWeight);

            SampleStoryFace(time);
            EvaluateAuthoredPose(smoothTracking);
        }

        internal void SampleWaitingStoryPose(float delta)
        {
            if (!IsStoryPerformance || IsStoryPaused || applicationPaused || delta <= 0) return;
            AdvanceIdle(delta);
            // Between turns only the body keeps time. Upcoming events still use the script clock.
            if (action.IsValid()) storyBodyTiming.Start -= delta;
            if (fadingCallAction.IsValid()) previousStoryBodyTiming.Start -= delta;
            if (dialogueTapPlaying)
            {
                // Advance the tap cue while keeping the encounter's script clock stopped.
                storyFaceTiming.Start -= delta;
                if (previousStoryFace.IsValid()) previousStoryFaceTiming.Start -= delta;
            }
            SampleStoryPerformance(StoryTime);
            if (!action.IsValid() && !storyFace.IsValid()) dialogueTapPlaying = false;
        }

        internal void FadeStoryBodyToIdle()
        {
            if (!action.IsValid()) return;
            double remaining = storyBodyTiming.Start + storyBodyTiming.Duration - StoryTime;
            storyBodyTiming.Duration = StoryTime - storyBodyTiming.Start +
                Math.Min(storyBodyTiming.Transition, Math.Max(0, remaining));
            storyBodyTiming.ReturnToIdle = true;
        }

        void SampleStoryFace(double time)
        {
            float current = 0, previous = 0;
            if (storyFace.IsValid())
            {
                storyFaceTiming.Sample(storyFace, time);
                current = storyFaceTiming.Weight(time, true);
                if (time >= storyFaceTiming.Start + storyFaceTiming.Duration)
                {
                    RemoveStoryFace(0, ref storyFace);
                    StoryFaceId = "";
                }
            }
            if (previousStoryFace.IsValid())
            {
                double elapsed = time - storyFaceTiming.Start;
                if (elapsed >= storyFaceTiming.Transition) RemoveStoryFace(1, ref previousStoryFace);
                else
                {
                    previousStoryFaceTiming.Sample(previousStoryFace, time);
                    float fade = Mathf.SmoothStep(0, 1, (float)(elapsed / storyFaceTiming.Transition));
                    previous = Mathf.Min(1 - current, storyPreviousFaceWeight * (1 - fade));
                }
            }
            float total = current + previous;
            storyLayer.SetInputWeight(1, total);
            storyFaceMixer.SetInputWeight(0, total > 0 ? current / total : 0);
            storyFaceMixer.SetInputWeight(1, total > 0 ? previous / total : 0);
        }

        void RemoveStoryFace(int input, ref AnimationClipPlayable face)
        {
            if (!face.IsValid()) return;
            storyFaceMixer.SetInputWeight(input, 0);
            graph.Disconnect(storyFaceMixer, input);
            face.Destroy();
            face = default;
        }

        void ClearStoryFace()
        {
            storyLayer.SetInputWeight(1, 0);
            RemoveStoryFace(0, ref storyFace);
            RemoveStoryFace(1, ref previousStoryFace);
            StoryFaceId = "";
        }

        internal void ReturnStoryBodyToIdle()
        {
            RemoveAction();
            RemoveFadingCallAction();
            mixer.SetInputWeight(0, 1);
            ActiveMotionId = "";
            ActiveBehaviorAction = "idle";
        }

        internal void CompleteStoryPerformance()
        {
            if (!IsStoryPerformance) return;
            if (!action.IsValid())
            {
                EndStoryPerformance();
                return;
            }
            ClearStoryFace();
            Emotions?.ResetExpression();
            IsStoryPaused = false;
            EvaluateAuthoredPose();
        }

        internal void EndStoryPerformance()
        {
            if (!IsStoryPerformance) return;
            IsStoryPerformance = false;
            IsStoryPaused = false;
            SetStoryVoice(null);
            if (Emotions != null) Emotions.ResetExpression();
            if (!graph.IsValid()) return;
            ClearStoryFace();
            RemoveAction();
            RemoveFadingCallAction();
            ((AnimationPlayableOutput)graph.GetOutput(0)).SetSourcePlayable(mixer);
            graph.Disconnect(storyLayer, 0);
            graph.Disconnect(storyLayer, 1);
            storyFaceMixer.Destroy();
            storyLayer.Destroy();
            StopReaction();
        }
    }
}
