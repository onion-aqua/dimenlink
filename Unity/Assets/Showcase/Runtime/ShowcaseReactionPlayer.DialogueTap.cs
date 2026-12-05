using System;
using System.Linq;
using Campus.Story;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed partial class ShowcaseReactionPlayer
    {
        internal enum TapRegion { None, Head, LeftShoulder, RightShoulder, LeftHand, RightHand }

        const double TapSequenceWindow = 1.8;
        const string SharedTapMotion = "mot_all_chr_cmmn_";
        Transform tapHead, tapNeck, tapLeftArm, tapRightArm, tapLeftForearm, tapRightForearm;
        Transform tapLeftHand, tapRightHand, tapLeftPalm, tapRightPalm;
        bool tapBonesBound, repeatedTap, mixedTap, dialogueTapPlaying, dialogueTapVoice;
        TapRegion firstTapRegion;
        double tapSequenceStart;

        internal bool IsDialogueTapVoicePlaying => dialogueTapVoice && voice != null && voice.isPlaying;

        internal TapRegion HitDialogueTap(Ray ray, out float distance)
        {
            distance = float.PositiveInfinity;
            if (!IsReady || !isActiveAndEnabled || applicationPaused) return TapRegion.None;
            if (!tapBonesBound) BindTapBones();

            float scale = Mathf.Abs(transform.lossyScale.y);
            TapRegion hit = TapRegion.None;
            float nearest = distance;
            Check(tapHead, tapNeck, -.56f, .094f, TapRegion.Head);
            Check(tapLeftArm, tapLeftForearm, .14f, .075f, TapRegion.LeftShoulder);
            Check(tapRightArm, tapRightForearm, .14f, .075f, TapRegion.RightShoulder);
            Check(tapLeftHand, tapLeftPalm, .77f, .053f, TapRegion.LeftHand);
            Check(tapRightHand, tapRightPalm, .77f, .053f, TapRegion.RightHand);
            distance = nearest;
            return hit;

            void Check(Transform bone, Transform toward, float offset, float radius, TapRegion region)
            {
                if (bone == null) return;
                var center = toward == null ? bone.position : Vector3.LerpUnclamped(bone.position, toward.position, offset);
                var relative = center - ray.origin;
                float depth = Vector3.Dot(ray.direction, relative);
                float extent = radius * scale;
                float separationSquared = relative.sqrMagnitude - depth * depth;
                if (depth < 0 || separationSquared > extent * extent) return;
                float surface = depth - Mathf.Sqrt(extent * extent - separationSquared);
                if (surface >= nearest) return;
                nearest = surface;
                hit = region;
            }
        }

        void BindTapBones()
        {
            tapBonesBound = true;
            var bones = GetComponentsInChildren<Transform>(true);
            Transform Find(string name, HumanBodyBones humanBone) =>
                animator.isHuman ? animator.GetBoneTransform(humanBone) ?? FindByName(name) : FindByName(name);
            Transform FindByName(string name) => Array.Find(bones, bone =>
                bone.name.Equals(name, StringComparison.Ordinal) || bone.name.Equals("Bip001 " + name, StringComparison.Ordinal));

            tapHead = Find("Head", HumanBodyBones.Head);
            tapNeck = Find("Neck", HumanBodyBones.Neck);
            tapLeftArm = Find("LeftArm", HumanBodyBones.LeftUpperArm) ?? FindByName("L UpperArm");
            tapRightArm = Find("RightArm", HumanBodyBones.RightUpperArm) ?? FindByName("R UpperArm");
            tapLeftForearm = Find("LeftForeArm", HumanBodyBones.LeftLowerArm) ?? FindByName("L Forearm");
            tapRightForearm = Find("RightForeArm", HumanBodyBones.RightLowerArm) ?? FindByName("R Forearm");
            tapLeftHand = Find("LeftHand", HumanBodyBones.LeftHand) ?? FindByName("L Hand");
            tapRightHand = Find("RightHand", HumanBodyBones.RightHand) ?? FindByName("R Hand");
            tapLeftPalm = Find("LeftHandMiddle1", HumanBodyBones.LeftMiddleProximal) ?? FindByName("L Finger2");
            tapRightPalm = Find("RightHandMiddle1", HumanBodyBones.RightMiddleProximal) ?? FindByName("R Finger2");
        }

        internal void PlayDialogueTap(TapRegion region, StoryAssetRegistry registry, string characterId,
            string outfitId, bool encounter)
        {
            double now = Time.unscaledTimeAsDouble;
            string response, suffix, expression;
            if (firstTapRegion == TapRegion.None || now - tapSequenceStart >= TapSequenceWindow)
            {
                firstTapRegion = region;
                tapSequenceStart = now;
                repeatedTap = mixedTap = false;
                (response, suffix, expression) = region switch
                {
                    TapRegion.Head => ("head", "odoroku-b-001_in", "surprised"),
                    TapRegion.LeftShoulder or TapRegion.RightShoulder => ("shoulder", "kiduku-001_in", "smile"),
                    _ => ("hand", "ask-c-001_in", "shy")
                };
            }
            else if (mixedTap) return;
            else if (region != firstTapRegion)
            {
                mixedTap = true;
                (response, suffix, expression) = ("mixed", "komaru-b-001_in", "worried");
            }
            else if (!repeatedTap)
            {
                repeatedTap = true;
                (response, suffix, expression) = ("repeat", "yes-001_in", "amused");
            }
            else return;

            var cue = Array.Find(profile.dialogueTaps, item => item.response == response);
            string source = cue?.motionId ?? SharedTapMotion + suffix;
            AnimationClip Resolve(string type) =>
                registry != null && registry.TryResolve(type, source, null, characterId, outfitId, out var asset, out _)
                    ? asset.Asset as AnimationClip : null;
            var body = cue?.body ?? Resolve("body_motion") ??
                profile.CallReactions.FirstOrDefault(clip => clip.sourceMotionId == source)?.clip;
            if (body == null) return;
            var face = cue?.face ?? Resolve("face_motion");
            var speech = cue?.voice;
            if (externalVoice != null && externalVoice.isPlaying || storyVoice != null && storyVoice.isPlaying)
                speech = null;
            float duration = Mathf.Max(body.length, face != null ? face.length : 0, speech != null ? speech.length + .08f : 0);
            if (encounter)
            {
                if (!IsStoryPerformance && !BeginStoryPerformance()) return;
                if (!PlayStoryClip(body, source, false, StoryTime, 0, duration, .18, false, 1,
                        returnToIdle: true, restart: true)) return;
                if (face != null) PlayStoryClip(face, source, true, StoryTime, 0, duration, .18, false, 1);
                else ClearStoryFace();
            }
            else
            {
                if (!TryPlayCallMotion(body, source, restart: true)) return;
                holdDuration = duration;
                if (face != null)
                {
                    Emotions?.ReleaseCallExpression();
                    TryPlayCallFace(face, source, restart: true);
                }
                else
                {
                    ReleaseCallFace();
                    Emotions?.TryPlay(expression, forCall: true);
                }
            }
            dialogueTapPlaying = true;
            StopDialogueTapVoice();
            if (speech != null)
            {
                voice.clip = speech;
                voice.Play();
                dialogueTapVoice = true;
                ActiveVoiceId = speech.name;
            }
            Debug.Log($"DIALOGUE_TAP mode={(encounter ? "encounter" : "video")} actor={characterId} region={region} " +
                $"response={response} body={source} face={face?.name ?? "none"} voice={speech?.name ?? "none"}");
        }

        internal void StopDialogueTap()
        {
            firstTapRegion = TapRegion.None;
            StopDialogueTapVoice();
            EndDialogueTapPose();
        }

        void StopDialogueTapVoice()
        {
            if (!dialogueTapVoice) return;
            voice.Stop();
            dialogueTapVoice = false;
            ActiveVoiceId = "";
        }

        void EndDialogueTapPose()
        {
            if (!dialogueTapPlaying) return;
            dialogueTapPlaying = false;
            if (IsStoryPerformance)
            {
                ReturnStoryBodyToIdle();
                ClearStoryFace();
                EvaluateAuthoredPose();
            }
            else
            {
                StopCallMotion();
                ReleaseCallFace();
                Emotions?.ReleaseCallExpression();
            }
        }
    }
}
