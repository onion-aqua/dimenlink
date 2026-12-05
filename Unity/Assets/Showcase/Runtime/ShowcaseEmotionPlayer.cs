using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed class ShowcaseEmotionPlayer : MonoBehaviour
    {
        enum Preview { Neutral, Smile, Happy, Amused, Sad, Angry, Surprised, Shy, Worried, Starry, HeartEyes, Panicked, Gleaming, Watery, WateryLive, Crying }
        const string Panicked = "panicked";
        internal const string Crying = "crying";
        const int CryingIndex = (int)Preview.Crying;

        readonly struct Shape
        {
            public readonly string name;
            public readonly float strength;

            public Shape(string name, float strength)
            {
                this.name = name;
                this.strength = strength;
            }
        }

        sealed class Preset
        {
            public readonly string id;
            public readonly string name;
            public readonly string description;
            public readonly float hold;
            public readonly Vector3 headAngles;
            public readonly Shape[] shapes;
            public readonly bool hasEyePose;
            public bool callOnly;

            public Preset(string id, string name, string description, float hold, Vector3 headAngles, params Shape[] shapes)
            {
                this.id = id;
                this.name = name;
                this.description = description;
                this.hold = hold;
                this.headAngles = headAngles;
                this.shapes = shapes;
                hasEyePose = shapes.Any(shape => shape.name.StartsWith("b_eye.", StringComparison.Ordinal));
            }
        }

        sealed class Binding
        {
            public SkinnedMeshRenderer renderer;
            public int index;
            public bool nativeMouth;
            public bool nativeEye;
            public bool nativeExpression;
            public bool applied;
            public float authored;
            public float[] strengths;
        }

        static readonly Preset[] Presets =
        {
            new Preset("neutral", "自然", "恢复默认表情。", 0, Vector3.zero),
            new Preset("smile", "微笑", "轻扬嘴角，适合温和或礼貌的回应。", float.PositiveInfinity, Vector3.zero,
                Mouth(2, 35), new Shape("Fac_Mth_Up", 35)),
            new Preset("happy", "开心", "眼睛带笑，露出明显的笑容。", 1.2f, new Vector3(-4, 0, -4),
                Eye(2, 48), Mouth(3, 67), new Shape("Fac_Eye_LowlidUp", 42), new Shape("Fac_Mth_Laugh1", 65)),
            new Preset("amused", "忍俊不禁", "眯眼笑出声，适合被逗乐时。", 1.15f, new Vector3(-3, 3, 5),
                Eye(2, 88), Mouth(4, 78), new Shape("Fac_Eye_Close", 64), new Shape("Fac_Mth_Laugh1", 84)),
            new Preset("sad", "难过", "眉眼低垂，嘴角向下。", 1.65f, new Vector3(9, -4, 3),
                Eye(7, 58), Mouth(5, 76), new Shape("Fac_Eye_Sad", 66), new Shape("Fac_Mth_Down", 66),
                new Shape("Fac_Ebr_L_Sad", 62), new Shape("Fac_Ebr_R_Sad", 62)),
            new Preset("angry", "生气", "压低眉眼，神情严肃。", 1.25f, new Vector3(6, 0, -3),
                Eye(6, 68), Mouth(5, 90), new Shape("Fac_Eye_Angry", 78), new Shape("Fac_Mth_Down", 75),
                new Shape("Fac_Ebr_L_Angry", 85), new Shape("Fac_Ebr_R_Angry", 85)),
            new Preset("surprised", "惊讶", "睁大眼睛，嘴巴微张。", .75f, new Vector3(-10, 0, 0),
                Eye(8, 85), Mouth(7, 82), new Shape("Fac_Eye_L_Open", 66), new Shape("Fac_Eye_R_Open", 66),
                new Shape("Fac_Mth_UuOo", 75), new Shape("Fac_Ebr_L_Up", 60), new Shape("Fac_Ebr_R_Up", 60)),
            new Preset("shy", "害羞", "眼睑稍收，露出含蓄的微笑。", 1.55f, new Vector3(7, -13, -6),
                Eye(7, 34), Mouth(2, 57), new Shape("Fac_Eye_HalfClose", 38), new Shape("Fac_Mth_Up", 58)),
            new Preset("worried", "担忧", "眼神不安，眉眼和嘴角略向下。", 1.45f, new Vector3(3, 6, 8),
                Eye(8, 35), Mouth(5, 52), new Shape("Fac_Eye_Sad", 38), new Shape("Fac_Mth_Down", 42),
                new Shape("Fac_Ebr_L_Sad", 42), new Shape("Fac_Ebr_R_Sad", 42)),
            new Preset(ShowcaseCallEyeEffects.Starry, "金色星星眼", "惊喜到眼睛发亮、为好消息欢呼，或对方明确要求星星眼时使用。可配合庆祝小花。",
                1.8f, new Vector3(-5, 0, -4), new Shape("b_brow.brow_004", 78), Eye(8, 24), Mouth(17, 80)) { callOnly = true },
            new Preset(ShowcaseCallEyeEffects.HeartEyes, "粉色心形眼", "对喜爱的东西心动、被亲昵夸奖而雀跃，或对方明确要求心形眼时使用。",
                1.6f, new Vector3(2, -4, 5), new Shape("b_brow.brow_004", 78), Eye(8, 18), Mouth(2, 75)) { callOnly = true },
            new Preset(Panicked, "惊慌黑脸", "突发坏消息或出了大岔子，吓得脸色发暗、冒汗时使用。",
                1.65f, new Vector3(7, 3, -8), new Shape("b_brow.brow_004", 82), Eye(2, 78), Mouth(33, 66)) { callOnly = true },
            new Preset(ShowcaseCallEyeEffects.Gleaming, "瞳孔闪光", "眼里闪过亮光，适合期待、集中注意或突然起了干劲。",
                1.2f, new Vector3(-4, 0, 4), Eye(8, 30), Mouth(3, 58)) { callOnly = true },
            new Preset(ShowcaseCallEyeEffects.Watery, "泪光眼", "眼眶泛起泪光，适合感动、委屈或强忍着眼泪。",
                1.65f, new Vector3(5, -3, 4), Eye(7, 40), Mouth(5, 61), new Shape("Fac_Ebr_L_Sad", 58),
                new Shape("Fac_Ebr_R_Sad", 58)) { callOnly = true },
            new Preset(ShowcaseCallEyeEffects.WateryLive, "闪动泪光眼", "眼里的泪光明显晃动，适合情绪一下涌上来，可配合眼泪效果。",
                1.65f, new Vector3(2, 3, -4), Eye(8, 28), Mouth(5, 74), new Shape("Fac_Ebr_L_Sad", 65),
                new Shape("Fac_Ebr_R_Sad", 65)) { callOnly = true },
            // Open-eyed pose from mot_all_chr_cmmn_cry-001_lp_f.
            new Preset(Crying, "哭泣", "眉头内侧抬起，眼睑收紧，嘴角下垂。难过或委屈到哭出来时使用，可同时选眼泪滑落。",
                1.65f, new Vector3(9, -3, 3), new Shape("b_brow.brow_005", 80), new Shape("b_brow.brow_014", 57.32f),
                new Shape("b_brow.brow_102", 100), Eye(6, 65.95f), Mouth(6, 100)) { callOnly = true }
        };

        static Shape Eye(int index, float strength) => new Shape($"b_eye.eye_{index:000}", strength);
        static Shape Mouth(int index, float strength) => new Shape($"b_mouth.mouth_{index:000}", strength);

        // Mouth shapes follow the preset order above.
        static readonly int[] KotoneCallMouthShapes = { 6, 2, 3, 4, 5, 29, 7, 102, 33, 17, 2, 33, 3, 5, 5, 6 };

        [SerializeField] Preview preview = Preview.Happy;
        readonly float[] weights = new float[Presets.Length];
        readonly float[] storyPreviousWeights = new float[Presets.Length];
        Binding[] bindings = Array.Empty<Binding>();
        int[] callMouthTargets;
        ShowcaseReactionPlayer motion;
        ShowcaseCallEyeEffects callEyes;
        Transform head;
        Quaternion authoredHeadRotation;
        int selected, evaluatedFrame = -1;
        float started, ends, callPeak;
        float storyAttack, storyRelease, storyPeak;
        bool applied, movedHead, callExpression;

        float ExpressionTime => motion != null && motion.IsStoryPerformance ? (float)motion.StoryTime : Time.unscaledTime;
        public string Expression => ExpressionTime < ends ? Presets[selected].id : "neutral";

        public static IEnumerable<(string id, string name, string description)> GetPlayableExpressions(GameObject model,
            string callCharacter = null, string outfitId = null)
        {
            var meshes = model.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Select(renderer => renderer.sharedMesh).Where(mesh => mesh != null).Distinct().ToArray();
            var eyeVariants = callCharacter == null ? null :
                new HashSet<string>(ShowcaseCallEyeEffects.GetPlayableVariants(callCharacter, model));
            return Presets.Where(preset => preset.callOnly == (callCharacter != null) &&
                    (!preset.callOnly || (preset.id == Panicked ? ShowcaseFaceDecals.SupportsCallPanic(outfitId) :
                        preset.id == Crying || eyeVariants.Contains(preset.id))) &&
                    (preset.id == "neutral" || preset.shapes.Any(shape =>
                        meshes.Any(mesh => mesh.GetBlendShapeIndex(shape.name) >= 0))))
                .Select(preset => (preset.id, preset.name, preset.description));
        }

        public void Initialize(ShowcaseReactionPlayer owner)
        {
            motion = owner;
            head = GetComponentsInChildren<Transform>(true)
                .FirstOrDefault(bone => bone.name == "Head" || bone.name == "Bip001 Head");
            var slots = new List<Binding>();
            foreach (var renderer in GetComponentsInChildren<SkinnedMeshRenderer>(true))
            {
                var mesh = renderer.sharedMesh;
                if (mesh == null) continue;
                var shapes = new Dictionary<int, float[]>();
                for (int preset = 1; preset < Presets.Length; preset++)
                {
                    foreach (var shape in Presets[preset].shapes)
                    {
                        int index = mesh.GetBlendShapeIndex(shape.name);
                        if (index < 0) continue;
                        if (!shapes.TryGetValue(index, out var strengths))
                            shapes.Add(index, strengths = new float[Presets.Length]);
                        strengths[preset] = shape.strength;
                    }
                }
                for (int index = 0; index < mesh.blendShapeCount; index++)
                {
                    string name = mesh.GetBlendShapeName(index);
                    bool nativeMouth = name.StartsWith("b_mouth.", StringComparison.Ordinal);
                    bool nativeEye = name.StartsWith("b_eye.", StringComparison.Ordinal);
                    bool nativeExpression = nativeMouth || name.StartsWith("b_brow.", StringComparison.Ordinal) ||
                        nativeEye;
                    if (!shapes.TryGetValue(index, out var strengths) && !nativeExpression) continue;
                    slots.Add(new Binding { renderer = renderer, index = index, strengths = strengths,
                        nativeMouth = nativeMouth, nativeEye = nativeEye, nativeExpression = nativeExpression });
                }
            }
            bindings = slots.ToArray();
        }

        internal bool EnableKotoneCallMouth(Mesh face)
        {
            var targets = KotoneCallMouthShapes.Select(shape => face.GetBlendShapeIndex(Mouth(shape, 0).name)).ToArray();
            if (Array.Exists(targets, index => index < 0)) return false;
            Restore();
            callMouthTargets = targets;
            return true;
        }

        internal void BindCallEyes(ShowcaseCallEyeEffects eyes) => callEyes = eyes;

        internal void BlendCallMouth(float[] pose, int[] mouth, int idleShape)
        {
            float total = 0;
            for (int preset = 1; preset < weights.Length; preset++) total += weights[preset];
            float scale = 1f / Mathf.Max(1, total);
            float baseWeight = 1 - Mathf.Clamp01(total);

            // Replace the idle mouth while retaining the authored mouth of a playing gesture.
            float idleMouth = pose[idleShape] * (1 - motion.CallFaceLayerWeight);
            pose[idleShape] -= idleMouth;
            pose[callMouthTargets[0]] += idleMouth;
            foreach (int index in mouth) pose[index] *= baseWeight;
            for (int preset = 1; preset < weights.Length; preset++)
                pose[callMouthTargets[preset]] += 100f * weights[preset] * scale;
        }

        public bool TryPlay(string expression, bool forCall = false)
        {
            int index = FindPlayablePreset(expression, forCall);
            if (index < 0) return false;

            if (forCall && callExpression && selected == index && Time.unscaledTime < ends)
                return true;
            selected = index;
            started = ExpressionTime;
            ends = forCall && index != 0 ? float.PositiveInfinity : started + Presets[index].hold;
            callExpression = forCall;
            callPeak = index == (int)Preview.Smile ? .92f : 1f;
            return true;
        }

        internal bool TryPlayStory(string expression, double start, double duration,
            float? strength = null, float? fadeInSeconds = null, float? fadeOutSeconds = null)
        {
            int index = FindPlayablePreset(expression, forCall: false);
            if (index < 0) return false;

            float cueStart = (float)start;
            SampleStoryWeights(cueStart);
            float hold = duration > 0 ? (float)duration : Presets[index].hold;
            float peak = strength.HasValue ? Mathf.Clamp01(strength.Value)
                : index == (int)Preview.Smile ? .86f : .94f;
            if (selected == index && cueStart < ends && Mathf.Approximately(peak, storyPeak))
            {
                ends = Mathf.Max(ends, cueStart + hold);
                return true;
            }
            Array.Copy(weights, storyPreviousWeights, weights.Length);
            selected = index;
            started = cueStart;
            ends = cueStart + hold;
            storyAttack = fadeInSeconds.HasValue ? Mathf.Clamp(fadeInSeconds.Value, .08f, .75f)
                : Mathf.Clamp(hold * .2f, .10f, .22f);
            storyRelease = fadeOutSeconds.HasValue ? Mathf.Clamp(fadeOutSeconds.Value, .16f, 1.5f) : .32f;
            storyPeak = peak;
            callExpression = false;
            return true;
        }

        int FindPlayablePreset(string expression, bool forCall)
        {
            int index = Array.FindIndex(Presets, preset => preset.id == expression);
            if (index < 0 || motion == null ||
                (Presets[index].callOnly && (!forCall || !CanPlayCallExpression(expression))) ||
                (index > 0 && !bindings.Any(binding => binding.strengths != null && binding.strengths[index] > 0)))
                return -1;
            return index;
        }

        void SampleStoryWeights(float now)
        {
            if (storyAttack <= 0) return;
            float enter = Mathf.SmoothStep(0, 1, (now - started) / storyAttack);
            float release = 1 - Mathf.SmoothStep(0, 1, (now - ends) / storyRelease);
            float settled = Mathf.SmoothStep(0, 1, (now - started - .28f) / .62f);
            float level = Mathf.Lerp(storyPeak, storyPeak * .82f, settled) * release;
            for (int preset = 1; preset < weights.Length; preset++)
                weights[preset] = Mathf.Lerp(storyPreviousWeights[preset], preset == selected ? level : 0, enter);
        }

        bool CanPlayCallExpression(string expression) => expression switch
        {
            Panicked => motion.FaceDecals != null && motion.FaceDecals.CanShowCallPanic,
            Crying => true,
            _ => callEyes != null && callEyes.CanApply(expression)
        };

        internal void ReleaseCallExpression()
        {
            if (callExpression) ends = 0;
        }

        internal float CallPanicWeight => callExpression ? weights[(int)Preview.Panicked] : 0;
        internal float CallBlushWeight => callExpression
            ? Mathf.Clamp01(weights[(int)Preview.Starry] + weights[(int)Preview.HeartEyes]) : 0;

        internal void ResetExpression()
        {
            Restore();
            selected = 0;
            ends = 0;
            callExpression = false;
            Array.Clear(weights, 0, weights.Length);
            Array.Clear(storyPreviousWeights, 0, storyPreviousWeights.Length);
            storyAttack = 0;
        }

        [ContextMenu("Play Emotion Preview")]
        void PlayPreview() => TryPlay(Presets[(int)preview].id);

        internal void Restore()
        {
            if (!applied) return;
            foreach (var binding in bindings)
            {
                if (!binding.applied) continue;
                binding.renderer.SetBlendShapeWeight(binding.index, binding.authored);
                binding.applied = false;
            }
            if (movedHead && head != null) head.localRotation = authoredHeadRotation;
            movedHead = applied = false;
        }

        internal void Apply()
        {
            if (!isActiveAndEnabled || motion == null || !motion.isActiveAndEnabled ||
                (motion.IsReacting && !(callExpression && motion.IsCallMotionPlaying))) return;
            if (motion.IsStoryPerformance || evaluatedFrame != Time.frameCount)
            {
                evaluatedFrame = Time.frameCount;
                float now = ExpressionTime;
                int active = now < ends ? selected : 0;
                float deltaTime = Time.unscaledDeltaTime;
                if (motion.IsStoryPerformance) SampleStoryWeights(now);
                else for (int preset = 1; preset < Presets.Length; preset++)
                {
                    float target = active == preset ? 1f : 0f;
                    if (callExpression)
                    {
                        if (target > 0)
                        {
                            float settle = Mathf.SmoothStep(0, 1, (Time.unscaledTime - started - .45f) / .85f);
                            float sustained = preset switch
                            {
                                CryingIndex => .92f,
                                (int)Preview.Smile => .80f,
                                (int)Preview.Surprised => .56f,
                                _ => .76f
                            };
                            target = Mathf.Lerp(callPeak, sustained, settle);
                        }
                        weights[preset] = ShowcaseFaceMath.Smooth(weights[preset], target, deltaTime, .075f, .17f);
                        if (weights[preset] < .001f) weights[preset] = 0;
                    }
                    else weights[preset] = Mathf.MoveTowards(weights[preset], target, deltaTime / .2f);
                }
            }

            float total = 0;
            float callEyeWeight = 0;
            Vector3 angles = Vector3.zero;
            for (int preset = 1; preset < Presets.Length; preset++)
            {
                total += weights[preset];
                if (callExpression && preset != CryingIndex && Presets[preset].hasEyePose)
                    callEyeWeight += weights[preset];
                angles += Presets[preset].headAngles * weights[preset];
            }
            if (total <= 0) return;

            float scale = 1f / Mathf.Max(1, total);
            float crying = weights[CryingIndex];
            applied = true;
            foreach (var binding in bindings)
            {
                if (callMouthTargets != null && binding.nativeMouth) continue;
                bool replaceEyePose = binding.nativeEye && callEyeWeight > 0;
                if (binding.strengths == null && crying == 0 && !replaceEyePose) continue;
                float authored = binding.renderer.GetBlendShapeWeight(binding.index);
                float delta = binding.nativeExpression ? crying * ((binding.strengths?[CryingIndex] ?? 0f) - authored) : 0f;
                // A call expression with an eye pose crossfades the whole eye group.
                if (replaceEyePose) delta -= callEyeWeight * authored;
                if (binding.strengths != null)
                    for (int preset = 1; preset < Presets.Length; preset++)
                        if (preset != CryingIndex && binding.strengths[preset] > 0)
                        {
                            float strength = binding.strengths[preset];
                            if (callExpression) strength = Mathf.Min(100, strength * 1.14f);
                            delta += weights[preset] * (replaceEyePose && Presets[preset].hasEyePose
                                ? strength : Mathf.Max(authored, strength) - authored);
                        }
                if (delta == 0) continue;
                binding.authored = authored;
                binding.applied = true;
                binding.renderer.SetBlendShapeWeight(binding.index, authored + delta * scale);
            }
            if (head == null) return;
            if (callExpression) angles *= .55f * (1f - motion.CallMotionWeight);
            else if (motion.IsCallMotionPlaying) return;
            if (selected == (int)Preview.Amused)
            {
                float phase = Mathf.Clamp01((ExpressionTime - started) / Presets[selected].hold);
                if (!callExpression)
                    angles.x += Mathf.Sin(phase * 4f * Mathf.PI) * Mathf.Sin(phase * Mathf.PI) * 4f * weights[selected];
            }
            if (motion.IsStoryPerformance) angles *= 1f - .7f * motion.StoryBodyGestureWeight;
            if (angles.sqrMagnitude <= .0001f) return;
            authoredHeadRotation = head.localRotation;
            movedHead = true;
            Quaternion adjustment = transform.rotation * Quaternion.Euler(angles * scale) * Quaternion.Inverse(transform.rotation);
            head.rotation = adjustment * head.rotation;
        }

        void OnDisable() => Restore();
    }
}
