using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Security.Cryptography;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class ShowcaseOriginalPhysicsImporter
    {
        const string Source="Assets/ShowcasePhysicsSource/Original";
        const string Output="Assets/Resources/Showcase/OriginalPhysics";
        [MenuItem("Campus/Import Original Physics Configuration")]
        public static void ImportAll() => ImportCatalog("Assets/Resources/Showcase/catalog.json", false);

        internal static void ImportContact(string outfit) => ImportCatalog("Assets/Resources/Showcase/catalog.json", false, outfit);

        [MenuItem("Campus/Import Original Wardrobe Physics Configuration")]
        public static void ImportWardrobe() => ImportCatalog("Assets/Resources/Showcase/Wardrobe/catalog.json", true);

        static void ImportCatalog(string catalogPath, bool wardrobe, string selectedOutfit = null)
        {
            var catalog=JObject.Parse(File.ReadAllText(catalogPath));
            Directory.CreateDirectory(Output);AssetDatabase.Refresh();var rows=new List<object>();
            foreach(var entry in ((JArray)catalog["entries"]).Where(entry => selectedOutfit == null || (string)entry["id"] == selectedOutfit)){
                string outfit=(string)entry["id"],id=outfit.Split('-')[0],path=Source+"/"+outfit+".json";
                var data=JObject.Parse(File.ReadAllText(path));
                if((int)data["schema"]!=1||(string)data["outfitId"]!=outfit||(string)data["characterId"]!=id)throw new InvalidDataException("Original configuration identity differs: "+outfit);
                var components=((JArray)data["parts"]).SelectMany(p=>(JArray)p["components"]).ToArray();
                var prefab=AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/"+(string)entry["resourcePath"]+".prefab");
                if(prefab==null)throw new InvalidDataException("Original configuration prefab missing: "+outfit);
                var map=prefab.GetComponentsInChildren<Transform>(true).ToDictionary(t=>t.name);
                var sourceBones=components.Where(c=>(string)c["class"]=="ActorSwingDynamicBone").ToArray();
                foreach(var component in components){
                    string bone=(string)component["bone"]["name"];
                    if((bool?)component["bone_exists_in_assembled_character"]==true&&!map.ContainsKey(bone))throw new InvalidDataException("Original component host missing: "+bone);
                }
                string profileName = wardrobe ? outfit : id;
                string assetPath = Output + "/" + profileName + ".asset";
                var profile=AssetDatabase.LoadAssetAtPath<ShowcaseOriginalPhysicsProfile>(assetPath);
                bool create=profile==null;if(create)profile=ScriptableObject.CreateInstance<ShowcaseOriginalPhysicsProfile>();
                profile.name=profileName+"_OriginalPhysics";profile.characterId=id;profile.outfitId=outfit;
                profile.originalConfiguration=AssetDatabase.LoadAssetAtPath<TextAsset>(path);
                if(profile.originalConfiguration==null)throw new InvalidDataException("Original JSON was not imported as TextAsset: "+path);
                using(var sha=SHA256.Create())profile.configurationSha256=BitConverter.ToString(sha.ComputeHash(File.ReadAllBytes(path))).Replace("-","").ToLowerInvariant();
                profile.sourceDynamicBones=sourceBones.Length;
                profile.sourceStaticColliders=components.Count(c=>(string)c["class"]=="ActorSwingStaticBone");
                profile.sourceChains=components.Count(c=>(string)c["class"]=="ActorSwingChain");
                profile.sourceHairDrivers=components.Count(c=>(string)c["class"]=="ActorAnimationQuartzDriverHairBone");
                profile.sourceSkirtDrivers=components.Count(c=>(string)c["class"]=="ActorAnimationQuartzDriverSkirtBone");
                if(create)AssetDatabase.CreateAsset(profile,assetPath);else EditorUtility.SetDirty(profile);
                rows.Add(new{characterId=id,outfitId=outfit,source=path,profile.configurationSha256,profile.sourceDynamicBones,profile.sourceStaticColliders,profile.sourceChains,profile.sourceHairDrivers,profile.sourceSkirtDrivers,parameterOverrides=0,componentCount=components.Length});
            }
            AssetDatabase.SaveAssets();Directory.CreateDirectory("BuildReports");
            string report = wardrobe ? "original-physics-wardrobe-import.json" :
                "original-physics-import" + ShowcaseCharacterImporter.ReportSuffix(selectedOutfit) + ".json";
            File.WriteAllText("BuildReports/" + report,JsonConvert.SerializeObject(new{schema=1,profiles=rows.Count,parameterOverrides=0,recordsPreservedWithoutMapping=true,characters=rows},Formatting.Indented));
            Debug.Log("CAMPUS_ORIGINAL_PHYSICS_IMPORT profiles="+rows.Count+" parameterOverrides=0");
        }
    }
}
