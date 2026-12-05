using System;
using System.IO;
using System.Linq;
using TMPro;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.TextCore.LowLevel;

namespace Campus.Showcase.Editor
{
    public static class ShowcaseProjectBuilder
    {
        public const string ScenePath = "Assets/Showcase/Scenes/Showcase.unity";
        public const string OutputRoot = "../outputs/CampusShowcase";
        public const string AppVersion = "0.13.0";
        public const int AndroidVersionCode = 13;

        [MenuItem("Campus Showcase/Prepare TMP Essentials")]
        public static void PrepareTextResources()
        {
            TMP_PackageResourceImporter.ImportResources(true, false, false);
        }

        [MenuItem("Campus Showcase/Build Display Scene")]
        public static void BuildScene()
        {
            Directory.CreateDirectory("Assets/Showcase/Scenes");
            Directory.CreateDirectory("Assets/Showcase/Resources");
            Directory.CreateDirectory("Assets/Showcase/Settings");
            AssetDatabase.Refresh();
            var font = CreateFont();
            Campus.Chat.Editor.CampusChatFontSetup.EnsureFonts();
            EnsureStageMaterial();
            var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            var camera = new GameObject("Showcase Camera", typeof(Camera), typeof(AudioListener)).GetComponent<Camera>();
            camera.tag = "MainCamera";
            camera.clearFlags = CameraClearFlags.SolidColor;
            camera.backgroundColor = new Color(.91f, .875f, .81f);
            camera.nearClipPlane = .03f;
            camera.farClipPlane = 30;
            camera.allowHDR = true;
            camera.allowMSAA = true;
            var cameraData = camera.GetUniversalAdditionalCameraData();
            cameraData.renderPostProcessing = true;
            cameraData.volumeLayerMask = 1;
            cameraData.antialiasing = AntialiasingMode.SubpixelMorphologicalAntiAliasing;
            var light = new GameObject("Stage Key", typeof(Light)).GetComponent<Light>();
            light.type = LightType.Directional;
            light.transform.rotation = Quaternion.Euler(35, -25, 0);
            light.color = new Color(1, .85f, .69f);
            light.intensity = 1;
            light.shadows = LightShadows.None;
            RenderSettings.ambientMode = AmbientMode.Flat;
            RenderSettings.ambientLight = new Color(.65f, .63f, .60f);
            var volume = new GameObject("Sunset Color", typeof(Volume)).GetComponent<Volume>();
            volume.isGlobal = true;
            var profile = ScriptableObject.CreateInstance<VolumeProfile>();
            var adjustment = profile.Add<ColorAdjustments>(true);
            adjustment.postExposure.value = -.1f;
            adjustment.contrast.value = 5.5f;
            adjustment.saturation.value = 7.5f;
            var bloom = profile.Add<Bloom>(true);
            bloom.threshold.value = .95f;
            bloom.intensity.value = .12f;
            bloom.scatter.value = .65f;
            const string profilePath = "Assets/Showcase/Settings/SunsetPost.asset";
            var oldProfile = AssetDatabase.LoadAssetAtPath<VolumeProfile>(profilePath);
            if (oldProfile) AssetDatabase.DeleteAsset(profilePath);
            AssetDatabase.CreateAsset(profile, profilePath);
            foreach (var component in profile.components) AssetDatabase.AddObjectToAsset(component, profile);
            volume.sharedProfile = profile;

            var app = new GameObject("Character Showcase").AddComponent<ShowcaseApp>();
            app.uiFont = font;
            app.viewerCamera = camera;
            app.gameObject.AddComponent<Campus.Chat.CampusChatRuntime>();
            ConfigurePlayer();
            ConfigurePipeline();
            EditorSceneManager.SaveScene(scene, ScenePath);
            EditorBuildSettings.scenes = new[] { new EditorBuildSettingsScene(ScenePath, true) };
            AssetDatabase.SaveAssets();
            Debug.Log("CAMPUS_SCENE_READY " + ScenePath);
        }

