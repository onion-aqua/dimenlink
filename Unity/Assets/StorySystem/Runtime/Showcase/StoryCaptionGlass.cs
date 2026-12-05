using System;
using Campus.Showcase;
using UnityEngine;
using UnityEngine.UI;

namespace Campus.Story
{
    [Serializable]
    public sealed class StoryGlassSettings
    {
        internal const float DefaultTransparency = .60f;
        internal const float DefaultBlur = .85f;

        public float transparency = DefaultTransparency;
        public float blur = DefaultBlur;
    }

    static class StoryCaptionGlass
    {
        internal const float DialogueCorner = 24f;
        internal static readonly int BackdropId = Shader.PropertyToID("_StoryCaptionBackdrop");
        static readonly int TintId = Shader.PropertyToID("_GlassTint");
        static readonly int AccentId = Shader.PropertyToID("_SpeakerAccent");
        static readonly int LiquidId = Shader.PropertyToID("_Liquid");
        static readonly int DarkId = Shader.PropertyToID("_Dark");
        static readonly int FlatId = Shader.PropertyToID("_Flat");
        static readonly int RadiusId = Shader.PropertyToID("_RadiusFraction");
        static readonly int LensId = Shader.PropertyToID("_GlassLens");
        static readonly int FinishId = Shader.PropertyToID("_GlassFinish");
        static readonly int CardId = Shader.PropertyToID("_Card");
        static readonly int BlurScaleId = Shader.PropertyToID("_StoryCaptionBlurScale");
        static readonly int PressId = Shader.PropertyToID("_SelectionPress");
        static readonly int ScaleId = Shader.PropertyToID("_StoryCaptionPixelsPerDp");

        internal static Camera Camera { get; private set; }

        internal static void SetCamera(Camera camera, float blur = StoryGlassSettings.DefaultBlur)
        {
            Camera = camera;
            Shader.SetGlobalTexture(BackdropId, Texture2D.blackTexture);
            Shader.SetGlobalFloat(BlurScaleId, BlurScale(blur));
            SetDisplayScale(Screen.width / DesignSystemMetrics.LogicalWidth);
        }

        static float BlurScale(float blur) => Mathf.Clamp01(blur) / StoryGlassSettings.DefaultBlur;

        internal static void SetDisplayScale(float pixelsPerDp) => Shader.SetGlobalFloat(ScaleId, pixelsPerDp);

        internal static Material Create(bool liquid, bool dark = true)
        {
            var shader = Resources.Load<Shader>("StorySystem/StoryCaptionGlass");
            if (shader == null || !shader.isSupported) return null;
            var material = new Material(shader) { hideFlags = HideFlags.DontSave };
            Apply(material, liquid, dark);
            return material;
        }

        static void Apply(Material material, bool liquid, bool dark)
        {
            var tint = dark
                ? new Color(.10f, .11f, .14f, liquid ? .84f : .88f)
                : new Color(1, 1, 1, liquid ? .53f : .70f);
            material.SetColor(TintId, tint);
            material.SetFloat(LiquidId, liquid ? 1 : 0);
            material.SetFloat(DarkId, dark ? 1 : 0);
        }

        internal static Material CreateDialogue(bool liquid, bool dark)
        {
            var material = Create(liquid, dark);
            if (material == null) return null;
            material.SetFloat(RadiusId, DialogueCorner / DesignSystemMetrics.LogicalShortSide);
            if (!liquid) return material;
            material.SetColor(TintId, CatalogTint(dark, dark ? .4f : .6f));
            material.SetVector(LensId, new Vector4(DialogueCorner, 24, 48, 1));
            material.SetVector(FinishId, new Vector4(dark ? 0 : 8, dark ? 0 : .2f, .38f, 0));
            return material;
        }

        internal static Material CreateHistorySurface(bool liquid, bool preview, StoryGlassSettings settings)
        {
            if (!liquid) return null;
            var material = Create(true);
            if (material == null) return null;
            material.SetVector(LensId, new Vector4(preview ? 26 : 32, 24, 48, 1));
            material.SetVector(FinishId, new Vector4(8, -.08f, .38f, 0));
            material.SetColor(TintId, preview ? new Color32(35, 41, 52, 184) : new Color32(20, 24, 31, 208));
            ApplySurfaceSettings(material, settings);
            var tint = material.GetColor(TintId);
            tint.a = Mathf.Max(tint.a, preview ? .72f : .87f);
            material.SetColor(TintId, tint);
            return material;
        }

