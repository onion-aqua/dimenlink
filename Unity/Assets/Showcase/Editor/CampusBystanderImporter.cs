using System.IO;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class CampusBystanderImporter
    {
        const string Source = "Assets/ShowcaseBystanderSource";
        const string Generated = "Assets/ShowcaseGenerated/Bystanders";
        const string LibraryPath = "Assets/Resources/Showcase/Bystanders.asset";
        const string Idle = "mot_prod_chr_cmmn_backidle-ac-001_pose";
        const string Breathing = "mot_all_chr_cmn_idle-001-add_lp_b";
        const string Walk = "mot_all_chr_cmmn_walk-001_lp";
        static readonly string[] Roles = { "school0", "school1", "female0", "male0" };

        [MenuItem("Campus/Import Campus Bystanders")]
        public static void Import()
        {
            Directory.CreateDirectory(Generated);
            AssetDatabase.Refresh();
            var idleBundle = AssetBundle.LoadFromFile(Path.GetFullPath($"{Source}/{Idle}.bytes"));
            var walkBundle = AssetBundle.LoadFromFile(Path.GetFullPath($"Assets/ShowcaseWardrobeSource/Motions/{Walk}.bytes"));
            var breathingBundle = AssetBundle.LoadFromFile(Path.GetFullPath(
                "Assets/ShowcaseInteractionSource/Idle/OriginalIdleLoops.bytes"));
            try
            {
                var idle = idleBundle?.LoadAsset<AnimationClip>(Idle + "_b");
                var walk = walkBundle?.LoadAsset<AnimationClip>(Walk + "_b");
                var breathing = breathingBundle?.LoadAsset<AnimationClip>(Breathing);
                if (idle == null || walk == null || breathing == null)
                    throw new InvalidDataException("Missing original bystander motion.");
                var models = new CampusBystanderLibrary.Model[Roles.Length];
                var shader = Shader.Find("Campus/ShowcaseActor");
                var report = new ShowcaseCharacterImporter.ValidationReport();
                for (int index = 0; index < Roles.Length; index++)
                {
                    string role = Roles[index];
                    var source = JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(
                        File.ReadAllText($"{Source}/Characters/{role}/character.json"));
                    var prefab = ShowcaseCharacterImporter.ImportCharacter(source, shader, null, report,
                        Generated, Source, Generated);
                    var instance = Object.Instantiate(prefab);
                    instance.name = role;
                    try
                    {
                        using var rig = new ShowcaseReactionImporter.BakeRig(instance, source);
                        foreach (var skin in prefab.GetComponentsInChildren<SkinnedMeshRenderer>())
                        {
                            var material = skin.sharedMaterial;
                            material.EnableKeyword("_CAMPUS_BYSTANDER_DIFFUSE");
                            EditorUtility.SetDirty(material);
                        }
                        models[index] = new CampusBystanderLibrary.Model
                        {
                            prefab = prefab,
                            idle = SaveClip(ShowcaseReactionImporter.BakeWardrobeIdle(rig, idle, breathing, null),
                                $"{Generated}/{role}/Idle.anim"),
                            walk = SaveClip(ShowcaseReactionImporter.BakeStoryBody(rig, walk),
                                $"{Generated}/{role}/Walk.anim")
                        };
                    }
                    finally { Object.DestroyImmediate(instance); }
                }
                var library = AssetDatabase.LoadAssetAtPath<CampusBystanderLibrary>(LibraryPath);
                if (library == null)
                {
                    library = ScriptableObject.CreateInstance<CampusBystanderLibrary>();
                    AssetDatabase.CreateAsset(library, LibraryPath);
                }
                library.models = models;
                EditorUtility.SetDirty(library);
                AssetDatabase.SaveAssets();
                Debug.Log($"CAMPUS_BYSTANDER_IMPORT models={report.characters} triangles={report.triangles} restError={report.maxRestError:F5}");
            }
            finally
            {
                idleBundle?.Unload(true);
                walkBundle?.Unload(true);
                breathingBundle?.Unload(true);
            }
        }

        static AnimationClip SaveClip(AnimationClip clip, string path)
        {
            foreach (var binding in AnimationUtility.GetCurveBindings(clip))
            {
                var curve = AnimationUtility.GetEditorCurve(clip, binding);
                if (curve.length > 2)
                    AnimationUtility.SetEditorCurve(clip, binding, Simplify(curve));
            }
            var existing = AssetDatabase.LoadAssetAtPath<AnimationClip>(path);
            if (existing == null)
            {
                AssetDatabase.CreateAsset(clip, path);
                return clip;
            }
            EditorUtility.CopySerialized(clip, existing);
            Object.DestroyImmediate(clip);
            EditorUtility.SetDirty(existing);
            return existing;
        }

        static AnimationCurve Simplify(AnimationCurve curve)
        {
            const float tolerance = .0018f;
            var keys = curve.keys;
            var kept = new System.Collections.Generic.List<Keyframe>();
            Subdivide(0, keys.Length - 1);
            kept.Add(keys[^1]);
            for (int i = 0; i < kept.Count; i++)
            {
                var key = kept[i];
                key.inTangent = i > 0 ? Slope(kept[i - 1], key) : 0f;
                key.outTangent = i + 1 < kept.Count ? Slope(key, kept[i + 1]) : 0f;
                kept[i] = key;
            }
            return new AnimationCurve(kept.ToArray());

            static float Slope(Keyframe a, Keyframe b) => (b.value - a.value) / (b.time - a.time);

            void Subdivide(int start, int end)
            {
                float max = tolerance;
                int split = -1;
                float slope = Slope(keys[start], keys[end]);
                for (int i = start + 1; i < end; i++)
                {
                    float delta = Mathf.Abs(keys[i].value - keys[start].value - slope * (keys[i].time - keys[start].time));
                    if (delta <= max) continue;
                    max = delta;
                    split = i;
                }
                if (split < 0) kept.Add(keys[start]);
                else
                {
                    Subdivide(start, split);
                    Subdivide(split, end);
                }
            }
        }
    }
}
