using System;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using Campus.Chat;
using Campus.Story;
using Campus.Story.Editor;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class B7LibraryExport
    {
        const string ExplorationRoot = "Assets/Resources/Showcase/Exploration";
        const string StageCatalogName = "remote-stages.json";
        const string PackagedStageCatalogName = "packaged-stages.json";
        const string SharedStageBundle = "campus-shared.bundle";

        public static void Build()
        {
            var args = Environment.GetCommandLineArgs();
            int output = Array.IndexOf(args, "-buildOutput");
            if (output < 0 || output + 1 >= args.Length) throw new BuildFailedException("Specify -buildOutput.");
            Build(args[output + 1]);
        }

        public static void Build(string output)
        {
            output = Path.GetFullPath(output);
            if (!File.Exists(ShowcaseProjectBuilder.ScenePath))
                throw new BuildFailedException("Supply the presentation scene at " + ShowcaseProjectBuilder.ScenePath + " before exporting the Unity library.");
            string scenePath = AssetDatabase.GenerateUniqueAssetPath("Assets/Showcase/Scenes/B7HostExport.unity");
            bool export = EditorUserBuildSettings.exportAsGoogleAndroidProject;
            var entry = PlayerSettings.Android.applicationEntry;
            var scene = default(UnityEngine.SceneManagement.Scene);
            bool remoteStages = Environment.GetEnvironmentVariable("DIMENLINK_REMOTE_STAGES") == "1";
            string temporary = Path.Combine(Path.GetDirectoryName(output), ".stages-" + Guid.NewGuid().ToString("N"));
            try
            {
                if (!AssetDatabase.CopyAsset(ShowcaseProjectBuilder.ScenePath, scenePath))
                    throw new BuildFailedException("Could not copy host scene.");
                scene = EditorSceneManager.OpenScene(scenePath, OpenSceneMode.Additive);
                var roots = scene.GetRootGameObjects();
                var chat = roots.Select(root => root.GetComponentInChildren<CampusChatRuntime>(true)).FirstOrDefault(view => view != null);
                if (chat != null) UnityEngine.Object.DestroyImmediate(chat);
                var app = roots.Select(root => root.GetComponentInChildren<ShowcaseApp>(true)).First(view => view != null);
                StoryAssetRegistryBuilder.RefreshRuntimeBindings(app.catalogResourcePath);
                VideoCallCatalogExport.Export();
                app.nativeHostMode = true;
                app.gameObject.AddComponent<B7Presentation>();
                if (!EditorSceneManager.SaveScene(scene)) throw new BuildFailedException("Could not save host scene.");
                EditorSceneManager.CloseScene(scene, true);
                PlayerSettings.Android.applicationEntry = AndroidApplicationEntry.Activity;
                EditorUserBuildSettings.exportAsGoogleAndroidProject = true;
                string manifest = ExportStages(temporary, remoteStages);
                var options = new BuildPlayerOptions
                {
                    scenes = new[] { scenePath }, target = BuildTarget.Android,
                    locationPathName = output,
                    assetBundleManifestPath = manifest
                };
                var report = BuildPlayer(options);
                if (report.summary.result != BuildResult.Succeeded) throw new BuildFailedException("B7 export failed.");
                ExportStoryAssets(Path.Combine(output, "story-assets-v1.json"));
                string packagedAssets = Path.Combine(output, "packaged-stage-assets");
                if (Directory.Exists(packagedAssets)) Directory.Delete(packagedAssets, true);
                if (remoteStages)
                {
                    string assets = Path.Combine(output, "remote-assets");
                    var version = Directory.GetDirectories(Path.Combine(temporary, "remote-assets")).Single();
                    foreach (string bundle in Directory.GetFiles(Path.Combine(temporary, "bundles"), "*.bundle"))
                        File.Move(bundle, Path.Combine(version, Path.GetFileName(bundle)));
                    Directory.CreateDirectory(assets);
                    Directory.Move(version, Path.Combine(assets, Path.GetFileName(version)));
                    File.Copy(Path.Combine(temporary, StageCatalogName), Path.Combine(output, StageCatalogName), true);
                }
                else
                {
                    string assets = Path.Combine(packagedAssets, "packaged-stages");
                    Directory.CreateDirectory(assets);
                    foreach (string bundle in Directory.GetFiles(Path.Combine(temporary, "bundles"), "*.bundle"))
                        File.Move(bundle, Path.Combine(assets, Path.GetFileName(bundle) + ".stage"));
                    File.Copy(Path.Combine(temporary, StageCatalogName), Path.Combine(packagedAssets, PackagedStageCatalogName));
                    File.Delete(Path.Combine(output, StageCatalogName));
                }
            }
            finally
            {
                EditorUserBuildSettings.exportAsGoogleAndroidProject = export;
                PlayerSettings.Android.applicationEntry = entry;
                if (scene.IsValid() && scene.isLoaded) EditorSceneManager.CloseScene(scene, true);
                AssetDatabase.DeleteAsset(scenePath);
                if (Directory.Exists(temporary)) Directory.Delete(temporary, true);
            }
        }

        static BuildReport BuildPlayer(BuildPlayerOptions options)
        {
            string staging = AssetDatabase.GenerateUniqueAssetPath("Assets/B7RemoteExploration");
            MoveAssets(ExplorationRoot, staging);
            try { return BuildPipeline.BuildPlayer(options); }
            finally { MoveAssets(staging, ExplorationRoot); }
        }

        static void MoveAssets(string source, string target)
        {
            string error = AssetDatabase.MoveAsset(source, target);
            if (!string.IsNullOrEmpty(error)) throw new BuildFailedException(error);
        }

        static string ExportStages(string temporary, bool remoteStages)
        {
            string release = remoteStages ? Environment.GetEnvironmentVariable("DIMENLINK_REMOTE_STAGE_RELEASE") : null;
            release ??= DateTime.UtcNow.ToString("yyyyMMdd-HHmmss");
            if (!Regex.IsMatch(release, "^[a-zA-Z0-9_-]+$"))
                throw new BuildFailedException("Invalid DIMENLINK_REMOTE_STAGE_RELEASE.");
            string scratch = Path.Combine(temporary, "bundles");
            string content = Path.Combine(temporary, "remote-assets", release);
            Directory.CreateDirectory(scratch);
            Directory.CreateDirectory(content);
            var stages = Directory.GetFiles(ExplorationRoot, "*.classroomscene")
                .OrderBy(path => path, StringComparer.Ordinal)
                .Select(path =>
                {
                    string key = Path.GetFileNameWithoutExtension(path);
                    string folder = key.StartsWith("Classroom", StringComparison.Ordinal) ? key.Substring("Classroom".Length) : key;
                    string json = File.ReadAllText(Path.Combine("Assets/ShowcaseClassroomSource", folder, "Render.json"));
                    string source = (string)JObject.Parse(json)["sourceScene"];
                    return new { key, source, bundle = key.ToLowerInvariant() + ".bundle", path = path.Replace('\\', '/') };
                }).ToArray();
            var builds = stages.Select(stage => new AssetBundleBuild
            {
                assetBundleName = stage.bundle,
                assetNames = new[] { stage.path },
                addressableNames = new[] { stage.key }
            }).ToList();
            if (!remoteStages)
            {
                var sharedTextures = stages.SelectMany(stage => AssetDatabase.GetDependencies(stage.path))
                    .GroupBy(path => path, StringComparer.Ordinal)
                    .Where(group => group.Count() > 1 &&
                        typeof(Texture).IsAssignableFrom(AssetDatabase.GetMainAssetTypeAtPath(group.Key)))
                    .Select(group => group.Key).OrderBy(path => path, StringComparer.Ordinal).ToArray();
                builds.Add(new AssetBundleBuild { assetBundleName = SharedStageBundle, assetNames = sharedTextures });
                Debug.Log($"STAGE_SHARED_TEXTURES count={sharedTextures.Length}");
            }
            // The APK compresses packaged stages once. Extracted bundles support direct reads on Android.
            var compression = remoteStages ? BuildAssetBundleOptions.ChunkBasedCompression : BuildAssetBundleOptions.UncompressedAssetBundle;
            if (stages.Length == 0 || BuildPipeline.BuildAssetBundles(scratch, builds.ToArray(),
                    compression | BuildAssetBundleOptions.StrictMode,
                    BuildTarget.Android) == null)
                throw new BuildFailedException("Failed to export Android exploration bundles.");
            var files = stages.Select(stage => new
            {
                stage.key, stage.source, stage.bundle,
                bytes = new FileInfo(Path.Combine(scratch, stage.bundle)).Length
            }).ToArray();
            var catalog = JObject.FromObject(new { version = 1, release, stages = files });
            long sharedBytes = 0;
            if (!remoteStages)
            {
                sharedBytes = new FileInfo(Path.Combine(scratch, SharedStageBundle)).Length;
                catalog["shared"] = JObject.FromObject(new { bundle = SharedStageBundle, bytes = sharedBytes });
            }
            File.WriteAllText(Path.Combine(temporary, StageCatalogName), StoryJson.Write(catalog) + "\n");
            Debug.Log($"STAGES_EXPORTED release={release} bundles={files.Length} size={files.Sum(file => file.bytes) + sharedBytes} remote={remoteStages}");
            return Path.Combine(scratch, "bundles.manifest");
        }

        static void ExportStoryAssets(string path)
        {
            var registry = StoryAssetRegistry.LoadDefault()
                ?? throw new BuildFailedException("The Story Asset Registry is unavailable.");
            var bindings = registry.Entries.Where(asset => asset.IsPlaybackAvailable && asset.CanLoadRuntimeReference())
                .ToDictionary(asset => asset.AssetId, asset => new
                {
                    asset.Type,
                    SourceAssetId = asset.SourceId,
                    CharacterIds = string.IsNullOrEmpty(asset.CharacterId) ? Array.Empty<string>() : new[] { asset.CharacterId },
                    asset.OutfitIds,
                }, StringComparer.Ordinal);
            File.WriteAllText(path, StoryJson.Write(bindings) + "\n");
        }
    }
}
