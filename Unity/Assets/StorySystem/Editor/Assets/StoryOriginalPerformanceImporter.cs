using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Campus.Showcase;
using Campus.Showcase.Editor;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    public static class StoryOriginalPerformanceImporter
    {
        internal const string Output = "Assets/StorySystem/Imported/OriginalPerformance";
        internal const string BindingPath = Output + "/bindings.json";
        const string Input = "../work/story-original-performance";
        const string StageTransitions = "Assets/Resources/StorySystem/StageTransitions";
        const string EncounterPractice = "Assets/Resources/StorySystem/EncounterPractice";
        const float HipTravelLimit = .30f;
        const float HipHeightLimit = .27f;
        const float SharedRotationTolerance = 13f;
        static readonly float[] Fractions = { 0f, .16f, .34f, .50f, .68f, .84f, 1f };

        internal sealed class Target : IDisposable
        {
            public readonly GameObject Model;
            public readonly GameObject SourceModel;
            public readonly ShowcaseReactionImporter.BakeRig Rig;
            public readonly Dictionary<string, Transform> SourceBones;
            public readonly SkinnedMeshRenderer[] Faces;

            public Target(ShowcaseCharacter character, bool includePhoneGrip = false)
            {
                var prefab = Resources.Load<GameObject>(character.resourcePath);
                Model = Object.Instantiate(prefab);
                SourceModel = Object.Instantiate(prefab);
                Model.hideFlags = SourceModel.hideFlags = HideFlags.HideAndDontSave;
                Transform sourceGrip = null;
                if (includePhoneGrip)
                {
                    StoryActorRuntime.EnsurePhoneGrip(Model);
                    sourceGrip = StoryActorRuntime.EnsurePhoneGrip(SourceModel);
                }
                var data = JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(File.ReadAllText(
                    "Assets/ShowcaseSource/Characters/" + character.id + "/character.json"));
                Rig = new ShowcaseReactionImporter.BakeRig(SourceModel, data);
                SourceBones = Rig.Bones.ToDictionary(bone => bone.name, StringComparer.Ordinal);
                if (sourceGrip != null) SourceBones[sourceGrip.name] = sourceGrip;
                Faces = Model.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                    .Where(renderer => renderer.sharedMesh != null && renderer.sharedMesh.blendShapeCount >= 84).ToArray();
            }

            public void Dispose()
            {
                Rig.Dispose();
                Object.DestroyImmediate(SourceModel);
                Object.DestroyImmediate(Model);
            }
        }

        [MenuItem("Window/CampusShowcase/Import Original Story Performance")]
        public static void Build()
        {
            if (EditorApplication.isPlaying)
                throw new InvalidOperationException("Stop Play Mode before importing original story performance.");
            string input = Environment.GetEnvironmentVariable("CAMPUS_STORY_PERFORMANCE_INPUT") ?? Input;
            var manifest = JObject.Parse(File.ReadAllText(Path.Combine(input, "inputs.json")));
            var actors = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath).entries
                .Where(entry => !entry.previewOnly).ToDictionary(entry => entry.id, StringComparer.Ordinal);
            var targets = new Dictionary<string, Target>(StringComparer.Ordinal);
            var entries = new JArray();
            var rejected = new JObject();
            Directory.CreateDirectory(Output + "/Body");
            Directory.CreateDirectory(Output + "/Face");
            AssetDatabase.Refresh();
            AssetDatabase.StartAssetEditing();
            try
            {
                foreach (var id in manifest["entries"].SelectMany(row => row["outfitIds"].Values<string>()).Distinct())
                    targets.Add(id, new Target(actors[id]));
                foreach (JObject row in manifest["entries"])
                {
                    string id = (string)row["sourceId"];
                    string type = (string)row["type"];
                    var preferred = (string)row["referenceOutfitId"];
                    string[] outfits = row["outfitIds"].Values<string>().OrderBy(outfit => outfit != preferred).ToArray();
                    string path = Path.GetFullPath(Path.Combine(input, (string)row["inputFile"]));
                    if (type == "body_motion") ImportBody(row, id, path, outfits, targets, entries, rejected);
                    else ImportFace(row, id, path, outfits, targets, entries, rejected);
                }
            }
            finally
            {
                AssetDatabase.StopAssetEditing();
                foreach (var target in targets.Values) target.Dispose();
            }

            File.WriteAllText(BindingPath, new JObject { ["entries"] = entries }.ToString(Formatting.Indented) + "\n");
            File.WriteAllText(Path.Combine(input, "unity-report.json"), new JObject
            {
                ["advScripts"] = manifest["advScripts"].DeepClone(),
                ["accepted"] = entries.DeepClone(), ["rejected"] = rejected,
                ["sourceRejections"] = manifest["sourceRejections"].DeepClone(),
                ["inlineExclusions"] = manifest["inlineExclusions"]?.DeepClone()
            }.ToString(Formatting.Indented) + "\n");
            StoryAssetRegistryBuilder.BuildDefault();
            Debug.Log($"ORIGINAL_STORY_PERFORMANCE accepted={entries.Count} rejected={rejected.Count}");
        }

        [MenuItem("Window/CampusShowcase/Import Original Story Entrances and Exits")]
        public static void ImportStageTransitions()
        {
            var manifest = JObject.Parse(File.ReadAllText(Path.Combine(Input, "inputs.json")));
            var catalog = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath).entries
                .ToDictionary(entry => entry.id, StringComparer.Ordinal);
            var accepted = new JArray();
            var rejected = new JObject();
            Directory.CreateDirectory(StageTransitions);
            AssetDatabase.Refresh();
            foreach (string id in new[] { "mot_all_chr_cmmn_enter-001_in", "mot_all_chr_cmmn_exit-001_in" })
            {
                var row = manifest["entries"].OfType<JObject>().Single(entry =>
                    (string)entry["type"] == "body_motion" && (string)entry["sourceId"] == id);
                var outfits = row["outfitIds"].Values<string>()
                    .OrderBy(outfit => outfit != (string)row["referenceOutfitId"]).ToArray();
                var targets = new Dictionary<string, Target>(StringComparer.Ordinal);
                try
                {
                    foreach (string outfit in outfits) targets.Add(outfit, new Target(catalog[outfit]));
                    ImportBody(row, id, Path.Combine(Input, (string)row["inputFile"]), outfits, targets,
                        accepted, rejected, StageTransitions, stageTransition: true);
                }
                finally
                {
                    foreach (var target in targets.Values) target.Dispose();
                }
            }
            if (accepted.Count != 2 || rejected.Count != 0)
                throw new InvalidDataException("Original stage transitions did not bind to the complete cast.");
            File.WriteAllText(StageTransitions + "/provenance.json", new JObject { ["entries"] = accepted }
                .ToString(Formatting.Indented) + "\n");
            AssetDatabase.Refresh();
        }

        public static string ImportEncounterPractice(string input)
        {
            var manifest = JObject.Parse(File.ReadAllText(Path.Combine(input, "inputs.json")));
            var catalog = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath).entries
                .Where(entry => !entry.previewOnly &&
                    File.Exists("Assets/ShowcaseSource/Characters/" + entry.id + "/character.json"))
                .ToDictionary(entry => entry.id, StringComparer.Ordinal);
            var outfits = catalog.Keys.ToArray();
            var targets = new Dictionary<string, Target>(StringComparer.Ordinal);
            var accepted = new JArray();
            var rejected = new JObject();
            Directory.CreateDirectory(EncounterPractice);
            AssetDatabase.Refresh();
            try
            {
                foreach (var outfit in outfits) targets.Add(outfit, new Target(catalog[outfit]));
                foreach (JObject row in manifest["entries"])
                    ImportBody(row, (string)row["sourceId"], Path.Combine(input, (string)row["inputFile"]),
                        outfits, targets, accepted, rejected, EncounterPractice);
            }
            finally
            {
                foreach (var target in targets.Values) target.Dispose();
            }
            if (accepted.Count == 0) throw new InvalidDataException("No practice clips bound to the cast.");
            File.WriteAllText(EncounterPractice + "/bindings.json", new JObject { ["entries"] = accepted }
                .ToString(Formatting.Indented) + "\n");
            File.WriteAllText(Path.Combine(input, "import-rejections.json"), rejected.ToString(Formatting.Indented) + "\n");
            AssetDatabase.Refresh();
            return $"{accepted.Count} clips across {outfits.Length} candidate outfits";
        }

        static void ImportBody(JObject row, string id, string path, string[] outfits,
            IReadOnlyDictionary<string, Target> targets, JArray entries, JObject rejected,
            string directory = Output + "/Body", bool stageTransition = false)
        {
            var bundle = AssetBundle.LoadFromFile(path);
            if (bundle == null)
                throw new InvalidDataException("Could not load recovered performance bundle " + path);
            try
            {
                var native = bundle.LoadAsset<AnimationClip>((string)row["address"]);
                if (native == null || !native.humanMotion || native.length <= 0f)
                {
                    rejected["body_motion." + id] = "Source has no positive-length Humanoid body clip";
                    return;
                }
                var clip = ShowcaseReactionImporter.BakeStoryGesture(targets[outfits[0]].Rig, native, id, (bool)row["loop"]);
                var paths = AnimationUtility.GetCurveBindings(clip).Select(binding => binding.path).Distinct().ToArray();
                var verified = new List<string>();
                var details = new JObject();
                foreach (string outfit in outfits)
                {
                    var (angularError, hipTravel, hipHeight, changed) = CheckBody(native, clip, paths, targets[outfit]);
                    // Stage transitions use the baked joint rotations and place the actor along a scene path.
                    if (angularError <= SharedRotationTolerance && (stageTransition || hipTravel <= HipTravelLimit) &&
                        hipHeight <= HipHeightLimit && changed)
                        verified.Add(outfit);
                    else details[outfit] = JObject.FromObject(new { angularError, hipTravel, hipHeight, changed });
                }
                var typeId = "body_motion." + id;
                if (details.Count > 0) rejected[typeId] = details;
                if (verified.Count == 0)
                {
                    Object.DestroyImmediate(clip);
                    return;
                }
                Save(clip, directory + "/" + id + ".anim", row, verified, entries);
                if (stageTransition)
                {
                    var travel = MeasureStageTravel(targets[outfits[0]], native);
                    entries.Last["travel"] = travel;
                    Debug.Log($"STORY_STAGE_CLIP id={id} duration={native.length:F3} outfits={verified.Count} travel={travel.ToString(Formatting.None)}");
                }
            }
            finally { bundle.Unload(true); }
        }

        static JObject MeasureStageTravel(Target target, AnimationClip clip)
        {
            var rig = target.Rig;
            var hips = rig.Animator.GetBoneTransform(HumanBodyBones.Hips);
            rig.RestoreRest();
            using var native = new NativeSamples(rig, clip);
            int count = Mathf.CeilToInt(clip.length * 30) + 1;
            var positions = new Vector3[count];
            for (int i = 0; i < count; i++)
            {
                native.Sample(Mathf.Min(i / 30f, clip.length - .00001f));
                positions[i] = Vector3.ProjectOnPlane(hips.position, Vector3.up);
            }
            var offset = positions[^1] - positions[0];
            float distance = offset.magnitude;
            if (distance < .15f) throw new InvalidDataException("Stage motion has too little net travel " + clip.name);
            var direction = offset / distance;
            var progress = positions.Select(position => Vector3.Dot(position - positions[0], direction) / distance).ToArray();
            int first = Mathf.Max(0, Array.FindIndex(progress, value => value >= .02f) - 2);
            int last = Mathf.Min(count - 1, Array.FindIndex(progress, value => value >= .96f) + 3);
            if (last <= first) throw new InvalidDataException("Stage motion has no playable travel window " + clip.name);
            float lower = progress[first], upper = progress[last];
            var curve = new JArray();
            for (int i = 0; i <= 16; i++)
            {
                float index = Mathf.Lerp(first, last, i / 16f);
                int left = Mathf.FloorToInt(index);
                float value = Mathf.Lerp(progress[left], progress[Mathf.Min(left + 1, last)], index - left);
                curve.Add(Mathf.InverseLerp(lower, upper, value));
            }
            return JObject.FromObject(new { start = first / 30f, end = Mathf.Min(last / 30f, clip.length),
                distance = distance * (upper - lower), x = direction.x, z = direction.z, progress = curve });
        }

        internal static (float angularError, float hipTravel, float hipHeight, bool changed) CheckBody(AnimationClip native,
            AnimationClip clip, string[] paths, Target target)
        {
            var driven = paths.Select(path => target.Model.transform.Find(path)).ToArray();
            if (driven.Any(bone => bone == null) || driven.Length == 0 ||
                driven.Any(bone => !target.SourceBones.ContainsKey(bone.name)))
                return (180f, 0f, 0f, false);
            var source = driven.Select(bone => target.SourceBones[bone.name]).ToArray();
            var hips = target.Rig.Animator.GetBoneTransform(HumanBodyBones.Hips);
            target.Rig.RestoreRest();
            Vector3 rest = hips.position;
            using var samples = new NativeSamples(target.Rig, native);
            var neutral = driven.Select(bone => bone.localRotation).ToArray();
            float angularError = 0f, hipTravel = 0f, hipHeight = 0f, change = 0f;
            foreach (float fraction in Fractions)
            {
                float time = Mathf.Min(native.length * fraction, native.length - .00001f);
                samples.Sample(time);
                clip.SampleAnimation(target.Model, time);
                Vector3 offset = hips.position - rest;
                hipTravel = Mathf.Max(hipTravel, new Vector2(offset.x, offset.z).magnitude);
                hipHeight = Mathf.Max(hipHeight, Mathf.Abs(offset.y));
                for (int index = 0; index < driven.Length; index++)
                {
                    change = Mathf.Max(change, Quaternion.Angle(neutral[index], driven[index].localRotation));
                    angularError = Mathf.Max(angularError,
                        Quaternion.Angle(source[index].localRotation, driven[index].localRotation));
                }
            }
            return (angularError, hipTravel, hipHeight, change >= .5f);
        }

        sealed class NativeSamples : IDisposable
        {
            readonly PlayableGraph graph;
            readonly AnimationClipPlayable playable;

            public NativeSamples(ShowcaseReactionImporter.BakeRig rig, AnimationClip native)
            {
                graph = PlayableGraph.Create("Check original humanoid playback");
                graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
                playable = AnimationClipPlayable.Create(graph, native);
                playable.SetApplyFootIK(false);
                playable.SetApplyPlayableIK(false);
                playable.SetSpeed(0);
                AnimationPlayableOutput.Create(graph, "Native reference", rig.Animator).SetSourcePlayable(playable);
                graph.Play();
            }

            public void Sample(float time)
            {
                playable.SetTime(time);
                graph.Evaluate(0);
            }

            public void Dispose() => graph.Destroy();
        }

        static void ImportFace(JObject row, string id, string path, string[] outfits,
            IReadOnlyDictionary<string, Target> targets, JArray entries, JObject rejected)
        {
            var input = JObject.Parse(File.ReadAllText(path));
            var times = input["times"].Values<float>().ToArray();
            if (times.Length < 2 || times[^1] <= 0f) throw new InvalidDataException("Empty face samples " + id);
            var reference = targets[outfits[0]];
            var channels = new Dictionary<EditorCurveBinding, AnimationCurve>();
            foreach (var renderer in reference.Faces)
            {
                string rendererPath = AnimationUtility.CalculateTransformPath(renderer.transform, reference.Model.transform);
                foreach (var shape in input["weights"])
                {
                    int index = (int)shape["index"];
                    var values = shape["values"].Values<float>().Select(value => Mathf.Clamp(value, 0f, 100f)).ToArray();
                    if (index < 0 || index >= 84 || values.Any(value => !float.IsFinite(value)) || values.Length != times.Length)
                        throw new InvalidDataException("Invalid original face curve " + id);
                    string name = renderer.sharedMesh.GetBlendShapeName(index);
                    var binding = EditorCurveBinding.FloatCurve(rendererPath, typeof(SkinnedMeshRenderer), "blendShape." + name);
                    if (values.All(value => Mathf.Abs(value - values[0]) < .0001f))
                        channels.Add(binding, AnimationCurve.Constant(0, times[^1], values[0]));
                    else
                        channels.Add(binding, new AnimationCurve(values.Select((value, frame) =>
                            new Keyframe(times[frame], value)).ToArray()));
                }
            }
            if (channels.Count == 0)
                throw new InvalidDataException("No face shapes bound for " + id);
            var clip = new AnimationClip { name = id, frameRate = 60 };
            AnimationUtility.SetEditorCurves(clip, channels.Keys.ToArray(), channels.Values.ToArray());
            var settings = AnimationUtility.GetAnimationClipSettings(clip);
            settings.loopTime = (bool)row["loop"];
            AnimationUtility.SetAnimationClipSettings(clip, settings);
            var verified = outfits.Where(outfit => CheckFace(clip, channels, targets[outfit])).ToArray();
            if (verified.Length != outfits.Length)
                rejected["face_motion." + id] = JArray.FromObject(outfits.Except(verified));
            if (verified.Length == 0)
                Object.DestroyImmediate(clip);
            else
                Save(clip, Output + "/Face/" + id + ".anim", row, verified, entries);
        }

        static bool CheckFace(AnimationClip clip, Dictionary<EditorCurveBinding, AnimationCurve> channels, Target target)
        {
            var reads = new List<(SkinnedMeshRenderer mesh, int index, AnimationCurve curve)>();
            foreach (var (binding, curve) in channels)
            {
                var mesh = target.Model.transform.Find(binding.path)?.GetComponent<SkinnedMeshRenderer>();
                int index = mesh?.sharedMesh?.GetBlendShapeIndex(binding.propertyName.Substring("blendShape.".Length)) ?? -1;
                if (index < 0) return false;
                reads.Add((mesh, index, curve));
            }
            bool observed = false;
            foreach (float fraction in Fractions)
            {
                var time = Mathf.Min(clip.length * fraction, clip.length - .00001f);
                foreach (var (mesh, index, _) in reads) mesh.SetBlendShapeWeight(index, -1f);
                clip.SampleAnimation(target.Model, time);
                foreach (var (mesh, index, curve) in reads)
                {
                    float value = mesh.GetBlendShapeWeight(index);
                    if (Mathf.Abs(value - curve.Evaluate(time)) > .1f) return false;
                    observed |= value > .1f;
                }
            }
            return observed;
        }

        static void Save(AnimationClip clip, string path, JObject row, IEnumerable<string> outfits, JArray entries)
        {
            var previous = AssetDatabase.LoadAssetAtPath<AnimationClip>(path);
            if (previous == null) AssetDatabase.CreateAsset(clip, path);
            else
            {
                EditorUtility.CopySerialized(clip, previous);
                EditorUtility.SetDirty(previous);
                AssetDatabase.SaveAssetIfDirty(previous);
                Object.DestroyImmediate(clip);
            }
            var binding = new JObject
            {
                ["sourceId"] = row["sourceId"].DeepClone(), ["type"] = row["type"].DeepClone(),
                ["sourceBundle"] = row["sourceBundle"].DeepClone(), ["sourcePathId"] = row["sourcePathId"].DeepClone(),
                ["sourceClipName"] = row["sourceClipName"].DeepClone(), ["clipPath"] = path,
                ["outfitIds"] = JArray.FromObject(outfits), ["advReferences"] = row["advReferences"].DeepClone()
            };
            if (row["family"] != null)
            {
                binding["family"] = row["family"].DeepClone();
                binding["inlineWeights"] = row["inlineWeights"].DeepClone();
                binding["advSources"] = row["advSources"].DeepClone();
            }
            entries.Add(binding);
        }
    }
}
