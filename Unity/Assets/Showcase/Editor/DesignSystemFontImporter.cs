using System;
using System.IO;
using System.Linq;
using TMPro;
using UnityEditor;
using UnityEngine;
using UnityEngine.TextCore.LowLevel;

namespace Campus.Showcase.Editor
{
    /// <summary>Offline self-hosted Latin fonts plus the project's existing CJK font as a fallback.</summary>
    public static class DesignSystemFontImporter
    {
        const string Source = "Assets/Showcase/Editor/DesignSystemFonts";
        const string Destination = "Assets/Showcase/Resources/DesignSystems";
        [MenuItem("Campus/UI/Build Design System Fonts")]
        public static void Build()
        {
            if (EditorApplication.isPlaying) throw new InvalidOperationException("Build font assets outside Play Mode.");
            Directory.CreateDirectory(Destination); AssetDatabase.Refresh();
            var chinese = AssetDatabase.LoadAssetAtPath<TMP_FontAsset>("Assets/Showcase/Resources/ShowcaseUIFont.asset");
            if (chinese == null) throw new FileNotFoundException("Existing ShowcaseUIFont CJK fallback is required.");
            BuildChineseSupplement(chinese);
            foreach (string name in new[] { "Manrope-Regular", "Manrope-Semibold", "BodoniModa-Regular" }) BuildFont(name, chinese);
            AssetDatabase.SaveAssets(); AssetDatabase.Refresh();
            Debug.Log("DESIGN_SYSTEM_FONTS_READY three self-hosted fonts, existing CJK fallback preserved");
        }
        static void BuildFont(string name, TMP_FontAsset chinese)
        {
            string path = Destination + "/" + name + ".asset";
            var existing = AssetDatabase.LoadAssetAtPath<TMP_FontAsset>(path);
            if (existing != null)
            {
                existing.fallbackFontAssetTable = Fallbacks(chinese);
                MakeStatic(existing);
                EditorUtility.SetDirty(existing); return;
            }
            var source = AssetDatabase.LoadAssetAtPath<Font>(Source + "/" + name + ".ttf");
            if (source == null) throw new FileNotFoundException("Licensed design-system font missing", Source + "/" + name + ".ttf");
            var font = TMP_FontAsset.CreateFontAsset(source, 64, 8, GlyphRenderMode.SDFAA, 1024, 1024, AtlasPopulationMode.Dynamic, false);
            if (font == null) throw new InvalidOperationException("Cannot create SDF font: " + name);
            font.name = name;
            string characters = new string(Enumerable.Range(32, 95).Select(c => (char)c).ToArray()) + "·–—…°×÷−±←→↑↓✓✕";
            font.TryAddCharacters(characters, out _);
            font.fallbackFontAssetTable = Fallbacks(chinese);
            // A static atlas avoids a Player dependency on a font file deliberately kept in an Editor-only folder.
            MakeStatic(font);
            AssetDatabase.CreateAsset(font, path);
            AssetDatabase.AddObjectToAsset(font.material, font);
            foreach (var texture in font.atlasTextures) if (texture != null) AssetDatabase.AddObjectToAsset(texture, font);
            EditorUtility.SetDirty(font);
        }
        static System.Collections.Generic.List<TMP_FontAsset> Fallbacks(TMP_FontAsset chinese)
        {
            var result = new System.Collections.Generic.List<TMP_FontAsset> { chinese };
            var supplement = AssetDatabase.LoadAssetAtPath<TMP_FontAsset>(Destination + "/ShowcaseCjkSupplement.asset");
            if (supplement != null) result.Add(supplement);
            return result;
        }
        static TMP_FontAsset BuildChineseSupplement(TMP_FontAsset original)
        {
            const string path = Destination + "/ShowcaseCjkSupplement.asset";
            var existing = AssetDatabase.LoadAssetAtPath<TMP_FontAsset>(path);
            var content = string.Join("", Directory.GetFiles("Assets/Showcase", "*.cs", SearchOption.AllDirectories)
                .Concat(Directory.Exists("Assets/CampusChat") ? Directory.GetFiles("Assets/CampusChat", "*.cs", SearchOption.AllDirectories) : Array.Empty<string>())
                .Select(File.ReadAllText));
            var missing = new string(content.Where(c => !char.IsControl(c) && !char.IsSurrogate(c) && c > 127 &&
                !original.HasCharacter(c, true, false)).Distinct().ToArray());
            if (missing.Length == 0) return existing;
            // Existing supplementary atlas can remain if every current label is already represented.
            if (existing != null && missing.All(c => existing.HasCharacter(c, true, false))) return existing;
            if (existing != null) AssetDatabase.DeleteAsset(path);
            var source = AssetDatabase.LoadAssetAtPath<Font>("Assets/Showcase/Editor/Fonts/Source.ttf");
            if (source == null) throw new FileNotFoundException("Existing CJK source font is required for new UI labels.");
            var font = TMP_FontAsset.CreateFontAsset(source, 64, 8, GlyphRenderMode.SDFAA, 2048, 2048, AtlasPopulationMode.Dynamic, false);
            font.name = "ShowcaseCjkSupplement";
            font.TryAddCharacters(missing, out var unavailable);
            if (!string.IsNullOrEmpty(unavailable)) Debug.LogWarning("Existing CJK source does not contain every supplementary UI glyph.");
            MakeStatic(font); AssetDatabase.CreateAsset(font, path); AssetDatabase.AddObjectToAsset(font.material, font);
            foreach (var texture in font.atlasTextures) if (texture != null) AssetDatabase.AddObjectToAsset(texture, font);
            return font;
        }
        static void MakeStatic(TMP_FontAsset font)
        {
            font.atlasPopulationMode = AtlasPopulationMode.Static;
            var serialized = new SerializedObject(font);
            serialized.FindProperty("m_SourceFontFile").objectReferenceValue = null;
            serialized.ApplyModifiedPropertiesWithoutUndo();
        }
    }
}
