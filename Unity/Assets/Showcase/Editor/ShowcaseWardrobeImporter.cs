using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Showcase.Editor
{
    public static class ShowcaseWardrobeImporter
    {
        const string Source = "Assets/ShowcaseWardrobeSource/";
        const string Generated = "Assets/ShowcaseGenerated/Wardrobe/";
        const string Resources = "Assets/Resources/Showcase/Wardrobe/";
        const string CharacterSources = "Assets/ShowcaseSource/";
        const string CharacterMotion = "mot_dress_chr_cmmn_";
        const string Walk = "mot_all_chr_cmmn_walk-001_lp";
        static readonly string[] Changes = { "b", "ac", "d" };
        static readonly string[] Reveals = { "001", "002" };
        static readonly string[] IdlePoses = { "a-003", "ac-001", "ac-002", "ac-004", "b-003", "bd-001", "bd-002", "c-003", "d-003" };

        [Serializable] sealed class VoiceSources { public VoiceSource[] voices; }
        [Serializable] sealed class VoiceSource { public string characterId, sourceId, file; }
        [Serializable] sealed class CharacterActs { public CharacterActSource[] characters; }
        [Serializable] sealed class CharacterActSource { public string id, rig, changing, reveal; }
        [Serializable] sealed class LegacyRigSource : ShowcaseCharacterImporter.CharacterSource
        {
            public string faceName;
            public string[] faceShapes;
        }

        [MenuItem("Campus/Import Dressing Room Performance")]
        public static void Import()
        {
            Directory.CreateDirectory(Generated);
            AssetDatabase.Refresh();
            using var motions = new MotionSources();
            var performance = ScriptableObject.CreateInstance<WardrobePerformance>();
            performance.outfits = ImportOutfits(motions);
            performance.voices = ImportVoices();
            performance.characterActs = BakeFallbackActs(performance.outfits, motions);
            var saved = Save(performance, Generated + "Performance.asset");
            ImportCameraTracks();
            ImportSceneActs();
            Debug.Log($"WARDROBE_IMPORT {saved.outfits.Length} outfits, {saved.voices.Length} original voices.");
        }

        [MenuItem("Campus/Import Dressing Room Character Acts")]
        public static void ImportCharacterActs()
        {
            AssetDatabase.Refresh();
            var performance = AssetDatabase.LoadAssetAtPath<WardrobePerformance>(Generated + "Performance.asset");
            if (performance == null) throw new InvalidDataException("Import dressing-room performance first.");
            using var motions = new MotionSources();
            foreach (var entry in BuiltInEntries())
            {
                var outfit = Array.Find(performance.outfits, candidate => candidate.id == entry.id);
                var prefab = AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/" + entry.resourcePath + ".prefab");
                var model = Object.Instantiate(prefab);
                model.name = entry.id;
                try
                {
                    var source = ReadCharacter(CharacterSources, entry.id);
                    using var rig = new ShowcaseReactionImporter.BakeRig(model, source);
                    float floor = SampleToeFloor(rig, outfit.idle);
                    BakeCharacterAct(outfit, rig, motions, Generated + entry.id + "-", floor);
                }
                finally { Object.DestroyImmediate(model); }
            }
            performance.characterActs = BakeFallbackActs(performance.outfits, motions);
            EditorUtility.SetDirty(performance);
            AssetDatabase.SaveAssets();
            Debug.Log($"WARDROBE_CHARACTER_ACTS {performance.outfits.Length} outfits, {performance.characterActs.Length} roles.");
        }

        [MenuItem("Campus/Import Dressing Room Camera Tracks")]
        public static void ImportCameraTracks()
        {
            Directory.CreateDirectory(Generated);
            string[] properties = { "m_LocalPosition.x", "m_LocalPosition.y", "m_LocalPosition.z",
                "m_LocalRotation.x", "m_LocalRotation.y", "m_LocalRotation.z", "m_LocalRotation.w",
                "m_LocalScale.x", "m_LocalScale.y", "m_LocalScale.z", "field of view" };
            foreach (var variant in Changes)
            {
                string name = "mot_dress_change-" + variant + "-001_in";
                var source = JObject.Parse(File.ReadAllText(Source + "Motions/" + name + "_cam.json"));
                var times = source["times"].Values<float>().ToArray();
                var clip = new AnimationClip { name = name + "_c", frameRate = 60 };
                for (int channel = 0; channel < properties.Length; channel++)
                {
                    AnimationUtility.SetEditorCurve(clip, EditorCurveBinding.FloatCurve("",
                        channel == properties.Length - 1 ? typeof(Camera) : typeof(Transform), properties[channel]),
                        Curve(times, source["curves"][channel]));
                }
                clip.EnsureQuaternionContinuity();
                Save(clip, Generated + name + "-camera.anim");
            }
            AssetDatabase.SaveAssets();
            Debug.Log($"WARDROBE_CAMERAS {Changes.Length} editor camera tracks.");
        }

        [MenuItem("Campus/Import Dressing Room Scene Acts")]
        public static void ImportSceneActs()
        {
            var performance = AssetDatabase.LoadAssetAtPath<WardrobePerformance>(Generated + "Performance.asset");
            var changeActs = Changes.Select(variant => SceneAct("change-" + variant + "-001_in",
                ReadCameraTrack(variant)));
            var reveals = Reveals.Select(variant => SceneAct("changefinish-" + variant + "_in", null));
            performance.sceneActs = changeActs.Concat(reveals).ToArray();
            performance.cloth = AssetDatabase.LoadAssetAtPath<AudioClip>(Source + "Voices/sud_se_adv_cloth-01.wav");
            EditorUtility.SetDirty(performance);
            AssetDatabase.SaveAssets();
            Debug.Log($"WARDROBE_SCENE_ACTS {performance.sceneActs.Length} source paths.");
        }

        static WardrobePerformance.SceneAct SceneAct(string name, WardrobePerformance.CameraTrack camera)
        {
            string id = CharacterMotion + name;
            var data = JObject.Parse(File.ReadAllText(Source + "Motions/" + id + "-root.json"));
            var times = data["times"].Values<float>().ToArray();
            return new WardrobePerformance.SceneAct
            {
                sourceId = id,
                x = Curve(times, data["x"]),
                z = Curve(times, data["z"]),
                camera = camera
            };
        }

        static WardrobePerformance.CameraTrack ReadCameraTrack(string variant)
        {
            var data = JObject.Parse(File.ReadAllText(Source + "Motions/mot_dress_change-" + variant + "-001_in_cam.json"));
            var times = data["times"].Values<float>().ToArray();
            var curves = data["curves"];
            return new WardrobePerformance.CameraTrack
            {
                x = Curve(times, curves[0]),
                y = Curve(times, curves[1]),
                z = Curve(times, curves[2]),
                qx = Curve(times, curves[3]),
                qy = Curve(times, curves[4]),
                qz = Curve(times, curves[5]),
                qw = Curve(times, curves[6]),
                fieldOfView = Curve(times, curves[10])
            };
        }

        static AnimationCurve Curve(float[] times, JToken channel)
        {
            var values = channel.Values<float>().ToArray();
            var keys = times.Select((time, i) => new Keyframe(time, values[i],
                i == 0 ? 0 : (values[i] - values[i - 1]) / (time - times[i - 1]),
                i + 1 == times.Length ? 0 : (values[i + 1] - values[i]) / (times[i + 1] - time))).ToArray();
            return new AnimationCurve(keys);
        }

        static AnimationClip ReadMotion(string bundleName, string clipName)
        {
            var bundle = AssetBundle.LoadFromFile(Path.GetFullPath(Source + "Motions/" + bundleName + ".bytes"));
            if (bundle == null) throw new InvalidDataException("Cannot read wardrobe motion " + bundleName);
            var clip = bundle.LoadAsset<AnimationClip>(clipName);
            bundle.Unload(false);
            if (clip == null || !clip.humanMotion || clip.length <= 0f)
                throw new InvalidDataException("Missing wardrobe track " + clipName);
            Debug.Log($"WARDROBE_MOTION {clip.name} {clip.length:F2}s");
            return clip;
        }

        internal sealed class MotionSources : IDisposable
        {
            readonly Dictionary<string, AnimationClip> body = new();
            readonly Dictionary<string, JObject> faces = new();
            readonly CharacterActs acts = JsonUtility.FromJson<CharacterActs>(File.ReadAllText(Source + "character-acts.json"));
            AssetBundle idleLoopBundle;

            internal (string changing, string reveal) CharacterAct(string role)
            {
                var entry = Array.Find(acts.characters, item => item.id == role);
                return (entry?.changing, entry?.reveal);
            }

            internal IEnumerable<(string role, string rig)> LegacyRigs => acts.characters
                .Where(item => !string.IsNullOrEmpty(item.rig)).Select(item => (item.id, item.rig));

            internal AnimationClip Body(string name)
            {
                if (!body.TryGetValue(name, out var clip))
                    body.Add(name, clip = ReadMotion(name, name + "_b"));
                return clip;
            }

            internal JObject Face(string name)
            {
                if (!faces.TryGetValue(name, out var face))
                    faces.Add(name, face = JObject.Parse(File.ReadAllText(Source + "Motions/" + name + "-face.json")));
                return face;
            }

            internal AnimationClip IdleLoop
            {
                get
                {
                    const string path = "Assets/ShowcaseInteractionSource/Idle/OriginalIdleLoops.bytes";
                    if (idleLoopBundle == null) idleLoopBundle = AssetBundle.LoadFromFile(Path.GetFullPath(path));
                    var loop = idleLoopBundle?.LoadAsset<AnimationClip>("mot_all_chr_cmn_idle-001-add_lp_b");
                    if (loop == null || !loop.humanMotion)
                        throw new InvalidDataException("The shared wardrobe idle animation is unavailable.");
                    return loop;
                }
            }

            public void Dispose()
            {
                foreach (var clip in body.Values) Object.DestroyImmediate(clip);
                idleLoopBundle?.Unload(true);
            }
        }

        internal static void ImportContact(string id)
        {
            var performance = AssetDatabase.LoadAssetAtPath<WardrobePerformance>(Generated + "Performance.asset");
            if (performance == null) throw new InvalidDataException("Import dressing-room performance first.");
            var entry = BuiltInEntries().Single(outfit => outfit.id == id);
            int index = Array.FindIndex(performance.outfits, outfit => outfit.id == id);
            using var motions = new MotionSources();
            var outfit = ImportOutfit(entry, motions, index < 0 ? performance.outfits.Length : index);
            if (index < 0) performance.outfits = performance.outfits.Append(outfit).ToArray();
            else performance.outfits[index] = outfit;
            EditorUtility.SetDirty(performance);
            AssetDatabase.SaveAssets();
        }

        static WardrobePerformance.Outfit[] ImportOutfits(MotionSources motions) =>
            BuiltInEntries().Select((entry, index) => ImportOutfit(entry, motions, index)).ToArray();

        static WardrobePerformance.Outfit ImportOutfit(ShowcaseCharacter entry, MotionSources motions, int idleIndex)
        {
            var prefab = AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/" + entry.resourcePath + ".prefab");
            var model = Object.Instantiate(prefab);
            model.name = entry.id;
            try
            {
                var source = ReadCharacter(CharacterSources, entry.id);
                return BakeOutfit(source, model, Generated + entry.id + "-", motions, idleIndex);
            }
            finally { Object.DestroyImmediate(model); }
        }

        static IEnumerable<ShowcaseCharacter> BuiltInEntries() =>
            new[] { "Assets/Resources/Showcase/catalog.json", Resources + "catalog.json" }
                .SelectMany(path => JsonUtility.FromJson<ShowcaseCatalogData>(File.ReadAllText(path)).entries);

        static ShowcaseCharacterImporter.CharacterSource ReadCharacter(string root, string id) =>
            JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(File.ReadAllText(root + "Characters/" + id + "/character.json"));

        internal static WardrobePerformance.Outfit BakeOutfit(ShowcaseCharacterImporter.CharacterSource source,
            GameObject model, string pathPrefix, MotionSources motions, int idleIndex)
        {
            string role = source.id.Split('-')[0];
            var reaction = AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>(
                "Assets/Resources/Showcase/Interactions/" + role + ".asset");
            using var rig = new ShowcaseReactionImporter.BakeRig(model, source);
            string idleName = CharacterMotion + "idle-" + IdlePoses[idleIndex % IdlePoses.Length] + "_pose";
            var dressIdle = Save(ShowcaseReactionImporter.BakeWardrobeIdle(rig, motions.Body(idleName), motions.IdleLoop, reaction?.idle),
                pathPrefix + "dress-idle.anim");

            float toeFloor = SampleToeFloor(rig, dressIdle);

            WardrobePerformance.Motion Bake(string name, string file, bool loop = false) => new WardrobePerformance.Motion
            {
                sourceId = name,
                body = Save(ShowcaseReactionImporter.BakeWardrobe(rig, motions.Body(name), loop, toeFloor, motions.Face(name)),
                    pathPrefix + file + ".anim")
            };

            var changes = Changes.Select((variant, index) => Bake(CharacterMotion + "change-" + variant + "-001_in",
                index == 0 ? "change" : "change-" + variant)).ToArray();
            var reveals = Reveals.Select((variant, index) => Bake(CharacterMotion + "changefinish-" + variant + "_in",
                index == 0 ? "reveal" : "reveal-" + variant)).ToArray();
            var outfit = new WardrobePerformance.Outfit {
                id = source.id,
                idle = dressIdle,
                idlePoses = new[] { new WardrobePerformance.Motion { sourceId = idleName, body = dressIdle } },
                walk = Bake(Walk, "walk", true).body,
                changing = changes[0].body,
                reveal = reveals[0].body,
                changes = changes,
                reveals = reveals
            };
            BakeCharacterAct(outfit, rig, motions, pathPrefix, toeFloor);
            return outfit;
        }

        static float SampleToeFloor(ShowcaseReactionImporter.BakeRig rig, AnimationClip idle)
        {
            var skeleton = rig.Root.transform.Find("Root_Body");
            skeleton.name = "Skeleton";
            idle.SampleAnimation(rig.Root, 0f);
            skeleton.name = "Root_Body";
            return Mathf.Min(Find(rig.Root, "LeftToeBase").position.y, Find(rig.Root, "RightToeBase").position.y);
        }

        static void BakeCharacterAct(WardrobePerformance.Outfit outfit, ShowcaseReactionImporter.BakeRig rig,
            MotionSources motions, string pathPrefix, float floor)
        {
            var sources = motions.CharacterAct(outfit.id.Split('-')[0]);
            if (sources.changing == null) return;

            WardrobePerformance.Motion Bake(string name, string stage)
            {
                var clip = ShowcaseReactionImporter.BakeWardrobe(rig, motions.Body(name), false, floor, motions.Face(name), humanoidOnly: true);
                return new WardrobePerformance.Motion { sourceId = name, body = Save(clip, pathPrefix + "character-" + stage + ".anim") };
            }

            outfit.characterChange = Bake(sources.changing, "change");
            outfit.characterReveal = Bake(sources.reveal, "reveal");
        }

        static WardrobePerformance.CharacterAct[] BakeFallbackActs(WardrobePerformance.Outfit[] outfits, MotionSources motions)
        {
            var acts = outfits.GroupBy(outfit => outfit.id.Split('-')[0]).Select(group =>
            {
                var outfit = group.First();
                return new WardrobePerformance.CharacterAct { characterId = group.Key, changing = outfit.characterChange, reveal = outfit.characterReveal };
            }).ToList();
            foreach (var (role, rigId) in motions.LegacyRigs)
            {
                var source = JsonUtility.FromJson<LegacyRigSource>(File.ReadAllText(Source + "Rigs/" + rigId + ".json"));
                var model = new GameObject(rigId);
                Mesh faceMesh = null;
                try
                {
                    var skeleton = new GameObject("Skeleton").transform;
                    skeleton.SetParent(model.transform, false);
                    var bones = new Transform[source.bones.Length];
                    for (int i = 0; i < bones.Length; i++) bones[i] = new GameObject(source.bones[i].name).transform;
                    for (int i = 0; i < bones.Length; i++)
                    {
                        int parent = source.bones[i].parent;
                        bones[i].SetParent(parent < 0 ? skeleton : bones[parent], false);
                    }
                    faceMesh = new Mesh { vertices = new[] { Vector3.zero } };
                    var zero = new[] { Vector3.zero };
                    foreach (string shape in source.faceShapes) faceMesh.AddBlendShapeFrame(shape, 100, zero, null, null);
                    foreach (string meshName in new[] { source.faceName, "Outline_" + source.faceName })
                    {
                        var skin = new GameObject(meshName).AddComponent<SkinnedMeshRenderer>();
                        skin.transform.SetParent(model.transform, false);
                        skin.sharedMesh = faceMesh;
                    }
                    using var rig = new ShowcaseReactionImporter.BakeRig(model, source);
                    rig.RestoreRest();
                    float floor = Mathf.Min(Find(model, "LeftToeBase").position.y, Find(model, "RightToeBase").position.y);
                    var fallback = new WardrobePerformance.Outfit { id = rigId };
                    BakeCharacterAct(fallback, rig, motions, Generated + role + "-", floor);
                    acts.Add(new WardrobePerformance.CharacterAct { characterId = role, changing = fallback.characterChange, reveal = fallback.characterReveal });
                }
                finally
                {
                    Object.DestroyImmediate(model);
                    Object.DestroyImmediate(faceMesh);
                }
            }
            return acts.ToArray();
        }

        static WardrobePerformance.Voice[] ImportVoices()
        {
            var sources = JsonUtility.FromJson<VoiceSources>(File.ReadAllText(Source + "voices.json"));
            var voices = new List<WardrobePerformance.Voice>(Array.ConvertAll(sources.voices, source => new WardrobePerformance.Voice {
                characterId = source.characterId, sourceId = source.sourceId,
                clip = AssetDatabase.LoadAssetAtPath<AudioClip>(Source + source.file)
                    ?? throw new InvalidDataException("Missing wardrobe voice " + source.file)
            }));
            var options = JsonUtility.FromJson<ShowcaseCatalogData>(File.ReadAllText(Resources + "catalog.json"));
            foreach (var outfit in options.entries)
            {
                string character = outfit.id.Split('-')[0];
                if (voices.Exists(voice => voice.characterId == character)) continue;
                var profile = AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>(
                    "Assets/Resources/Showcase/Interactions/" + character + ".asset");
                if (profile.voices.Length == 0) continue;
                voices.Add(new WardrobePerformance.Voice { characterId = character,
                    sourceId = profile.voiceSourceIds[0], clip = profile.voices[0] });
            }
            return voices.ToArray();
        }

        static Transform Find(GameObject root, string name) =>
            Array.Find(root.GetComponentsInChildren<Transform>(), child => child.name == name)
            ?? throw new InvalidDataException("Missing room marker " + name);

        static T Save<T>(T asset, string path) where T : UnityEngine.Object
        {
            T previous = AssetDatabase.LoadAssetAtPath<T>(path);
            if (previous == null)
            {
                AssetDatabase.CreateAsset(asset, path);
                return asset;
            }
            EditorUtility.CopySerialized(asset, previous);
            UnityEngine.Object.DestroyImmediate(asset);
            EditorUtility.SetDirty(previous);
            return previous;
        }
    }
}
