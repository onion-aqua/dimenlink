using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Named facial controls for external avatars whose shape layout differs from Campus models.</summary>
    [DefaultExecutionOrder(-100)]
    public sealed class ExternalAvatarFacePlayer : MonoBehaviour
    {
        public bool IsReady { get; private set; }
        public int BlinkCount { get; private set; }
        public float BlinkWeight { get; private set; }
        public float SpeechWeight { get; private set; }
        public int MirroredShapeCount { get; private set; }

        sealed class Face
        {
            public SkinnedMeshRenderer source;
            public SkinnedMeshRenderer[] outlines;
            public float[] authored;
            public int blink, mouth;
            public int[] mouthShapes;
        }

        ShowcaseReactionPlayer owner;
        Face[] faces = Array.Empty<Face>();
        Renderer[] surfaces = Array.Empty<Renderer>();
        Transform head, leftEye, rightEye;
        Quaternion initialHeadInRoot;
        readonly float[] audioSamples = new float[256];
        MaterialPropertyBlock properties;
        float nextBlink, blinkElapsed = -1;
        int lastFrame = -1;
        bool callLayers;
        CallSpeechPose callSpeech;

        internal void EnableCallLayers() => callLayers = true;

        internal void SetPlaybackLevel(float level) => callSpeech.SetPlaybackLevel(level, Time.unscaledTime);

        public void Initialize(ShowcaseReactionPlayer motion)
        {
            if (IsReady || motion == null || !motion.IsReady) return;
            // Unity can construct/deserialize this component on a loading thread during builds.
            // Native Unity objects must be created from the runtime initialization on the main thread.
            if (properties == null) properties = new MaterialPropertyBlock();
            owner = motion;
            var renderers = GetComponentsInChildren<SkinnedMeshRenderer>(true);
            var slots = new List<Face>();
            foreach (var renderer in renderers)
            {
                if (renderer.sharedMesh == null || renderer.sharedMesh.blendShapeCount == 0 ||
                    renderer.name.StartsWith("Outline_", StringComparison.Ordinal)) continue;
                var matching = renderers.Where(r => r.name == "Outline_" + renderer.name &&
                    r.sharedMesh != null && SameShapeNames(renderer.sharedMesh, r.sharedMesh)).ToArray();
                int count = renderer.sharedMesh.blendShapeCount;
                slots.Add(new Face
                {
                    source = renderer, outlines = matching,
                    authored = Enumerable.Range(0, count).Select(renderer.GetBlendShapeWeight).ToArray(),
                    blink = renderer.sharedMesh.GetBlendShapeIndex("Fac_Eye_Close"),
                    mouth = renderer.sharedMesh.GetBlendShapeIndex("Fac_Mth_AaTalk"),
                    mouthShapes = Enumerable.Range(0, count).Where(index =>
                        renderer.sharedMesh.GetBlendShapeName(index).StartsWith("Fac_Mth_", StringComparison.Ordinal)).ToArray()
                });
                MirroredShapeCount += count * matching.Length;
            }
            faces = slots.ToArray();
            head = GetComponentsInChildren<Transform>(true).FirstOrDefault(t => t.name == "Bip001 Head");
            leftEye = GetComponentsInChildren<Transform>(true).FirstOrDefault(t => t.name == "Skn_L_Eye");
            rightEye = GetComponentsInChildren<Transform>(true).FirstOrDefault(t => t.name == "Skn_R_Eye");
            if (head == null || faces.Length == 0) return;
            initialHeadInRoot = Quaternion.Inverse(transform.rotation) * head.rotation;
            surfaces = GetComponentsInChildren<Renderer>(true);
            owner.ReactionStarted += OnReactionStarted;
            owner.ReactionStopped += ResetLiveLayers;
            owner.AuthoredPoseEvaluating += RestoreAuthored;
            owner.AuthoredPoseEvaluated += CaptureAuthored;
            nextBlink = Time.unscaledTime + 2.1f;
            IsReady = true;
        }

        static bool SameShapeNames(Mesh a, Mesh b)
        {
            if (a.blendShapeCount != b.blendShapeCount) return false;
            for (int i = 0; i < a.blendShapeCount; i++)
                if (a.GetBlendShapeName(i) != b.GetBlendShapeName(i)) return false;
            return true;
        }

        // Lazy discovery is independent of object/component creation order. The owner's
        // evaluation events restore and capture the authored layer at the exact graph boundary.
        void Update()
        {
            if (!IsReady)
            {
                var candidate = GetComponent<ShowcaseReactionPlayer>();
                if (candidate != null && candidate.IsReady) Initialize(candidate);
                return;
            }
        }

        void LateUpdate()
        {
            if (!IsReady || owner == null || !owner.isActiveAndEnabled || !owner.IsReady ||
                owner.PoseEvaluatedFrame != Time.frameCount || lastFrame == Time.frameCount) return;
            lastFrame = Time.frameCount;
            if (owner.IsReacting)
            {
                blinkElapsed = -1;
                nextBlink = Time.unscaledTime + 2.1f;
            }
            else if (blinkElapsed < 0 && Time.unscaledTime >= nextBlink) RequestBlink();
            BlinkWeight = 0;
            if (blinkElapsed >= 0)
            {
                blinkElapsed += Time.unscaledDeltaTime;
                const float duration = .18f;
                float phase = Mathf.Clamp01(blinkElapsed / duration);
                // Fast lid closure, short full closure, then a softer opening.
                BlinkWeight = phase < .38f ? Mathf.SmoothStep(0, 1, phase / .38f) :
                    phase < .48f ? 1 : 1 - Mathf.SmoothStep(0, 1, (phase - .48f) / .52f);
                if (blinkElapsed >= duration)
                {
                    blinkElapsed = -1;
                    BlinkWeight = 0;
                    nextBlink = Time.unscaledTime + 3.0f + Mathf.Repeat(BlinkCount * .731f, 1.6f);
                }
            }

            float target = AudioEnergy(owner.ActiveSpeechSource);
            if (callLayers)
            {
                callSpeech.Update(target, Time.unscaledTime, Time.unscaledDeltaTime);
                SpeechWeight = callSpeech.Opening;
            }
            else SpeechWeight = Mathf.Lerp(SpeechWeight, target, 1 - Mathf.Exp(-Time.unscaledDeltaTime * 18));
            foreach (var face in faces)
            {
                if (face.blink >= 0)
                    face.source.SetBlendShapeWeight(face.blink, Mathf.Lerp(face.authored[face.blink], 100, BlinkWeight));
                if (face.mouth >= 0)
                {
                    if (callLayers)
                        foreach (int index in face.mouthShapes)
                            face.source.SetBlendShapeWeight(index, callSpeech.MouthWeight(face.authored[index], index == face.mouth));
                    else if (SpeechWeight > .0001f)
                        face.source.SetBlendShapeWeight(face.mouth, Mathf.Lerp(face.authored[face.mouth], 75, SpeechWeight));
                }
                foreach (var outline in face.outlines)
                    for (int i = 0; i < face.authored.Length; i++) outline.SetBlendShapeWeight(i, face.source.GetBlendShapeWeight(i));
            }
            UpdateHeadAxes();
        }

        public bool RequestBlink()
        {
            if (!IsReady || !isActiveAndEnabled || owner == null || !owner.isActiveAndEnabled ||
                owner.IsReacting || blinkElapsed >= 0) return false;
            if (faces.Any(f => f.blink >= 0 && f.source.GetBlendShapeWeight(f.blink) > 35)) return false;
            blinkElapsed = 0;
            BlinkCount++;
            return true;
        }

        float AudioEnergy(AudioSource audio)
        {
            if (audio == null || !audio.isPlaying || audio.mute || audio.volume <= 0 || AudioListener.pause) return 0;
            audio.GetOutputData(audioSamples, 0);
            float square = 0;
            for (int i = 0; i < audioSamples.Length; i++) square += audioSamples[i] * audioSamples[i];
            return Mathf.Clamp01(Mathf.Sqrt(square / audioSamples.Length) * 18);
        }

        void UpdateHeadAxes()
        {
            Quaternion current = Quaternion.Inverse(transform.rotation) * head.rotation;
            Quaternion delta = current * Quaternion.Inverse(initialHeadInRoot);
            Vector3 right = transform.rotation * (delta * Vector3.right);
            // The imported biped's longitudinal X axis is not its anatomical right axis.
            if (leftEye != null && rightEye != null && (leftEye.position-rightEye.position).sqrMagnitude > 1e-10f)
                right = (leftEye.position-rightEye.position).normalized;
            Vector3 forward = transform.rotation * (delta * Vector3.forward);
            Vector3 up = transform.rotation * (delta * Vector3.up);
            foreach (var surface in surfaces)
            {
                surface.GetPropertyBlock(properties);
                properties.SetVector("_HeadRightWS", right);
                properties.SetVector("_HeadDirection", forward);
                properties.SetVector("_HeadUpDirection", up);
                surface.SetPropertyBlock(properties);
                properties.Clear();
            }
        }

        void RestoreAuthored()
        {
            foreach (var face in faces)
            {
                if (face.source == null) continue;
                for (int i = 0; i < face.authored.Length; i++) face.source.SetBlendShapeWeight(i, face.authored[i]);
                foreach (var outline in face.outlines)
                    if (outline != null)
                        for (int i = 0; i < face.authored.Length; i++) outline.SetBlendShapeWeight(i, face.authored[i]);
            }
        }

        void CaptureAuthored()
        {
            foreach (var face in faces)
            {
                if (face.source == null) continue;
                for (int i = 0; i < face.authored.Length; i++)
                    face.authored[i] = face.source.GetBlendShapeWeight(i);
                // External clips only need to bind the visible renderer. Keep authored
                // expressions mirrored even when this optional live layer is disabled.
                foreach (var outline in face.outlines)
                    if (outline != null)
                        for (int i = 0; i < face.authored.Length; i++)
                            outline.SetBlendShapeWeight(i, face.authored[i]);
            }
        }

        void OnReactionStarted(string motion, string voice)
        {
            blinkElapsed = -1;
            BlinkWeight = 0;
            nextBlink = Time.unscaledTime + 2.1f;
        }

        public void ResetLiveLayers()
        {
            RestoreAuthored();
            callSpeech = default;
            blinkElapsed = -1;
            BlinkWeight = SpeechWeight = 0;
            nextBlink = Time.unscaledTime + 2.1f;
            lastFrame = -1;
        }

        void OnDisable() { ResetLiveLayers(); }
        void OnDestroy()
        {
            if (owner != null)
            {
                owner.ReactionStarted -= OnReactionStarted;
                owner.ReactionStopped -= ResetLiveLayers;
                owner.AuthoredPoseEvaluating -= RestoreAuthored;
                owner.AuthoredPoseEvaluated -= CaptureAuthored;
            }
            IsReady = false;
        }
    }
}
