using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using Campus.Showcase;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using CompressionLevel = System.IO.Compression.CompressionLevel;
using Object = UnityEngine.Object;

namespace Campus.Showcase.Editor
{
    public static class WardrobePackExporter
    {
        const string StageVariable = "DIMENLINK_WARDROBE_STAGE";
        const string OutputVariable = "DIMENLINK_WARDROBE_PACKS";
        const string RolesVariable = "DIMENLINK_WARDROBE_ROLES";

        [Serializable]
        sealed class PackCatalog
        {
            public string role;
            public ShowcaseCharacter[] entries;
        }

        [Serializable]
        sealed class MobileTexture
        {
            public int width, height, format, mips;
        }

        public static void Build()
        {
            string prepared = Environment.GetEnvironmentVariable(StageVariable);
            string output = Environment.GetEnvironmentVariable(OutputVariable);
            string rolesArgument = Environment.GetEnvironmentVariable(RolesVariable) ?? "";
            var roles = rolesArgument.Split(',', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
            var outfitIds = (Environment.GetEnvironmentVariable("DIMENLINK_WARDROBE_OUTFITS") ?? "")
                .Split(',', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
            if (!Directory.Exists(prepared) || string.IsNullOrEmpty(output))
                throw new InvalidOperationException($"Set {StageVariable} and {OutputVariable}.");
            Directory.CreateDirectory(output);
            var source = Path.Combine(prepared, "ShowcaseSource");
            var catalog = JsonUtility.FromJson<ShowcaseCharacterImporter.SourceCatalog>(
                File.ReadAllText(Path.Combine(source, "wardrobe-source.json")));
            var preparedRows = JArray.Parse(File.ReadAllText(Path.Combine(prepared, "prepare-report.json")));
            var faces = preparedRows.Where(row => row["parts"] != null)
                .ToDictionary(row => (string)row["id"], row => (string)row["parts"]["face"]);
            var shader = Shader.Find("Campus/ShowcaseActor");
            var outline = Shader.Find("Campus/ShowcaseOutline");
            if (shader == null || outline == null) throw new InvalidOperationException("Wardrobe shaders are unavailable.");
            using var motions = new ShowcaseWardrobeImporter.MotionSources();
            var builtIn = new HashSet<string>();
            foreach (string path in new[] { "Assets/Resources/Showcase/catalog.json", "Assets/Resources/Showcase/Wardrobe/catalog.json" })
                foreach (var entry in JsonUtility.FromJson<ShowcaseCatalogData>(File.ReadAllText(path)).entries)
                    builtIn.Add(entry.id);
            var exported = new List<object>();
            var failures = new List<object>();
            var groups = catalog.characters.Where(entry => !builtIn.Contains(entry.id) &&
                (outfitIds.Count == 0 || outfitIds.Contains(entry.id))).GroupBy(entry => entry.id.Split('-')[0]);
            try
            {
                foreach (var group in groups)
                {
                    if (roles.Count > 0 && !roles.Contains(group.Key)) continue;
                    var models = group.Select(entry => JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(
                        File.ReadAllText(Path.Combine(source, entry.file)))).ToArray();
                    string staging = AssetDatabase.GenerateUniqueAssetPath("Assets/WardrobePackStaging");
                    string scratch = Path.Combine(output, "unity-" + group.Key);
                    Directory.CreateDirectory(scratch);
                    Directory.CreateDirectory(staging + "/Prefabs");
                    try
                    {
                        var entries = new List<ShowcaseCharacter>();
                        var assets = new List<string>();
                        var report = new ShowcaseCharacterImporter.ValidationReport();
                        foreach (var model in models)
                        {
                            foreach (var mesh in model.meshes) CopyPrepared(source, staging, mesh.file);
                            CopyPrepared(prepared, staging, "Physics/" + model.id + ".json");
                        }
                        Directory.CreateDirectory(staging + "/Textures");
                        AssetDatabase.Refresh();
                        StageTextures(models, source, staging, prepared);
                        ShowcaseCharacterImporter.ConfigureTextures(models, staging, mobilePack: true);
                        foreach (var model in models)
                        {
                            try
                            {
                                var prefab = ShowcaseCharacterImporter.ImportCharacter(model, shader, outline, report,
                                    staging + "/Prefabs", staging, staging + "/Generated");
                                string folder = staging + "/Generated/" + model.id;
                                var physics = ScriptableObject.CreateInstance<ShowcaseOriginalPhysicsProfile>();
                                physics.outfitId = model.id;
                                physics.characterId = group.Key;
                                physics.originalConfiguration = AssetDatabase.LoadAssetAtPath<TextAsset>(staging + "/Physics/" + model.id + ".json");
                                if (physics.originalConfiguration == null) throw new InvalidDataException("Physics data is unavailable.");
                                AssetDatabase.CreateAsset(physics, folder + "/Physics.asset");
                                ValidatePhysics(prefab, physics);
                                var instance = Object.Instantiate(prefab);
                                instance.name = model.id;
                                WardrobePerformance.Outfit animation;
                                try { animation = ShowcaseWardrobeImporter.BakeOutfit(model, instance, folder + "/", motions, entries.Count); }
                                finally { Object.DestroyImmediate(instance); }
                                var packed = ScriptableObject.CreateInstance<WardrobePackedOutfit>();
                                packed.prefab = prefab;
                                packed.physics = physics;
                                packed.faceDetails = BuildFace(prefab, folder, prepared, faces[model.id], group.Key);
                                packed.performance = animation;
                                string asset = folder + "/Outfit.asset";
                                AssetDatabase.CreateAsset(packed, asset);
                                assets.Add(asset);
                                entries.Add(new ShowcaseCharacter { id = model.id, outfitId = model.id,
                                    displayName = model.displayName, height = model.height, previewOnly = true });
                            }
                            catch (Exception error)
                            {
                                failures.Add(new { id = model.id, reason = error.Message });
                                Debug.LogWarning("WARDROBE_SKIPPED " + model.id + " " + error.Message);
                            }
                        }
                        if (entries.Count == 0) continue;
                        AssetDatabase.SaveAssets();
                        var build = new AssetBundleBuild {
                            assetBundleName = "models.bundle",
                            assetNames = assets.ToArray(),
                            addressableNames = entries.Select(entry => entry.id).ToArray()
                        };
                        if (BuildPipeline.BuildAssetBundles(scratch, new[] { build },
                                BuildAssetBundleOptions.ChunkBasedCompression | BuildAssetBundleOptions.StrictMode,
                                BuildTarget.Android) == null)
                            throw new InvalidOperationException("Unable to build the wardrobe bundle for " + group.Key);
                        string path = Path.Combine(output, group.Key + ".wardrobe.zip");
                        WriteZip(path, scratch, prepared, new PackCatalog { role = group.Key, entries = entries.ToArray() });
                        exported.Add(new { role = group.Key, file = Path.GetFileName(path), outfits = entries.Select(entry => entry.id).ToArray() });
                        Debug.Log($"WARDROBE_PACK {group.Key} {entries.Count} outfits");
                    }
                    finally
                    {
                        AssetDatabase.DeleteAsset(staging);
                        foreach (string file in Directory.GetFiles(scratch)) File.Delete(file);
                        Directory.Delete(scratch);
                    }
                    WriteReport(output, exported, failures);
                }
            }
            finally
            {
                WriteReport(output, exported, failures);
            }
        }

        static void StageTextures(ShowcaseCharacterImporter.CharacterSource[] models, string source,
                                  string staging, string prepared)
        {
            var maps = models.SelectMany(model => model.materials).SelectMany(material => material.textures);
            foreach (var group in maps.GroupBy(map => map.file))
            {
                string key = Path.GetFileName(group.Key).Split('_')[0];
                string raw = Path.Combine(prepared, "PackedTextures", key);
                string spec = raw + ".json";
                if (!File.Exists(spec))
                {
                    CopyPrepared(source, staging, group.Key);
                    continue;
                }
                var format = JsonUtility.FromJson<MobileTexture>(File.ReadAllText(spec));
                var map = group.First();
                var texture = new Texture2D(format.width, format.height, (TextureFormat)format.format, format.mips, map.linear)
                {
                    name = map.sourceName,
                    filterMode = FilterMode.Bilinear,
                    wrapMode = map.name.Contains("Ramp") ? TextureWrapMode.Clamp : TextureWrapMode.Repeat
                };
                try
                {
                    texture.LoadRawTextureData(File.ReadAllBytes(raw + ".raw"));
                    texture.Apply(false, true);
                    string asset = Path.ChangeExtension(group.Key, ".asset");
                    AssetDatabase.CreateAsset(texture, staging + "/" + asset);
                    foreach (var slot in group) slot.file = asset;
                }
                catch (UnityException)
                {
                    Object.DestroyImmediate(texture);
                    CopyPrepared(source, staging, group.Key);
                }
            }
            AssetDatabase.Refresh();
        }

        static ShowcaseFaceDetailProfile BuildFace(GameObject prefab, string folder, string prepared, string face, string role)
        {
            string path = Path.Combine(prepared, "Faces", face + ".json");
            if (!File.Exists(path)) return null;
            var source = JObject.Parse(File.ReadAllText(path));
            var renderer = prefab.GetComponentsInChildren<SkinnedMeshRenderer>().First(r => r.sharedMesh.blendShapeCount >= 108);
            var mesh = renderer.sharedMesh;
            var template = AssetDatabase.LoadAssetAtPath<ShowcaseFaceDetailProfile>(
                "Assets/Resources/Showcase/FaceDetails/" + role + ".asset");
            if (template == null)
                template = AssetDatabase.LoadAssetAtPath<ShowcaseFaceDetailProfile>("Assets/Resources/Showcase/FaceDetails/fktn.asset");
            var profile = Object.Instantiate(template);
            profile.characterId = role;
            profile.name = face + "_FaceDetails";
            profile.eyeHighlightShapes = (source["eyeHighlights"] as JArray ?? new JArray()).Select(shape =>
                new ShowcaseFaceDetailProfile.EyeHighlightShape {
                    shapeName = mesh.GetBlendShapeName((int)shape["index"]), coefficient = (float)shape["value"]
                }).ToArray();
            string[] inputs = { "pitch", "absYaw", "yaw", "yaw" };
            var corrections = source["corrections"] as JArray ?? new JArray();
            profile.corrections = corrections.Select((keys, i) => new ShowcaseFaceDetailProfile.Correction {
                shapeName = mesh.GetBlendShapeName((int)source["indices"][i]),
                input = inputs[i],
                weight = new AnimationCurve(keys.Select(k => new Keyframe((float)k["time"], (float)k["value"],
                    (float)k["inSlope"], (float)k["outSlope"], (float)k["inWeight"], (float)k["outWeight"]) {
                    weightedMode = (WeightedMode)(int)k["weightedMode"]
                }).ToArray())
            }).ToArray();
            AssetDatabase.CreateAsset(profile, folder + "/Face.asset");
            return profile;
        }

        static void ValidatePhysics(GameObject prefab, ShowcaseOriginalPhysicsProfile profile)
        {
            var instance = Object.Instantiate(prefab);
            try
            {
                var physics = instance.AddComponent<ShowcaseOriginalPhysicsPlayer>();
                physics.CaptureInitialTransforms();
                physics.Initialize(profile);
                if (!physics.IsReady) throw new InvalidDataException("Physics failed to initialize.");
            }
            finally { Object.DestroyImmediate(instance); }
        }

        static void CopyPrepared(string source, string staging, string relative)
        {
            string dest = Path.Combine(staging, relative);
            if (File.Exists(dest)) return;
            Directory.CreateDirectory(Path.GetDirectoryName(dest));
            File.Copy(Path.Combine(source, relative), dest);
        }

        static void WriteZip(string output, string scratch, string prepared, PackCatalog catalog)
        {
            string temporary = output + ".tmp";
            try
            {
                using (var stream = File.Create(temporary))
                using (var zip = new ZipArchive(stream, ZipArchiveMode.Create))
                {
                    using (var index = new StreamWriter(zip.CreateEntry("catalog.json").Open()))
                        index.Write(JsonUtility.ToJson(catalog));
                    zip.CreateEntryFromFile(Path.Combine(scratch, "models.bundle"), "models.bundle", CompressionLevel.NoCompression);
                    foreach (var entry in catalog.entries)
                    {
                        string file = entry.id + ".webp";
                        string image = Path.Combine(prepared, "Thumbnails", file);
                        if (File.Exists(image)) zip.CreateEntryFromFile(image, "previews/" + file, CompressionLevel.NoCompression);
                    }
                }
                if (File.Exists(output)) File.Replace(temporary, output, null);
                else File.Move(temporary, output);
            }
            finally { if (File.Exists(temporary)) File.Delete(temporary); }
        }

        static void WriteReport(string output, List<object> exported, List<object> failures) =>
            File.WriteAllText(Path.Combine(output, "pack-report.json"), JsonConvert.SerializeObject(new {
                packs = exported, skipped = failures
            }, Formatting.Indented));
    }
}
