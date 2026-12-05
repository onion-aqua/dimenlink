using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    /// <summary>Daily gestures newly authored against Robin's actual rig, not recovered source animations.</summary>
    public static class RobinMotionProfileBuilder
    {
        const int SampleRate = 30;
        const float IdleDuration = 8.266667f;
        const string AuthoredVersion = "robin-daily-authored-v3";
        enum Motion { Neutral, Idle, Greeting, Listening, ShySmile, Courtesy }

        sealed class Rest
        {
            public Transform bone;
            public Vector3 position, scale;
            public Quaternion rotation;
            public void Apply() { bone.localPosition = position; bone.localRotation = rotation; bone.localScale = scale; }
        }

        sealed class FacePose
        {
            public float smile = 8, blink, halfClose, lowerLid, gazeDown, relax, sad, browUp;
            public float Weight(string name)
            {
                switch (name)
                {
                    case "Fac_Mth_Up": return smile;
                    case "Fac_Eye_Close": return blink;
                    case "Fac_Eye_HalfClose": return halfClose;
                    case "Fac_Eye_LowlidUp": return lowerLid;
                    case "Fac_Eye_MidDown": return gazeDown;
                    case "Fac_Ebr_L_Relax": case "Fac_Ebr_R_Relax": return relax;
                    case "Fac_Ebr_L_Sad": case "Fac_Ebr_R_Sad": return sad;
                    case "Fac_Ebr_L_Up": case "Fac_Ebr_R_Up": return browUp;
                    default: return 0;
                }
            }
        }

        sealed class MotionSpec
        {
            public Motion motion;
            public string file, id, displayName, category, description;
            public float duration;
        }

        static readonly MotionSpec[] DailyMotions =
        {
            new MotionSpec { motion = Motion.Greeting, file = "Robin_Greeting", id = "generated-robin-greeting-v2", duration = 4.8f,
                displayName = "轻轻招手", category = "greeting", description = "新制：预备、右手抬起、两次小幅招手、停留与收回；无配音。" },
            new MotionSpec { motion = Motion.Listening, file = "Robin_Listening", id = "generated-robin-listening-v2", duration = 5.6f,
                displayName = "认真倾听", category = "listening", description = "新制：轻侧头倾听，间隔两次小幅点头，恢复注视；无配音。" },
            new MotionSpec { motion = Motion.ShySmile, file = "Robin_ShySmile", id = "generated-robin-shy-smile-v2", duration = 6.4f,
                displayName = "含羞微笑", category = "emotion", description = "新制：短暂垂眸、轻收肩和手指、温和微笑，分段恢复；无配音。" },
            new MotionSpec { motion = Motion.Courtesy, file = "Robin_Courtesy", id = "generated-robin-courtesy-v3", duration = 5.2f,
                displayName = "抚胸致意", category = "courtesy", description = "新制：右手斜靠上胸、掌心向胸、手指放松，轻欠身后回正放手；无配音。" }
        };

        public static ShowcaseReactionProfile Build(GameObject root, string outputFolder)
        {
            if (root == null) throw new ArgumentNullException(nameof(root));
            if (string.IsNullOrEmpty(outputFolder) || !outputFolder.StartsWith("Assets/", StringComparison.Ordinal))
                throw new ArgumentException("A Unity Assets output folder is required.", nameof(outputFolder));
            Directory.CreateDirectory(outputFolder);
            AssetDatabase.Refresh();
            var map = root.GetComponentsInChildren<Transform>(true).ToDictionary(t => t.name);
            string[] required = { "Bip001 Pelvis", "Bip001 Spine", "Bip001 Spine1", "Bip001 Spine2", "Bip001 Neck", "Bip001 Head" };
            foreach (string name in required.Concat(new[] { "L", "R" }.SelectMany(side => new[]
                { " Clavicle", " UpperArm", " Forearm", " Hand", " Finger1", " Finger2", " Finger4" }.Select(part => "Bip001 " + side + part))))
                if (!map.ContainsKey(name)) throw new InvalidDataException("Robin authored motion bone missing: " + name);

            PoseNeutralArms(root.transform, map);
            var rest = root.GetComponentsInChildren<Transform>(true).Where(t => t != root.transform).Select(t => new Rest
                { bone = t, position = t.localPosition, rotation = t.localRotation, scale = t.localScale }).ToArray();
            var faces = root.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Where(r => r.sharedMesh != null && r.sharedMesh.blendShapeCount > 0 && !r.name.StartsWith("Outline_", StringComparison.Ordinal)).ToArray();
            Save(Bake(root, rest, map, faces, Motion.Neutral, 1, "Robin_AuthoredNeutral"), outputFolder + "/Robin_Neutral.anim");
            var idle = Save(Bake(root, rest, map, faces, Motion.Idle, IdleDuration, "Robin_AuthoredBreathingIdle"), outputFolder + "/Robin_Idle.anim");
            var reactions = new List<ShowcaseReactionProfile.Reaction>();
            foreach (var spec in DailyMotions)
            {
                var clip = Save(Bake(root, rest, map, faces, spec.motion, spec.duration, spec.file + "_Authored"), outputFolder + "/" + spec.file + ".anim");
                reactions.Add(new ShowcaseReactionProfile.Reaction { sourceMotionId = spec.id, sharedOriginalMotion = false,
                    displayName = spec.displayName, category = spec.category, description = spec.description, isGenerated = true, clip = clip });
            }
            foreach (var pose in rest) pose.Apply();
            SetFacialNeutral(faces);
            string profilePath = outputFolder + "/Robin_Reactions.asset";
            var profile = AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>(profilePath);
            bool create = profile == null;
            if (create) profile = ScriptableObject.CreateInstance<ShowcaseReactionProfile>();
            profile.name = "Robin_AuthoredDailyReactions";
            profile.characterId = "robin";
            profile.idle = idle;
            profile.idleSourceId = "generated-robin-breathing-idle-v2";
            profile.idleSourceKind = "newly-authored-for-supplied-robin-rig";
            profile.idleLoop = true;
            profile.idlePlaybackSpeed = 1;
            profile.reactions = reactions.ToArray();
            profile.voices = Array.Empty<AudioClip>();
            profile.voiceSourceIds = Array.Empty<string>();
            profile.voiceCategory = "No Robin source voice supplied; all daily motions are silent";
            profile.mouthOpenShape = "Fac_Mth_AaTalk";
            if (create) AssetDatabase.CreateAsset(profile, profilePath); else EditorUtility.SetDirty(profile);
            AssetDatabase.SaveAssets();
            File.WriteAllText(outputFolder + "/Robin_MotionProvenance.json", Newtonsoft.Json.JsonConvert.SerializeObject(new
            {
                schema = 2, characterId = "robin", authoredVersion = AuthoredVersion,
                sourceModel = "Assets/ExternalAvatars/Robin/Source/Robin.fbx", sourceAnimationProvided = false,
                newlyAuthored = true, copiedOriginalCharacterCurves = false, sourceVoiceProvided = false,
                neutralPose = "Measured upper-arm/forearm directions lowered toward root-space down; source local offsets retained.",
                sampleRate = SampleRate, idle = new { path = AssetDatabase.GetAssetPath(idle), duration = IdleDuration, loop = true,
                    breathingCycles = 2, sourceKind = "newly-authored", timingReference = "mot_all_chr_cmn_idle-001-add_lp_b (8.266667s); no source curves transferred" },
                idleTimingReference = new { motionId = "mot_all_chr_cmn_idle-001-add_lp_b",
                    evidenceManifest = "Assets/ShowcaseInteractionSource/Idle/manifest.json", sourceBundle = "work/unity3d_repack/apk_bundles/datapack.unity3d",
                    sourceBundleSha256 = "2ee1b1f159494a5ef3fe3206cbabb95c6a406a076c7eaa7a2b82951998d935d4",
                    sourceAsset = "resources.assets", sourcePathId = 674, rawClipSha256 = "bab9aa4652a65b7463d73c11dd06f80b224546029a96dc08c8a7ce8afe237a82",
                    sourceDurationSeconds = 8.266667366027832, sampleRate = 30, denseFrameCount = 250, denseEndpointFrame = 248,
                    sourceLayer = "baseAdditive", referenceOnly = true },
                actions = DailyMotions.Select(s => new { s.id, s.displayName, s.category, s.duration, newlyAuthored = true, s.description }).ToArray(),
                gestureReferences = GestureReferences(),
                referenceUse = "Measured source timing and staging only. Robin poses, IK, quaternion tracks and facial weights are newly authored, not source-equivalent animation.",
                armSolver = "Actual shoulder/elbow/wrist segment lengths; blended elbow poles; palm frame from middle/index/little finger landmarks; distributed forearm twist.",
                courtesyHand = new { palmNormalRootAtBow = new[] { 0f, .101056f, -.994881f }, fingerDirectionRootBeforeBow = new[] { -.82f, .57f, 0f },
                    palmDirection = "Inward toward chest; opposite the greeting palm. Diagonal fingers point toward the other upper chest; elbow pole biases downward.",
                    fullWeightOrientationGuard = "Measured palm and finger frame dot desired axes >= .995 before finger relaxation; this is not a mesh contact test." },
                rootTranslationAnimated = false, pelvisAndFeetFixed = true, boneCurvesUseActualRigPaths = true,
                facialShapeNames = faces.SelectMany(r => Enumerable.Range(0, r.sharedMesh.blendShapeCount).Select(r.sharedMesh.GetBlendShapeName)).Distinct().ToArray(),
                validation = "Builder checks finite curves, loop/return endpoints and fixed pelvis/feet. Actual rendered silhouette and cloth contacts require Unity preview."
            }, Newtonsoft.Json.Formatting.Indented));
            return profile;
        }

        static object[] GestureReferences() => new object[]
        {
            new { motionId = "mot_all_chr_amao_yes-001_in", sha256 = "f8b784918f8ed13c3575b44ca31c44cd077ee1cf38de2fa4b1fe3b24eec7f334", duration = 2.0666666, use = "Head/neck/arm response stagger" },
            new { motionId = "mot_all_chr_kllj_yes-001_in", sha256 = "49e367665ef4695294409957b3e1e36fe4fa79eabe5a239bdb3c799f8dade668", duration = 3.2666667, use = "Restrained nod and delayed arm settling" },
            new { motionId = "mot_all_chr_fktn_kobiru-001_in", sha256 = "67b5c9a7eee7d44eef3b378fe47a8df3c2c2fc92affc08e8d8f7af40c1e8a5a6", duration = 1.6666666, use = "Anticipation before gesture peak" },
            new { motionId = "mot_all_chr_ttmr_tereru-001_in", sha256 = "6be1792a06b61246f14053c2923498cace83407969b10bc5446b83a2c5f20aa0", duration = 7.3333335, use = "Staged shy response, with smaller newly authored Robin movement" }
        };

        static void PoseNeutralArms(Transform root, Dictionary<string, Transform> map)
        {
            foreach (string side in new[] { "L", "R" })
            {
                Transform upper = map["Bip001 " + side + " UpperArm"], forearm = map["Bip001 " + side + " Forearm"], hand = map["Bip001 " + side + " Hand"];
                float sign = Mathf.Sign(root.InverseTransformPoint(upper.position).x);
                if (sign == 0) sign = side == "R" ? 1 : -1;
                upper.rotation = Quaternion.FromToRotation((forearm.position - upper.position).normalized,
                    root.TransformDirection(new Vector3(sign * .19f, -.98f, .045f)).normalized) * upper.rotation;
                forearm.rotation = Quaternion.FromToRotation((hand.position - forearm.position).normalized,
                    root.TransformDirection(new Vector3(sign * .07f, -.99f, .10f)).normalized) * forearm.rotation;
            }
        }

        static AnimationClip Bake(GameObject root, Rest[] rest, Dictionary<string, Transform> map,
            SkinnedMeshRenderer[] faces, Motion motion, float duration, string name)
        {
            var targets = rest.Where(r => IsBodyTarget(r.bone.name)).ToArray();
            int samples = motion == Motion.Neutral ? 2 : Mathf.RoundToInt(duration * SampleRate) + 1;
            var times = Enumerable.Range(0, samples).Select(i => duration * i / (samples - 1)).ToArray();
            var rotations = targets.Select(_ => new Quaternion[samples]).ToArray();
            var facial = new FacePose[samples];
            var fixedBones = rest.Where(r => r.bone.name == "Bip001 Pelvis" || r.bone.name.Contains("Foot") || r.bone.name.Contains("Toe")).ToArray();
            for (int i = 0; i < samples; i++)
            {
                foreach (var item in rest) item.Apply();
                facial[i] = Pose(root.transform, map, motion, times[i], duration);
                for (int b = 0; b < targets.Length; b++)
                {
                    Quaternion q = targets[b].bone.localRotation;
                    if (!Finite(q.x) || !Finite(q.y) || !Finite(q.z) || !Finite(q.w))
                        throw new InvalidDataException(name + " non-finite quaternion: " + targets[b].bone.name);
                    if (i > 0 && Quaternion.Dot(q, rotations[b][i - 1]) < 0) q = new Quaternion(-q.x, -q.y, -q.z, -q.w);
                    rotations[b][i] = q;
                }
                foreach (var fixedBone in fixedBones)
                    if ((fixedBone.bone.localPosition - fixedBone.position).sqrMagnitude > 1e-10f || Quaternion.Angle(fixedBone.bone.localRotation, fixedBone.rotation) > .02f)
                        throw new InvalidDataException(name + " moved a fixed pelvis/foot bone: " + fixedBone.bone.name);
            }
            for (int b = 0; b < targets.Length; b++)
                if (Quaternion.Angle(rotations[b][0], rotations[b][samples - 1]) > .06f)
                    throw new InvalidDataException(name + " fails neutral/loop endpoint: " + targets[b].bone.name);
            foreach (var item in rest) item.Apply();
            var clip = new AnimationClip { name = name, frameRate = SampleRate, legacy = false };
            var bindings = new List<EditorCurveBinding>();
            var curves = new List<AnimationCurve>();
            var targetIndices = targets.Select((target, index) => new { target, index }).ToDictionary(v => v.target, v => v.index);
            foreach (var item in rest)
            {
                string path = AnimationUtility.CalculateTransformPath(item.bone, root.transform);
                AddConstant(bindings, curves, path, "m_LocalPosition.x", item.position.x, duration);
                AddConstant(bindings, curves, path, "m_LocalPosition.y", item.position.y, duration);
                AddConstant(bindings, curves, path, "m_LocalPosition.z", item.position.z, duration);
                AddConstant(bindings, curves, path, "m_LocalScale.x", item.scale.x, duration);
                AddConstant(bindings, curves, path, "m_LocalScale.y", item.scale.y, duration);
                AddConstant(bindings, curves, path, "m_LocalScale.z", item.scale.z, duration);
                if (!targetIndices.TryGetValue(item, out int b))
                {
                    AddConstant(bindings, curves, path, "m_LocalRotation.x", item.rotation.x, duration);
                    AddConstant(bindings, curves, path, "m_LocalRotation.y", item.rotation.y, duration);
                    AddConstant(bindings, curves, path, "m_LocalRotation.z", item.rotation.z, duration);
                    AddConstant(bindings, curves, path, "m_LocalRotation.w", item.rotation.w, duration);
                }
                else
                {
                    Add(bindings, curves, path, typeof(Transform), "m_LocalRotation.x", times, rotations[b].Select(q => q.x).ToArray());
                    Add(bindings, curves, path, typeof(Transform), "m_LocalRotation.y", times, rotations[b].Select(q => q.y).ToArray());
                    Add(bindings, curves, path, typeof(Transform), "m_LocalRotation.z", times, rotations[b].Select(q => q.z).ToArray());
                    Add(bindings, curves, path, typeof(Transform), "m_LocalRotation.w", times, rotations[b].Select(q => q.w).ToArray());
                }
            }
            foreach (var face in faces)
                for (int i = 0; i < face.sharedMesh.blendShapeCount; i++)
                {
                    string shape = face.sharedMesh.GetBlendShapeName(i);
                    Add(bindings, curves, AnimationUtility.CalculateTransformPath(face.transform, root.transform), typeof(SkinnedMeshRenderer),
                        "blendShape." + shape, times, facial.Select(p => p.Weight(shape)).ToArray());
                }
            AnimationUtility.SetEditorCurves(clip, bindings.ToArray(), curves.ToArray());
            clip.EnsureQuaternionContinuity();
            var settings = AnimationUtility.GetAnimationClipSettings(clip);
            settings.loopTime = motion == Motion.Idle || motion == Motion.Neutral;
            settings.startTime = 0;
            settings.stopTime = duration;
            settings.keepOriginalOrientation = settings.keepOriginalPositionXZ = settings.keepOriginalPositionY = true;
            AnimationUtility.SetAnimationClipSettings(clip, settings);
            return clip;
        }

        static bool IsBodyTarget(string name) => name.StartsWith("Bip001 ", StringComparison.Ordinal) &&
            (name == "Bip001 Spine" || name == "Bip001 Spine1" || name == "Bip001 Spine2" || name == "Bip001 Neck" || name == "Bip001 Head" ||
             name.Contains("Clavicle") || name.Contains("UpperArm") || name.Contains("Forearm") || name.Contains("Hand") || name.Contains("Finger"));

        static FacePose Pose(Transform root, Dictionary<string, Transform> map, Motion motion, float t, float duration)
        {
            var face = new FacePose();
            if (motion == Motion.Neutral) return face;
            if (motion == Motion.Idle)
            {
                float phase = t / duration * Mathf.PI * 2;
                float breath = (1 - Mathf.Cos(phase * 2)) * .5f;
                float settle = Mathf.Sin(phase);
                RotateInRoot(root, map["Bip001 Spine1"], -.30f * breath, 0, .14f * settle);
                RotateInRoot(root, map["Bip001 Spine2"], -.42f * breath, .18f * settle, .12f * settle);
                RotateInRoot(root, map["Bip001 Neck"], .18f * breath, -.12f * settle, -.10f * settle);
                RotateInRoot(root, map["Bip001 Head"], .17f * breath, -.20f * settle, -.12f * settle);
                RotateInRoot(root, map["Bip001 L Clavicle"], -.12f * breath, 0, -.15f * breath);
                RotateInRoot(root, map["Bip001 R Clavicle"], -.12f * breath, 0, .15f * breath);
                face.blink = Mathf.Max(Blink(t, 2.15f), Blink(t, 6.14f));
                face.smile = 8 + 1.5f * breath;
                face.relax = 2 * breath;
                return face;
            }
            float active = Envelope(t, .08f, .70f, duration - .90f, duration);
            if (motion == Motion.Greeting)
            {
                float lift = Track(t, 0, 0, .35f, .035f, 1.22f, 1, 3.15f, 1, 4.25f, .06f, 4.8f, 0);
                float wave = Track(t, 0, 0, 1.30f, 0, 1.62f, -9, 1.98f, 9, 2.34f, -8, 2.71f, 7, 3.08f, 0, 4.8f, 0);
                float anticipation = Track(t, 0, 0, .40f, 1, 1.1f, 0, 4.8f, 0);
                RotateInRoot(root, map["Bip001 Spine1"], 0, -1.1f * lift, -.35f * lift);
                RotateInRoot(root, map["Bip001 Spine2"], .55f * anticipation, -1.4f * lift, -.4f * lift);
                RotateInRoot(root, map["Bip001 Neck"], -.5f * lift, 1.1f * lift, .6f * lift);
                RotateInRoot(root, map["Bip001 Head"], -.6f * lift, 1.5f * lift, 1.3f * lift);
                var shoulder = root.InverseTransformPoint(map["Bip001 R UpperArm"].position);
                MoveArm(root, map, "R", new Vector3(shoulder.x + .172f, shoulder.y + .055f, shoulder.z + .19f),
                    new Vector3(.9f, -.5f, -.10f), lift, 1, wave);
                CurlFingers(map, "R", 3 + 3 * active, lift);
                face.smile += 15 * active;
                face.lowerLid = 6 * active;
                face.relax = 7 * active;
                face.browUp = 4 * Envelope(t, .35f, .9f, 1.6f, 2.3f);
                face.blink = Mathf.Max(Blink(t, .55f), Blink(t, 3.48f));
            }
            else if (motion == Motion.Listening)
            {
                float tilt = Track(t, 0, 0, .75f, 1, 3.85f, 1, 5.6f, 0);
                float nod = Track(t, 0, 0, 1.30f, 0, 1.68f, 1, 2.12f, -.18f, 2.45f, 0, 3.20f, 0, 3.55f, .70f, 4.02f, 0, 5.6f, 0);
                RotateInRoot(root, map["Bip001 Spine2"], .35f * tilt + .55f * nod, -.65f * tilt, -.40f * tilt);
                RotateInRoot(root, map["Bip001 Neck"], 1.7f * nod, .7f * tilt, -1.2f * tilt);
                RotateInRoot(root, map["Bip001 Head"], 4.6f * nod + .5f * tilt, .8f * tilt, -3.4f * tilt);
                face.smile += 5 * active;
                face.relax = 10 * active;
                face.browUp = 3 * active;
                face.lowerLid = 3 * active;
                face.blink = Mathf.Max(Blink(t, 1.53f), Blink(t, 3.47f));
            }
            else if (motion == Motion.ShySmile)
            {
                float shy = Track(t, 0, 0, .6f, .25f, 1.5f, 1, 2.6f, 1, 3.7f, .72f, 5.1f, .30f, 6.4f, 0);
                float turn = Track(t, 0, 0, .75f, .25f, 1.8f, 1, 3.2f, .85f, 4.4f, .15f, 6.4f, 0);
                RotateInRoot(root, map["Bip001 Spine1"], .55f * shy, 1.2f * turn, -.4f * shy);
                RotateInRoot(root, map["Bip001 Spine2"], .85f * shy, 1.8f * turn, -.55f * shy);
                RotateInRoot(root, map["Bip001 Neck"], 1.2f * shy, -1.1f * turn, 1.3f * shy);
                RotateInRoot(root, map["Bip001 Head"], 4.6f * shy, 3.2f * turn, 2.0f * shy);
                RotateInRoot(root, map["Bip001 L Clavicle"], -.6f * shy, 1.1f * shy, -.4f * shy);
                RotateInRoot(root, map["Bip001 R Clavicle"], -.6f * shy, -1.1f * shy, .4f * shy);
                var wrist = root.InverseTransformPoint(map["Bip001 L Hand"].position);
                MoveArm(root, map, "L", wrist + new Vector3(.018f, .035f, .04f), new Vector3(-1, -.3f, -.1f), shy * .7f, 0, 0);
                CurlFingers(map, "L", 9, shy);
                CurlFingers(map, "R", 7, shy);
                face.smile += 18 * shy;
                face.halfClose = 12 * shy;
                face.lowerLid = 8 * shy;
                face.gazeDown = 7 * turn;
                face.relax = 9 * shy;
                face.sad = 5 * shy;
                face.blink = Mathf.Max(Blink(t, 1.0f), Blink(t, 3.6f));
            }
            else
            {
                float hand = Track(t, 0, 0, .30f, .04f, 1.20f, 1, 3.40f, 1, 4.55f, .10f, 5.2f, 0);
                float bow = Track(t, 0, 0, .80f, 0, 1.55f, 1, 2.35f, 1, 3.35f, 0, 5.2f, 0);
                RotateInRoot(root, map["Bip001 Spine"], 1.1f * bow, 0, 0);
                RotateInRoot(root, map["Bip001 Spine1"], 2.2f * bow, 0, 0);
                RotateInRoot(root, map["Bip001 Spine2"], 2.5f * bow, -.6f * hand, 0);
                RotateInRoot(root, map["Bip001 Neck"], 1.3f * bow, .5f * hand, 0);
                RotateInRoot(root, map["Bip001 Head"], 2.4f * bow, .7f * hand, .4f * hand);
                var neck = root.InverseTransformPoint(map["Bip001 Neck"].position);
                // Follow the upper torso's authored pitch, retaining the inward palm while laying the hand diagonally.
                var chestTilt = Quaternion.AngleAxis(5.8f * bow, Vector3.right);
                MoveArm(root, map, "R", new Vector3(neck.x + .065f, neck.y - .175f, neck.z + .175f),
                    new Vector3(.65f, -1f, -.08f), hand, -1, 0,
                    chestTilt * Vector3.back, chestTilt * new Vector3(-.82f, .57f, 0).normalized);
                CurlFingers(map, "R", 9, hand);
                face.smile += 12 * active;
                face.halfClose = 8 * bow;
                face.lowerLid = 4 * active;
                face.relax = 10 * active;
                face.blink = Blink(t, 1.40f);
            }
            return face;
        }

        static void MoveArm(Transform root, Dictionary<string, Transform> map, string side, Vector3 targetRoot, Vector3 poleRoot,
            float weight, float palmDirection, float wristWave, Vector3? palmNormalRoot = null, Vector3? fingerDirectionRoot = null)
        {
            weight = Mathf.Clamp01(weight);
            if (weight < 1e-6f) return;
            var upper = map["Bip001 " + side + " UpperArm"];
            var forearm = map["Bip001 " + side + " Forearm"];
            var hand = map["Bip001 " + side + " Hand"];
            Vector3 shoulder = upper.position, elbow = forearm.position, wrist = hand.position;
            Vector3 target = Vector3.Lerp(wrist, root.TransformPoint(targetRoot), weight);
            float upperLength = Vector3.Distance(shoulder, elbow), lowerLength = Vector3.Distance(elbow, wrist);
            Vector3 direction = (target - shoulder).normalized;
            // The neutral arm is almost extended: a large safety clamp would cause a visible elbow snap at entry/exit.
            float distance = Mathf.Clamp(Vector3.Distance(shoulder, target), Mathf.Abs(upperLength - lowerLength) + .001f, upperLength + lowerLength - .00001f);
            Vector3 oldPole = Vector3.ProjectOnPlane(elbow - shoulder, (wrist - shoulder).normalized).normalized;
            Vector3 newPole = Vector3.ProjectOnPlane(root.TransformDirection(poleRoot), direction).normalized;
            Vector3 pole = Vector3.ProjectOnPlane(Vector3.Slerp(oldPole.sqrMagnitude < .001f ? newPole : oldPole, newPole, weight), direction).normalized;
            if (pole.sqrMagnitude < .001f) pole = Vector3.ProjectOnPlane(root.forward, direction).normalized;
            float along = (upperLength * upperLength + distance * distance - lowerLength * lowerLength) / (2 * distance);
            float height = Mathf.Sqrt(Mathf.Max(0, upperLength * upperLength - along * along));
            Vector3 solvedElbow = shoulder + direction * along + pole * height;
            Vector3 solvedWrist = shoulder + direction * distance;
            upper.rotation = Quaternion.FromToRotation(elbow - shoulder, solvedElbow - shoulder) * upper.rotation;
            forearm.rotation = Quaternion.FromToRotation(hand.position - forearm.position, solvedWrist - forearm.position) * forearm.rotation;
            if (Mathf.Abs(palmDirection) < .01f) return;
            Vector3 targetNormal = root.TransformDirection(palmNormalRoot ?? Vector3.forward * palmDirection).normalized;
            Vector3 targetAlong = Vector3.ProjectOnPlane(root.TransformDirection(fingerDirectionRoot ?? Vector3.up), targetNormal).normalized;
            Quaternion desired = Quaternion.AngleAxis(wristWave, root.forward) * Quaternion.LookRotation(targetNormal, targetAlong);
            Quaternion delta = desired * Quaternion.Inverse(PalmFrame(map, side));
            Quaternion blended = Quaternion.Slerp(Quaternion.identity, delta, weight);
            Vector3 forearmAxis = (hand.position - forearm.position).normalized;
            // Share axial roll with the forearm so the wrist does not absorb a palm flip alone.
            Vector3 qv = new Vector3(blended.x, blended.y, blended.z);
            Vector3 projection = Vector3.Project(qv, forearmAxis);
            float norm = Mathf.Sqrt(projection.sqrMagnitude + blended.w * blended.w);
            if (norm > .0001f)
            {
                var twist = new Quaternion(projection.x / norm, projection.y / norm, projection.z / norm, blended.w / norm);
                forearm.rotation = Quaternion.Slerp(Quaternion.identity, twist, .65f) * forearm.rotation;
            }
            Quaternion finalTarget = desired * Quaternion.Inverse(PalmFrame(map, side)) * hand.rotation;
            hand.rotation = Quaternion.Slerp(hand.rotation, finalTarget, weight);
            if (weight > .99999f)
            {
                Quaternion measured = PalmFrame(map, side);
                if (Vector3.Dot(measured * Vector3.forward, desired * Vector3.forward) < .995f ||
                    Vector3.Dot(measured * Vector3.up, desired * Vector3.up) < .995f)
                    throw new InvalidDataException("Robin " + side + " hand frame did not reach the requested palm/finger orientation.");
            }
        }

        static Quaternion PalmFrame(Dictionary<string, Transform> map, string side)
        {
            Vector3 wrist = map["Bip001 " + side + " Hand"].position;
            Vector3 along = (map["Bip001 " + side + " Finger2"].position - wrist).normalized;
            Vector3 thumbSide = map["Bip001 " + side + " Finger1"].position - map["Bip001 " + side + " Finger4"].position;
            Vector3 normal = Vector3.Cross(along, thumbSide).normalized * (side == "R" ? 1 : -1);
            return Quaternion.LookRotation(normal, along);
        }

        static void CurlFingers(Dictionary<string, Transform> map, string side, float degrees, float weight)
        {
            if (weight <= 0) return;
            Vector3 palm = PalmFrame(map, side) * Vector3.forward;
            for (int finger = 1; finger <= 4; finger++)
                for (int joint = 0; joint < 3; joint++)
                {
                    string name = "Bip001 " + side + " Finger" + finger + (joint == 0 ? "" : joint.ToString());
                    if (!map.TryGetValue(name, out var bone)) continue;
                    string next = "Bip001 " + side + " Finger" + finger + (joint + 1);
                    Vector3 direction = joint < 2 && map.TryGetValue(next, out var child) ? (child.position - bone.position).normalized : bone.TransformDirection(Vector3.left);
                    Vector3 bendAxis = Vector3.Cross(direction, palm).normalized;
                    bone.rotation = Quaternion.AngleAxis(degrees * weight * (joint == 0 ? .6f : joint == 1 ? 1 : .55f), bendAxis) * bone.rotation;
                }
        }

        static float Track(float t, params float[] knots)
        {
            if (t <= knots[0]) return knots[1];
            for (int i = 2; i < knots.Length; i += 2)
                if (t <= knots[i]) return Mathf.Lerp(knots[i - 1], knots[i + 1], Ease((t - knots[i - 2]) / (knots[i] - knots[i - 2])));
            return knots[knots.Length - 1];
        }
        static float Ease(float value) { float t = Mathf.Clamp01(value); return t * t * t * (t * (t * 6 - 15) + 10); }
        static float Envelope(float t, float start, float rise, float fall, float end) => Ease((t - start) / (rise - start)) * (1 - Ease((t - fall) / (end - fall)));
        static float Blink(float t, float center) => 100 * Envelope(t, center - .095f, center - .015f, center + .025f, center + .16f);
        static bool Finite(float value) => !float.IsNaN(value) && !float.IsInfinity(value);

        static void RotateInRoot(Transform root, Transform bone, float pitch, float yaw, float roll)
        {
            Quaternion delta = Quaternion.AngleAxis(yaw, root.up) * Quaternion.AngleAxis(pitch, root.right) * Quaternion.AngleAxis(roll, root.forward);
            bone.rotation = delta * bone.rotation;
        }

        static void SetFacialNeutral(SkinnedMeshRenderer[] faces)
        {
            foreach (var face in faces)
                for (int i = 0; i < face.sharedMesh.blendShapeCount; i++)
                    face.SetBlendShapeWeight(i, face.sharedMesh.GetBlendShapeName(i) == "Fac_Mth_Up" ? 8 : 0);
        }

        static void AddConstant(List<EditorCurveBinding> bindings, List<AnimationCurve> curves, string path, string property, float value, float duration)
            => Add(bindings, curves, path, typeof(Transform), property, new[] { 0f, duration }, new[] { value, value });

        static void Add(List<EditorCurveBinding> bindings, List<AnimationCurve> curves, string path, Type type, string property, float[] times, float[] values)
        {
            var keys = times.Select((time, i) => new Keyframe(time, values[i])).ToArray();
            var curve = new AnimationCurve(keys) { preWrapMode = WrapMode.ClampForever, postWrapMode = WrapMode.ClampForever };
            for (int i = 0; i < keys.Length; i++)
            {
                AnimationUtility.SetKeyLeftTangentMode(curve, i, AnimationUtility.TangentMode.Linear);
                AnimationUtility.SetKeyRightTangentMode(curve, i, AnimationUtility.TangentMode.Linear);
            }
            bindings.Add(EditorCurveBinding.FloatCurve(path, type, property));
            curves.Add(curve);
        }

        static AnimationClip Save(AnimationClip clip, string path)
        {
            var existing = AssetDatabase.LoadAssetAtPath<AnimationClip>(path);
            if (existing == null) { AssetDatabase.CreateAsset(clip, path); return clip; }
            EditorUtility.CopySerialized(clip, existing);
            UnityEngine.Object.DestroyImmediate(clip);
            EditorUtility.SetDirty(existing);
            return existing;
        }
    }
}
