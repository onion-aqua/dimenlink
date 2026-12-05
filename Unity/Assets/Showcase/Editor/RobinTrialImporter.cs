using System;
using System.IO;
using System.Linq;
using Newtonsoft.Json;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.SceneManagement;

namespace Campus.Showcase.Editor
{
    public static class RobinTrialImporter
    {
        public const string Source = "Assets/ExternalAvatars/Robin/Source/Robin.fbx";
        public const string ResourcesFolder = "Assets/Resources/Showcase/External/Robin";
        public const string PrefabPath = ResourcesFolder + "/RobinTrial.prefab";
        public const string ScenePath = "Assets/Showcase/Scenes/RobinTrial.unity";
        public const string CatalogPath = ResourcesFolder + "/catalog.json";

        [MenuItem("Campus/External Avatars/Import Robin Trial")]
        public static void Import()
        {
            if(EditorApplication.isPlaying)throw new InvalidOperationException("Stop the trial before reimporting.");
            Directory.CreateDirectory(ResourcesFolder);AssetDatabase.Refresh();
            var importer=AssetImporter.GetAtPath(Source) as ModelImporter;
            if(importer==null)throw new FileNotFoundException("Robin source FBX is missing",Source);
            if(!importer.isReadable||importer.optimizeGameObjects){
                importer.isReadable=true;importer.optimizeGameObjects=false;
                importer.SaveAndReimport();
            }
            var model=AssetDatabase.LoadAssetAtPath<GameObject>(Source);
            var root=UnityEngine.Object.Instantiate(model);root.name="RobinTrial";
            try
            {
                RobinMaterialBuilder.Build(root,"Assets/ExternalAvatars/Robin/Generated");
                var reaction=RobinMotionProfileBuilder.Build(root,ResourcesFolder+"/Motion");
                var physics=RobinPhysicsConfigurationBuilder.Build(root,ResourcesFolder+"/Physics");
                var weapon=root.GetComponentsInChildren<SkinnedMeshRenderer>(true).FirstOrDefault(r=>r.name=="Robin_Weapon");
                if(weapon!=null)weapon.gameObject.SetActive(false);
                if(reaction==null||physics==null)throw new InvalidOperationException("Robin adapter profile missing");
                if(root.GetComponent<ExternalAvatarFacePlayer>()==null)root.AddComponent<ExternalAvatarFacePlayer>();
                var renderers=root.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(r=>r.enabled&&r.gameObject.activeInHierarchy&&!r.name.StartsWith("Outline_",StringComparison.Ordinal)).ToArray();
                var bounds=renderers[0].bounds;foreach(var r in renderers.Skip(1))bounds.Encapsulate(r.bounds);
                if(PrefabUtility.SaveAsPrefabAsset(root,PrefabPath)==null)throw new InvalidOperationException("Robin prefab save failed");
                var catalog=JsonUtility.FromJson<ShowcaseCatalogData>(File.ReadAllText("Assets/Resources/Showcase/catalog.json"));
                if(catalog.entries.Any(e=>e.id=="robin-trial-0000"))throw new InvalidOperationException("Unexpected Robin entry in original catalog");
                var external=new ShowcaseCharacter{id="robin-trial-0000",characterId="robin-trial-0000",displayName="知更鸟 · Robin",outfitId="Robin · UI",resourcePath=ResourcePath(PrefabPath),height=bounds.size.y,
                    reactionResourcePath=ResourcePath(AssetDatabase.GetAssetPath(reaction)),physicsResourcePath=ResourcePath(AssetDatabase.GetAssetPath(physics))};
                var combined=new ShowcaseCatalogData{entries=catalog.entries.Concat(new[]{external}).ToArray()};
                File.WriteAllText(CatalogPath,JsonUtility.ToJson(combined,true));
                Directory.CreateDirectory("BuildReports/RobinTrial");
                File.WriteAllText("BuildReports/RobinTrial/import.json",JsonConvert.SerializeObject(new{model=Source,prefab=PrefabPath,scene=ScenePath,external,characters=combined.entries.Length,vertices=renderers.Sum(r=>r.sharedMesh.vertexCount),meshes=renderers.Length,reactionClips=reaction.reactions.Length,originalRobinAnimationProvided=false,originalRobinPhysicsProvided=false,hiddenProp="Robin_Weapon (mic/stand; source preserved, no supplied prop animation)",physics.configurationSha256,physics.sourceDynamicBones,physics.sourceStaticColliders,physics.sourceChains},Formatting.Indented));
                AssetDatabase.Refresh();AssetDatabase.SaveAssets();
                CreateScene(combined.entries.Length-1);
                Debug.Log("ROBIN_TRIAL_IMPORTED "+PrefabPath);
            }
            finally {UnityEngine.Object.DestroyImmediate(root);}
        }
        [MenuItem("Campus/External Avatars/Build Robin Android Trial")]
        public static void BuildAndroidTrial()
        {
            if(EditorApplication.isPlaying)throw new InvalidOperationException("Stop Play Mode before building.");
            if(!File.Exists(ScenePath))throw new FileNotFoundException("Import the Robin trial first",ScenePath);
            PlayerSettings.bundleVersion=ShowcaseProjectBuilder.AppVersion;
            PlayerSettings.Android.bundleVersionCode=ShowcaseProjectBuilder.AndroidVersionCode;
            string output="../outputs/CampusShowcase/CampusShowcase-"+ShowcaseProjectBuilder.AppVersion+"-Robin-arm64.apk";
            var report=BuildPipeline.BuildPlayer(new BuildPlayerOptions{scenes=new[]{ScenePath},target=BuildTarget.Android,locationPathName=output,options=BuildOptions.DetailedBuildReport});
            if(report.summary.result!=UnityEditor.Build.Reporting.BuildResult.Succeeded)throw new InvalidOperationException("Robin Android trial build failed");
            Debug.Log("ROBIN_ANDROID_BUILT "+Path.GetFullPath(output));
        }
        static string ResourcePath(string asset)
        {
            const string marker="/Resources/";int index=asset.IndexOf(marker,StringComparison.Ordinal);
            if(index<0)throw new InvalidOperationException("Robin profile must be saved under Resources: "+asset);
            return asset.Substring(index+marker.Length,asset.Length-index-marker.Length-Path.GetExtension(asset).Length);
        }
        static void CreateScene(int index)
        {
            var original=SceneManager.GetActiveScene();
            if(original.isDirty)throw new InvalidOperationException("A scene has unsaved edits; generated assets are ready but scene opening was skipped.");
            if(!File.Exists(ScenePath)&&!AssetDatabase.CopyAsset(ShowcaseProjectBuilder.ScenePath,ScenePath))throw new IOException("Could not copy showcase scene");
            var scene=EditorSceneManager.OpenScene(ScenePath,OpenSceneMode.Single);
            var app=scene.GetRootGameObjects().SelectMany(g=>g.GetComponentsInChildren<ShowcaseApp>(true)).Single();
            app.catalogResourcePath=ResourcePath(CatalogPath);app.initialCharacterIndex=index;
            EditorUtility.SetDirty(app);EditorSceneManager.SaveScene(scene);
            Selection.activeGameObject=app.gameObject;
        }
    }
}
