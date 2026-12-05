using System;
using System.IO;
using System.Linq;
using Campus.Showcase.Editor;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    internal static class StoryGoldenMotionImporter
    {
        const string InputRoot = "Assets/StorySystem/Editor/Assets/LocalInputs";
        const string OutputRoot = "Assets/StorySystem/Imported/LocalAssets";
        const string DualInputs = InputRoot + "/DualSample";
        internal const string DualOutput = OutputRoot + "/DualSample";

        internal static JArray DualBindings()
        {
            string path = DualInputs + "/bindings.json";
            return File.Exists(path) ? (JArray)JObject.Parse(File.ReadAllText(path))["entries"] : new JArray();
        }

        internal static string DualAssetPath(JToken binding)
        {
            string type = (string)binding["type"];
            if (type is "voice" or "background")
                return DualOutput + "/" + (string)binding["inputFile"];
            return DualOutput + "/" + (string)binding["outfitId"] + "/" + (string)binding["id"] + ".anim";
        }

        internal static void Import()
        {
            ImportSingleActorSample();
            ImportDualActorMotions();
        }

        static void ImportSingleActorSample()
        {
            string samplePath = InputRoot + "/sample-motion.json";
            if (!File.Exists(samplePath)) return;
            var sample = JObject.Parse(File.ReadAllText(samplePath));
            string outfit = (string)sample["outfitId"];
            string bodyPath = OutputRoot + "/" + (string)sample["bodyId"] + ".anim";
            string facePath = OutputRoot + "/" + (string)sample["faceId"] + ".anim";
            var prefab = Resources.Load<GameObject>("Showcase/Characters/" + outfit);
            if (prefab == null)
                throw new InvalidDataException("Missing story actor prefab " + outfit);
            if (AssetDatabase.LoadAssetAtPath<AnimationClip>(bodyPath) == null)
                ImportBody(prefab, outfit, InputRoot + "/turn-005-body.bytes", (string)sample["bodyAddress"], bodyPath);
            if (AssetDatabase.LoadAssetAtPath<AnimationClip>(facePath) == null)
                ImportFace(prefab, InputRoot + "/yowaki1-egao1-face.json", facePath);
        }

        static void ImportDualActorMotions()
        {
            var motions = DualBindings().Where(binding => (string)binding["type"] is "body_motion" or "face_motion").ToArray();
            bool created = false;
            foreach (string folder in motions.Select(binding => Path.GetDirectoryName(DualAssetPath(binding))).Distinct())
            {
                if (Directory.Exists(folder)) continue;
                Directory.CreateDirectory(folder);
                created = true;
            }
            if (created) AssetDatabase.Refresh();
            foreach (var binding in motions)
            {
                string path = DualAssetPath(binding);
                if (AssetDatabase.LoadAssetAtPath<AnimationClip>(path) != null) continue;
                string outfit = (string)binding["outfitId"];
                var prefab = Resources.Load<GameObject>("Showcase/Characters/" + outfit);
                if (prefab == null)
                    throw new InvalidDataException("Missing story actor prefab " + outfit);
                string input = DualInputs + "/" + (string)binding["inputFile"];
                if ((string)binding["type"] == "body_motion")
                    ImportBody(prefab, outfit, input, (string)binding["address"], path);
                else
                    ImportFace(prefab, input, path);
            }
        }

        static void ImportBody(GameObject prefab, string outfit, string input, string address, string path)
        {
            string sourcePath = "Assets/ShowcaseSource/Characters/" + outfit + "/character.json";
            var source = JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(File.ReadAllText(sourcePath));
            var bundle = AssetBundle.LoadFromFile(Path.GetFullPath(input));
            if (bundle == null) throw new InvalidDataException("Could not load the local original body bundle.");
            GameObject actor = null;
            try
            {
                var native = bundle.LoadAsset<AnimationClip>(address);
                if (native == null || !native.humanMotion)
                    throw new InvalidDataException("The indexed story body clip has no Humanoid binding: " + address);
                actor = Object.Instantiate(prefab);
                actor.hideFlags = HideFlags.HideAndDontSave;
                using var rig = new ShowcaseReactionImporter.BakeRig(actor, source);
                var clip = ShowcaseReactionImporter.BakeStoryBody(rig, native);
                AssetDatabase.CreateAsset(clip, path);
            }
            finally
            {
                if (actor != null) Object.DestroyImmediate(actor);
                bundle.Unload(true);
            }
        }

        static void ImportFace(GameObject prefab, string input, string path)
        {
            var sample = JObject.Parse(File.ReadAllText(input));
            var times = sample["times"].Values<float>().ToArray();
            var renderers = prefab.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Where(renderer => renderer.sharedMesh != null && renderer.sharedMesh.blendShapeCount >= 84).ToArray();
            if (renderers.Length == 0)
                throw new InvalidDataException("The story actor has no original face weight bindings.");
            var clip = new AnimationClip { name = Path.GetFileNameWithoutExtension(path), frameRate = 60 };
            foreach (var channel in sample["weights"])
            {
                int index = (int)channel["index"];
                var weights = channel["values"].Values<float>().ToArray();
                if (weights.Length != times.Length || weights.Any(value => !float.IsFinite(value)))
                    throw new InvalidDataException("Invalid original face curve at blend shape " + index);
                var keys = weights.Select((value, frame) => new Keyframe(times[frame],
                    Mathf.Clamp(value, 0f, 100f))).ToArray();
                foreach (var renderer in renderers)
                {
                    string rendererPath = AnimationUtility.CalculateTransformPath(renderer.transform, prefab.transform);
                    string name = renderer.sharedMesh.GetBlendShapeName(index);
                    var binding = EditorCurveBinding.FloatCurve(rendererPath, typeof(SkinnedMeshRenderer), "blendShape." + name);
                    AnimationUtility.SetEditorCurve(clip, binding, new AnimationCurve(keys));
                }
            }
            AssetDatabase.CreateAsset(clip, path);
        }
    }
}