        public static void EnsureStageMaterial()
        {
            const string path = "Assets/Resources/ShowcaseStageReference.mat";
            Directory.CreateDirectory("Assets/Resources");
            AssetDatabase.Refresh();
            if (AssetDatabase.LoadAssetAtPath<Material>(path)) return;
            var shader = Shader.Find("Universal Render Pipeline/Lit");
            if (!shader) throw new Exception("URP/Lit is unavailable.");
            var material = new Material(shader) { name = "ShowcaseStageReference" };
            material.SetColor("_BaseColor", new Color(.91f, .86f, .77f));
            material.SetFloat("_Smoothness", .2f);
            AssetDatabase.CreateAsset(material, path);
            AssetDatabase.SaveAssets();
        }

        static TMP_FontAsset CreateFont()
        {
            const string path = "Assets/Showcase/Resources/ShowcaseUIFont.asset";
            var existing = AssetDatabase.LoadAssetAtPath<TMP_FontAsset>(path);
            if (existing) return existing;
            var source = AssetDatabase.LoadAssetAtPath<Font>("Assets/Showcase/Editor/Fonts/Source.ttf");
            if (!source) throw new Exception("Showcase source font is missing.");
            var font = TMP_FontAsset.CreateFontAsset(source, 64, 8, GlyphRenderMode.SDFAA, 2048, 2048, AtlasPopulationMode.Dynamic, false);
            if (!font) throw new Exception("Font creation failed; import TMP Essentials first.");
            font.name = "ShowcaseUIFont";
            string characters = new string(Enumerable.Range(32, 95).Select(c => (char)c).ToArray()) + "　。、「」：；！？，—·…上一位下一位角色展台夕阳中性光照旋转缩放全身近景重置描边开启关闭自动转台加载中请稍候";
            foreach (var file in Directory.GetFiles("Assets/Showcase", "*.cs", SearchOption.AllDirectories)) characters += File.ReadAllText(file);
            var catalog = "Assets/Resources/Showcase/catalog.json";
            if (File.Exists(catalog)) characters += File.ReadAllText(catalog);
            characters = new string(characters.Where(c => !char.IsControl(c)).Distinct().ToArray());
            font.TryAddCharacters(characters, out var missing);
            if (!string.IsNullOrEmpty(missing)) Debug.LogWarning("Showcase font missing characters: " + missing);
            font.atlasPopulationMode = AtlasPopulationMode.Static;
            var serializedFont = new SerializedObject(font);
            serializedFont.FindProperty("m_SourceFontFile").objectReferenceValue = null;
            serializedFont.ApplyModifiedPropertiesWithoutUndo();
            AssetDatabase.CreateAsset(font, path);
            AssetDatabase.AddObjectToAsset(font.material, font);
            foreach (var texture in font.atlasTextures) AssetDatabase.AddObjectToAsset(texture, font);
            EditorUtility.SetDirty(font);
            AssetDatabase.SaveAssets();
            return font;
        }

