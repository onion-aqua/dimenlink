using System.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase.Editor
{
    internal static class WardrobePostImporter
    {
        internal static void Configure(VolumeProfile profile)
        {
            if (!profile.TryGet<WardrobeEnvironmentPost>(out var post))
            {
                post = profile.Add<WardrobeEnvironmentPost>();
                AssetDatabase.AddObjectToAsset(post, profile);
            }
            post.bloomIntensity.Override(1f);
            post.bloomThreshold.Override(.96f);
            post.bloomDiffusion.Override(6);
            post.bloomTint.Override(Color.white);
            post.diffusion.Override(.36f);
            post.contrastThreshold.Override(.5f);
            post.contrastPower.Override(.075f);
            post.diffusionBlend.Override(.52f);
            post.gt.Override(new Vector4(.9f, 1f, 1f, .5f));
            if (profile.TryGet<Tonemapping>(out var tonemapping))
            {
                tonemapping.mode.Override(TonemappingMode.None);
                EditorUtility.SetDirty(tonemapping);
            }
            EditorUtility.SetDirty(post);
            EditorUtility.SetDirty(profile);

            foreach (string name in new[] { "Mobile_Renderer", "PC_Renderer" })
            {
                var renderer = AssetDatabase.LoadAssetAtPath<ScriptableRendererData>($"Assets/Settings/{name}.asset");
                var feature = renderer.rendererFeatures.OfType<WardrobePostFeature>().FirstOrDefault();
                if (feature == null)
                {
                    feature = ScriptableObject.CreateInstance<WardrobePostFeature>();
                    feature.name = "Wardrobe Environment Post";
                    AssetDatabase.AddObjectToAsset(feature, renderer);
                    renderer.rendererFeatures.Add(feature);
                    AssetDatabase.TryGetGUIDAndLocalFileIdentifier(feature, out _, out long fileId);
                    var rendererData = new SerializedObject(renderer);
                    var featureMap = rendererData.FindProperty("m_RendererFeatureMap");
                    featureMap.InsertArrayElementAtIndex(featureMap.arraySize);
                    featureMap.GetArrayElementAtIndex(featureMap.arraySize - 1).longValue = fileId;
                    rendererData.ApplyModifiedPropertiesWithoutUndo();
                }
                var serialized = new SerializedObject(feature);
                serialized.FindProperty("shader").objectReferenceValue =
                    AssetDatabase.LoadAssetAtPath<Shader>("Assets/Showcase/Shaders/WardrobeEnvironmentPost.shader");
                serialized.ApplyModifiedPropertiesWithoutUndo();
                renderer.SetDirty();
                EditorUtility.SetDirty(renderer);
            }
        }
    }
}