        internal static Material CreateHistoryControl(bool liquid)
        {
            if (!liquid) return null;
            var material = Create(true);
            if (material == null) return null;
            material.SetVector(LensId, new Vector4(24, 12, 24, 0));
            material.SetVector(FinishId, new Vector4(2, -.02f, .50f, 1));
            material.SetColor(TintId, new Color32(30, 36, 46, 184));
            return material;
        }

        internal static void ApplySurfaceSettings(Material material, StoryGlassSettings settings)
        {
            if (material == null) return;
            var tint = material.GetColor(TintId);
            float transparency = Mathf.Clamp01(settings.transparency);
            float baseline = StoryGlassSettings.DefaultTransparency;
            tint.a = transparency <= baseline
                ? Mathf.Lerp(1, tint.a, transparency / baseline)
                : Mathf.Lerp(tint.a, 0, (transparency - baseline) / (1 - baseline));
            material.SetColor(TintId, tint);
            material.SetFloat(CardId, 1);
        }

        internal static Material CreateToolbar(bool liquid, bool dark)
        {
            var material = Create(liquid, dark);
            if (material == null) return null;
            if (liquid)
            {
                material.SetColor(TintId, CatalogTint(dark, .4f));
                material.SetVector(LensId, new Vector4(32, 24, 24, 0));
                material.SetVector(FinishId, new Vector4(0, 0, .5f, 1));
            }
            else
            {
                material.SetFloat(RadiusId, .041f);
            }
            return material;
        }

        internal static Material CreateSelection(bool dark, bool liquid = false)
        {
            var material = Create(liquid, dark);
            if (material == null) return null;
            material.SetFloat(FlatId, 1);
            if (liquid)
            {
                material.SetColor(TintId, CatalogTint(dark, .4f));
                material.SetVector(LensId, new Vector4(32, 10, 14, 0));
                material.SetVector(FinishId, new Vector4(0, 0, .5f, 1));
                return material;
            }
            material.SetFloat(RadiusId, .027f);
            material.SetColor(TintId, dark ? new Color(.46f, .57f, .84f, .31f)
                : new Color(.30f, .45f, .77f, .17f));
            return material;
        }

        internal static void SetSelectionPress(Material material, float progress)
        {
            if (material != null) material.SetFloat(PressId, Mathf.Clamp01(progress));
        }

        static Color CatalogTint(bool dark, float opacity)
        {
            var tint = dark ? new Color32(18, 18, 18, 255) : new Color32(250, 250, 250, 255);
            return new Color(tint.r / 255f, tint.g / 255f, tint.b / 255f, opacity);
        }

        internal static Material CreateControl(bool liquid, bool dark, bool selected)
        {
            var material = Create(liquid, dark);
            if (material == null) return null;
            material.SetFloat(RadiusId, .1f);
            if (selected)
                material.SetColor(TintId, dark ? new Color(.23f, .27f, .38f, .87f)
                    : new Color(.81f, .86f, .99f, .87f));
            return material;
        }

        internal static Material CreateNameplate(bool liquid, bool dark)
        {
            var material = CreateControl(liquid, dark, selected: false);
            SetNameplateAccent(material, new Color32(175, 190, 220, 255));
            return material;
        }

        internal static void SetNameplateAccent(Material material, Color accent)
        {
            if (material == null) return;
            accent = Color.Lerp(accent, Color.white, .22f);
            accent.a = 1;
            material.SetColor(AccentId, accent);
        }

        internal static Button AddButton(RectTransform rect, Material material, Color fallback)
        {
            var image = rect.gameObject.AddComponent<Image>();
            var button = rect.gameObject.AddComponent<Button>();
            var colors = button.colors;
            if (material != null)
            {
                image.material = material;
                button.targetGraphic = image;
                colors.pressedColor = new Color(1, 1, 1, .68f);
            }
            else
            {
                image.color = Color.clear;
                var surface = DesignSurfaceBinding.CreateSurface(rect);
                surface.SetAppearance(fallback, Color.clear, 24, Color.clear, Color.clear, false, false);
                button.targetGraphic = surface;
                colors.pressedColor = new Color(.82f, .78f, .85f);
            }
            button.colors = colors;
            return button;
        }
    }
}
