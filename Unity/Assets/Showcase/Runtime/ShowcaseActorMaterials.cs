using System;
using UnityEngine;

namespace Campus.Showcase
{
    public static class ShowcaseActorMaterials
    {
        internal struct Lighting
        {
            internal Vector4 MainColor, MainDirection, MatCap, ShadeMultiply, ShadeAdditive;
            internal Vector4 RimDirection, RimColor, EyeHighlight;
            internal float IndirectScale;
            internal float? SkinSaturation;
            internal Cubemap ActorReflection, EyeReflection;
            internal Vector4 ActorReflectionColor, EyeReflectionColor;
        }

        internal static void ApplyLighting(Material material, in Lighting lighting)
        {
            Apply("_OutlineParam", new Vector4(.1f, .2f, 1f, 1f));
            Apply("_MatCapLightColor", lighting.MainColor);
            Apply("_MatCapMainLight", lighting.MainDirection);
            Apply("_MatCapParam", lighting.MatCap);
            Apply("_ShadeMultiplyColor", lighting.ShadeMultiply);
            Apply("_ShadeAdditiveColor", lighting.ShadeAdditive);
            Apply("_MatCapRimLight", lighting.RimDirection);
            Apply("_MatCapRimColor", lighting.RimColor);
            Apply("_EyeHighlightColor", lighting.EyeHighlight);
            Apply("_GlobalLightParameter", new Vector4(lighting.IndirectScale, 0f, 0f, 0f));
            if (material.HasProperty("_SkinSaturation")) material.SetFloat("_SkinSaturation", lighting.SkinSaturation ?? 1.075f);
            ApplyReflection("_WardrobeReflectionMap", "_WardrobeReflectionColor",
                lighting.ActorReflection, lighting.ActorReflectionColor);
            ApplyReflection("_WardrobeEyeReflectionMap", "_WardrobeEyeReflectionColor",
                lighting.EyeReflection, lighting.EyeReflectionColor);

            void Apply(string property, Vector4 value)
            {
                if (material.HasProperty(property)) material.SetVector(property, value);
            }

            void ApplyReflection(string map, string color, Cubemap texture, Vector4 multiplier)
            {
                if (!material.HasProperty(map)) return;
                if (texture != null) material.SetTexture(map, texture);
                Apply(color, texture != null ? multiplier : Vector4.zero);
            }
        }

        public static bool UsesOutline(string sourceName) => sourceName is "m_bdy" or "m_hir" or "m_fcp" or "m_fce";

        public static void ConfigureSurface(Material material, Func<string, bool> hasTexture)
        {
            material.SetFloat("_UseRampAdd", hasTexture("_RampAddMap") ? 1 : 0);
            material.SetFloat("_UseHighlight", hasTexture("_HighlightMap") ? 1 : 0);
            material.SetFloat("_UseDefMap", hasTexture("_DefMap") ? 1 : 0);
            material.SetFloat("_UseShadeMap", hasTexture("_ShadeMap") ? 1 : 0);
            material.SetFloat("_UseRampMap", hasTexture("_RampMap") ? 1 : 0);

            int type = Mathf.RoundToInt(material.GetFloat("_ShaderType"));
            bool cutout = type == 1;
            bool blended = type is 2 or 4 or 5;
            material.SetFloat("_AlphaClip", cutout ? 1 : 0);
            if (cutout)
            {
                material.SetFloat("_Cutoff", .33f);
                material.SetOverrideTag("RenderType", "TransparentCutout");
            }
            material.SetFloat("_SrcBlend", 1);
            material.SetFloat("_DstBlend", type == 5 ? 1 : blended ? 10 : 0);
            material.SetFloat("_ZWrite", blended ? 0 : 1);
            material.renderQueue = type == 5 ? 3010 : blended ? 3000 : cutout ? 2450 : 2000;
        }
    }
}