        static void ConfigurePlayer()
        {
            PlayerSettings.companyName = "Atelier";
            PlayerSettings.productName = "角色展台";
            PlayerSettings.bundleVersion = AppVersion;
            PlayerSettings.SetApplicationIdentifier(NamedBuildTarget.Android, "com.atelier.campusshowcase");
            PlayerSettings.Android.bundleVersionCode = AndroidVersionCode;
            PlayerSettings.Android.minSdkVersion = AndroidSdkVersions.AndroidApiLevel26;
            PlayerSettings.Android.targetSdkVersion = (AndroidSdkVersions)35;
            PlayerSettings.SetScriptingBackend(NamedBuildTarget.Android, ScriptingImplementation.IL2CPP);
            PlayerSettings.Android.targetArchitectures = AndroidArchitecture.ARM64;
            PlayerSettings.SetManagedStrippingLevel(NamedBuildTarget.Android, ManagedStrippingLevel.Low);
            PlayerSettings.defaultInterfaceOrientation = UIOrientation.Portrait;
            PlayerSettings.allowedAutorotateToPortrait = true;
            PlayerSettings.allowedAutorotateToPortraitUpsideDown = false;
            // PresentationActivity owns the explicit portrait/landscape toggle. Unity must
            // permit both surface orientations so its player surface follows the host.
            PlayerSettings.allowedAutorotateToLandscapeLeft = true;
            PlayerSettings.allowedAutorotateToLandscapeRight = true;
            PlayerSettings.colorSpace = ColorSpace.Linear;
            PlayerSettings.runInBackground = true;
            // The client permits HTTP only for an explicitly enabled loopback/private-IP development endpoint.
            PlayerSettings.insecureHttpOption = InsecureHttpOption.AlwaysAllowed;
            PlayerSettings.SetUseDefaultGraphicsAPIs(BuildTarget.Android, false);
            PlayerSettings.SetGraphicsAPIs(BuildTarget.Android, new[] { GraphicsDeviceType.OpenGLES3, GraphicsDeviceType.Vulkan });
            PlayerSettings.Android.useCustomKeystore = false;
            EditorUserBuildSettings.buildAppBundle = false;
            EditorUserBuildSettings.androidBuildSystem = AndroidBuildSystem.Gradle;
        }

        static void ConfigurePipeline()
        {
            foreach (var guid in AssetDatabase.FindAssets("t:UniversalRenderPipelineAsset"))
            {
                var asset = AssetDatabase.LoadAssetAtPath<UniversalRenderPipelineAsset>(AssetDatabase.GUIDToAssetPath(guid));
                asset.supportsHDR = true;
                asset.msaaSampleCount = 4;
                asset.renderScale = 1;
                asset.shadowDistance = 0;
                asset.supportsCameraDepthTexture = false;
                asset.supportsCameraOpaqueTexture = false;
                EditorUtility.SetDirty(asset);
            }
        }

        [MenuItem("Campus Showcase/Build Android APK")]
        public static void BuildAndroid()
        {
            Directory.CreateDirectory(OutputRoot);
            string resultPath = Path.GetFullPath(Path.Combine(OutputRoot, "build_result.json"));
            try
            {
                ConfigurePlayer();
                EditorSceneManager.SaveOpenScenes();
                AssetDatabase.SaveAssets();
                var options = new BuildPlayerOptions {
                    scenes = new[] { ScenePath },
                    locationPathName = Path.Combine(OutputRoot, "CampusShowcase-" + AppVersion + "-arm64.apk"),
                    target = BuildTarget.Android,
                    options = BuildOptions.None
                };
                var report = BuildPipeline.BuildPlayer(options);
                var result = new BuildResult { success = report.summary.result == UnityEditor.Build.Reporting.BuildResult.Succeeded,
                    result = report.summary.result.ToString(), output = Path.GetFullPath(options.locationPathName),
                    bytes = (long)report.summary.totalSize, errors = (int)report.summary.totalErrors,
                    warnings = (int)report.summary.totalWarnings, seconds = report.summary.totalTime.TotalSeconds };
                File.WriteAllText(resultPath, JsonUtility.ToJson(result, true));
                if (!result.success) throw new Exception("Android build failed; see build_result.json and Editor log.");
                Debug.Log("CAMPUS_ANDROID_BUILT " + result.output);
            }
            catch (Exception ex)
            {
                File.WriteAllText(Path.Combine(OutputRoot, "build_exception.txt"), ex.ToString());
                if (!File.Exists(resultPath)) File.WriteAllText(resultPath, JsonUtility.ToJson(new BuildResult { success = false, result = ex.ToString() }, true));
                Debug.LogException(ex);
            }
        }

        [Serializable] class BuildResult
        {
            public bool success;
            public string result, output;
            public long bytes;
            public int errors, warnings;
            public double seconds;
        }
    }
}
