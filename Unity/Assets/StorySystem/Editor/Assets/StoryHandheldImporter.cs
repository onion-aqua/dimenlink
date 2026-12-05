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
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    public static class StoryHandheldImporter
    {
        const string Output = "Assets/Resources/StorySystem/Handheld";
        const string Input = "../work/story-blocking-20261201";
        const string PhoneMotion = "mot_all_chr_cmmn_phone";
        const string MicrophoneMotion = "mot_all_chr_ttmr_oneoff-004_in";

        [MenuItem("Window/CampusShowcase/Import Original Story Handheld Props")]
        public static void Build()
        {
            var source = JObject.Parse(File.ReadAllText(Path.Combine(Input, "prop-source.json")));
            Directory.CreateDirectory(Output);
            AssetDatabase.Refresh();
            var characters = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath).entries
                .ToDictionary(entry => entry.id, StringComparer.Ordinal);
            var targets = new Dictionary<string, StoryOriginalPerformanceImporter.Target>();
            var audit = new JObject();
            try
            {
                foreach (string outfit in source["outfits"].Values<string>())
                    targets.Add(outfit, new StoryOriginalPerformanceImporter.Target(characters[outfit], includePhoneGrip: true));
                foreach (var entry in ((JObject)source["models"]).Properties())
                    ImportModel(entry.Name, entry.Value);
                foreach (string id in new[] { PhoneMotion + "on-001_in", PhoneMotion + "on-002_in",
                    PhoneMotion + "off-001_in", PhoneMotion + "show-001_in", PhoneMotion + "talk-001_lp",
                    MicrophoneMotion })
                {
                    bool microphone = id == MicrophoneMotion;
                    var selection = microphone ? targets.Where(pair => pair.Key.StartsWith("ttmr-")) : targets;
                    var reference = targets[microphone ? "ttmr-casl-0000" : "fktn-casl-0000"];
                    audit.Add(id, ImportMotion(id, source["clips"][id], selection, reference, source["anchors"]));
                }
            }
            finally
            {
                foreach (var target in targets.Values) target.Dispose();
            }
            File.WriteAllText(Path.Combine(Input, "prop-motion-samples.json"), audit.ToString(Formatting.Indented) + "\n");
            AssetDatabase.SaveAssets();
            Debug.Log($"STORY_HANDHELD_IMPORT models={source["models"].Count()} motions={audit.Count}");
        }

        static void ImportModel(string id, JToken row)
        {
            string folder = Output + "/" + id;
            Directory.CreateDirectory(folder);
            AssetDatabase.Refresh();
            var bundle = AssetBundle.LoadFromFile((string)row["path"]);
            if (bundle == null) throw new InvalidDataException("Cannot open story prop " + id);
            try
            {
                var prop = bundle.LoadAsset<GameObject>((string)row["address"]);
                var sourceRenderer = prop.GetComponentInChildren<MeshRenderer>(true);
                var sourceMesh = sourceRenderer.GetComponent<MeshFilter>().sharedMesh;
                var mesh = Save(Object.Instantiate(sourceMesh), folder + "/mesh.asset");
                var material = ImportMaterial(sourceRenderer.sharedMaterial, id, folder);
                var display = new GameObject(id);
                try
                {
                    var geometry = new GameObject(sourceRenderer.name);
                    geometry.transform.SetParent(display.transform, false);
                    var original = sourceRenderer.transform;
                    geometry.transform.SetLocalPositionAndRotation(original.localPosition, original.localRotation);
                    geometry.transform.localScale = original.localScale;
                    geometry.AddComponent<MeshFilter>().sharedMesh = mesh;
                    geometry.AddComponent<MeshRenderer>().sharedMaterial = material;
                    PrefabUtility.SaveAsPrefabAsset(display, folder + "/model.prefab");
                    Debug.Log($"STORY_HANDHELD_MODEL id={id} vertices={mesh.vertexCount} size={mesh.bounds.size:F3}");
                }
                finally { Object.DestroyImmediate(display); }
            }
            finally { bundle.Unload(true); }
        }

        static Material ImportMaterial(Material source, string id, string folder)
        {
            var result = new Material(Shader.Find("Campus/ShowcaseActor"));
            var properties = new SerializedObject(source).FindProperty("m_SavedProperties");
            var floats = properties.FindPropertyRelative("m_Floats");
            for (int i = 0; i < floats.arraySize; i++)
            {
                var item = floats.GetArrayElementAtIndex(i);
                string name = item.FindPropertyRelative("first").stringValue;
                if (result.HasProperty(name)) result.SetFloat(name, item.FindPropertyRelative("second").floatValue);
            }
            var colors = properties.FindPropertyRelative("m_Colors");
            for (int i = 0; i < colors.arraySize; i++)
            {
                var item = colors.GetArrayElementAtIndex(i);
                string name = item.FindPropertyRelative("first").stringValue;
                if (result.HasProperty(name)) result.SetVector(name, (Vector4)item.FindPropertyRelative("second").colorValue);
            }
            var maps = properties.FindPropertyRelative("m_TexEnvs");
            var copied = new HashSet<string>(StringComparer.Ordinal);
            for (int i = 0; i < maps.arraySize; i++)
            {
                var item = maps.GetArrayElementAtIndex(i);
                string name = item.FindPropertyRelative("first").stringValue;
                var data = item.FindPropertyRelative("second");
                if (!result.HasProperty(name) ||
                    data.FindPropertyRelative("m_Texture").objectReferenceValue is not Texture2D texture) continue;
                result.SetTexture(name, ImportTexture(texture, id, name, folder));
                result.SetTextureScale(name, data.FindPropertyRelative("m_Scale").vector2Value);
                result.SetTextureOffset(name, data.FindPropertyRelative("m_Offset").vector2Value);
                copied.Add(name);
            }
            if (copied.Count == 0) throw new InvalidDataException("Missing original prop textures " + source.name);
            ShowcaseActorMaterials.ConfigureSurface(result, copied.Contains);
            return Save(result, folder + "/surface.mat");
        }

        static Texture2D ImportTexture(Texture2D original, string id, string property, string folder)
        {
            string path = folder + "/" + property + ".png";
            File.Copy(Path.Combine(Input, "prop-textures", id, original.name + ".png"), path, true);
            AssetDatabase.ImportAsset(path, ImportAssetOptions.ForceSynchronousImport);
            var importer = (TextureImporter)AssetImporter.GetAtPath(path);
            bool ramp = property == "_RampMap";
            importer.sRGBTexture = new SerializedObject(original).FindProperty("m_ColorSpace").intValue == 1;
            importer.alphaSource = TextureImporterAlphaSource.FromInput;
            importer.mipmapEnabled = !ramp && original.mipmapCount > 1;
            importer.npotScale = TextureImporterNPOTScale.None;
            importer.wrapMode = original.wrapMode;
            importer.filterMode = original.filterMode;
            importer.textureCompression = ramp ? TextureImporterCompression.Uncompressed : TextureImporterCompression.CompressedHQ;
            var android = importer.GetPlatformTextureSettings("Android");
            android.overridden = true;
            android.format = ramp ? TextureImporterFormat.RGBA32 : TextureImporterFormat.ETC2_RGBA8;
            importer.SetPlatformTextureSettings(android);
            importer.SaveAndReimport();
            return AssetDatabase.LoadAssetAtPath<Texture2D>(path);
        }

        static JObject ImportMotion(string id, JToken row,
            IEnumerable<KeyValuePair<string, StoryOriginalPerformanceImporter.Target>> targets,
            StoryOriginalPerformanceImporter.Target reference, JToken anchors)
        {
            var bundle = AssetBundle.LoadFromFile((string)row["path"]);
            if (bundle == null) throw new InvalidDataException("Cannot open story prop motion " + id);
            try
            {
                var native = bundle.LoadAllAssets<AnimationClip>().Single(clip => clip.name == (string)row["body"]);
                var constraint = row["constraints"].Single();
                string grip = (string)constraint["constraintTargets"].Single();
                var phoneGrip = (string)constraint["prop"] == "Prop_Smartphone" ? reference.SourceBones[grip] : null;
                var clip = ShowcaseReactionImporter.BakeStoryGesture(reference.Rig, native, id, native.isLooping, phoneGrip);
                var paths = AnimationUtility.GetCurveBindings(clip).Select(binding => binding.path).Distinct().ToArray();
                var verified = new JArray();
                foreach (var pair in targets)
                {
                    var (error, _, _, changed) = StoryOriginalPerformanceImporter.CheckBody(native, clip, paths, pair.Value);
                    string parent = (string)anchors[pair.Key]?[grip]?["parent"];
                    if (changed && error <= 13f && pair.Value.SourceBones.ContainsKey(parent))
                        verified.Add(pair.Key);
                }
                if (verified.Count == 0) throw new InvalidDataException("No character rig supports " + id);
                clip = Save(clip, Output + "/" + id + ".anim");
                var samples = new JArray();
                var bones = reference.Model.GetComponentsInChildren<Transform>(true).ToDictionaryByName();
                var right = bones["RightHand"];
                var left = bones["LeftHand"];
                var head = bones["Head"];
                for (int i = 0; i <= Mathf.CeilToInt(clip.length * 10); i++)
                {
                    float time = Mathf.Min(i * .1f, clip.length - .00001f);
                    clip.SampleAnimation(reference.Model, time);
                    samples.Add(JObject.FromObject(new
                    {
                        time, right = Coordinates(right.position), left = Coordinates(left.position),
                        head = Coordinates(head.position)
                    }));
                }
                Debug.Log($"STORY_HANDHELD_MOTION id={id} length={clip.length:F3} grip={grip} outfits={verified.Count}");
                return new JObject { ["sourceClip"] = native.name, ["grip"] = grip, ["length"] = clip.length,
                    ["outfits"] = verified, ["samples"] = samples };
            }
            finally { bundle.Unload(true); }
        }

        static float[] Coordinates(Vector3 vector) => new[] { vector.x, vector.y, vector.z };

        static Dictionary<string, Transform> ToDictionaryByName(this Transform[] bones) =>
            bones.GroupBy(bone => bone.name).ToDictionary(group => group.Key, group => group.First());

        static T Save<T>(T asset, string path) where T : Object
        {
            var prior = AssetDatabase.LoadAssetAtPath<T>(path);
            if (prior == null)
            {
                AssetDatabase.CreateAsset(asset, path);
                return asset;
            }
            EditorUtility.CopySerialized(asset, prior);
            EditorUtility.SetDirty(prior);
            Object.DestroyImmediate(asset);
            return prior;
        }
    }
}
