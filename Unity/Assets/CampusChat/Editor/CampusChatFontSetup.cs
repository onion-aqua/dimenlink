using System.IO;
using TMPro;
using UnityEditor;
using UnityEngine;
using UnityEngine.TextCore.LowLevel;

namespace Campus.Chat.Editor
{
    public static class CampusChatFontSetup
    {
        [MenuItem("Campus Chat/Prepare Chinese and Japanese Font")]
        public static void EnsureFonts()
        {
            const string directory="Assets/CampusChat/Resources";
            const string sourcePath=directory+"/CampusChatCjk.ttf";
            const string assetPath=directory+"/CampusChatCjkFallback.asset";
            Directory.CreateDirectory(directory);AssetDatabase.Refresh();
            if(AssetDatabase.LoadAssetAtPath<Font>(sourcePath)==null)
            {
                if(!AssetDatabase.CopyAsset("Assets/Showcase/Editor/Fonts/Source.ttf",sourcePath))
                    throw new IOException("The existing CJK font could not be copied for runtime use.");
                AssetDatabase.ImportAsset(sourcePath);
            }
            var fallback=AssetDatabase.LoadAssetAtPath<TMP_FontAsset>(assetPath);
            if(fallback==null)
            {
                fallback=TMP_FontAsset.CreateFontAsset(AssetDatabase.LoadAssetAtPath<Font>(sourcePath),48,6,GlyphRenderMode.SDFAA,1024,1024,AtlasPopulationMode.Dynamic,true);
                fallback.name="CampusChatCjkFallback";
                AssetDatabase.CreateAsset(fallback,assetPath);
                AssetDatabase.AddObjectToAsset(fallback.material,fallback);
                foreach(var atlas in fallback.atlasTextures)AssetDatabase.AddObjectToAsset(atlas,fallback);
            }
            var serialized=new SerializedObject(fallback);
            var clear=serialized.FindProperty("m_ClearDynamicDataOnBuild");if(clear!=null)clear.boolValue=true;
            serialized.ApplyModifiedPropertiesWithoutUndo();
            var primary=Resources.Load<TMP_FontAsset>("ShowcaseUIFont");
            if(primary==null)throw new IOException("ShowcaseUIFont is not present.");
            if(!primary.fallbackFontAssetTable.Contains(fallback))primary.fallbackFontAssetTable.Add(fallback);
            EditorUtility.SetDirty(primary);EditorUtility.SetDirty(fallback);AssetDatabase.SaveAssets();
        }
    }
}
