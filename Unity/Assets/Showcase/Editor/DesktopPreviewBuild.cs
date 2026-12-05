using System;
using System.IO;
using System.Linq;
using Campus.Chat;
using UnityEditor;
using UnityEditor.Build;
using UnityEditor.Build.Reporting;
using UnityEditor.SceneManagement;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class DesktopPreviewBuild
    {
        const string PreviewArtSource = "Assets/Showcase/DesktopPreviewArt";
        const string PreviewArtRuntime = "Assets/Showcase/Resources/DesktopPreview";

        public static void Build()
        {
            var args = Environment.GetCommandLineArgs();
            int outputIndex = Array.IndexOf(args, "-buildOutput");
            if (outputIndex < 0 || outputIndex + 1 == args.Length)
                throw new BuildFailedException("Specify -buildOutput with the executable path.");

            string output = Path.GetFullPath(args[outputIndex + 1]);
            string scenePath = AssetDatabase.GenerateUniqueAssetPath("Assets/Showcase/Scenes/DesktopPreview.unity");
            var scene = default(UnityEngine.SceneManagement.Scene);
            var windowMode = PlayerSettings.fullScreenMode;
            var oldWidth = PlayerSettings.defaultScreenWidth;
            var oldHeight = PlayerSettings.defaultScreenHeight;
            var oldName = PlayerSettings.productName;
            var oldBackend = PlayerSettings.GetScriptingBackend(NamedBuildTarget.Standalone);
            bool stagedArt = false;
            try
            {
                string moveError = AssetDatabase.MoveAsset(PreviewArtSource, PreviewArtRuntime);
                if (!string.IsNullOrEmpty(moveError)) throw new BuildFailedException(moveError);
                stagedArt = true;
                if (!AssetDatabase.CopyAsset("Assets/Showcase/Scenes/Showcase.unity", scenePath))
                    throw new BuildFailedException("Could not copy the showcase scene.");
                scene = EditorSceneManager.OpenScene(scenePath, OpenSceneMode.Additive);
                var roots = scene.GetRootGameObjects();
                var chat = roots.Select(root => root.GetComponentInChildren<CampusChatRuntime>(true))
                    .FirstOrDefault(component => component != null);
                if (chat != null) UnityEngine.Object.DestroyImmediate(chat);
                var app = roots.Select(root => root.GetComponentInChildren<ShowcaseApp>(true))
                    .First(component => component != null);
                app.nativeHostMode = true;
                app.gameObject.AddComponent<DesktopPreview>();
                if (!EditorSceneManager.SaveScene(scene))
                    throw new BuildFailedException("Could not save the desktop preview scene.");
                EditorSceneManager.CloseScene(scene, true);

                Directory.CreateDirectory(Path.GetDirectoryName(output));
                PlayerSettings.productName = "次元通信 · Windows 预览";
                PlayerSettings.fullScreenMode = FullScreenMode.Windowed;
                PlayerSettings.defaultScreenWidth = 414;
                PlayerSettings.defaultScreenHeight = 896;
                PlayerSettings.SetScriptingBackend(NamedBuildTarget.Standalone, ScriptingImplementation.Mono2x);
                var result = BuildPipeline.BuildPlayer(new BuildPlayerOptions
                {
                    scenes = new[] { scenePath },
                    target = BuildTarget.StandaloneWindows64,
                    locationPathName = output,
                    options = BuildOptions.CompressWithLz4
                });
                if (result.summary.result != BuildResult.Succeeded)
                    throw new BuildFailedException("Windows preview build failed.");
                Debug.Log($"DESKTOP_PREVIEW_BUILD bytes={result.summary.totalSize} path={output}");
            }
            finally
            {
                PlayerSettings.productName = oldName;
                PlayerSettings.fullScreenMode = windowMode;
                PlayerSettings.defaultScreenWidth = oldWidth;
                PlayerSettings.defaultScreenHeight = oldHeight;
                PlayerSettings.SetScriptingBackend(NamedBuildTarget.Standalone, oldBackend);
                if (scene.IsValid() && scene.isLoaded) EditorSceneManager.CloseScene(scene, true);
                AssetDatabase.DeleteAsset(scenePath);
                if (stagedArt)
                {
                    string moveError = AssetDatabase.MoveAsset(PreviewArtRuntime, PreviewArtSource);
                    if (!string.IsNullOrEmpty(moveError)) Debug.LogError(moveError);
                }
            }
        }
    }
}
