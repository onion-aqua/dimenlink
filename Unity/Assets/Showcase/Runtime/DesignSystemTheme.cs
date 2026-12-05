using System;
using TMPro;
using UnityEngine;

namespace Campus.Showcase
{
    public enum DesignSystemKind { Overture, Lens, Lattice }
    public enum DesignTextRole { Body, Heading, Display, Label, Muted, Accent, OnAccent, Danger }
    public enum DesignSurfaceRole { Canvas, Panel, Elevated, Inset, Input, Accent, Selected, Divider }

    /// <summary>Semantic tokens transcribed from the licensed design-systems source; geometry is native uGUI.</summary>
    public sealed class DesignSystemPalette
    {
        public DesignSystemKind Kind { get; internal set; }
        public Color Bg, Surface, Raised, Inset, Text, Muted, Subtle, Border, SoftBorder;
        public Color Accent, OnAccent, Focus, Cold, Success, Danger;
        public float PanelRadius, ControlRadius, Radius, Spacing = 8, ControlHeight = 48, TransitionSeconds;
        public TMP_FontAsset BodyFont, DisplayFont, LabelFont;
        public Color Background => Bg;
        public Color Panel => Surface;
        public Color Elevated => Raised;
        public Color Line => Border;
        public Color AccentText => OnAccent;
    }

    /// <summary>Persistent theme selection. Call on Unity's main thread, like all uGUI operations.</summary>
    public static class DesignSystemTheme
    {
        const string ThemeKey = "Campus.DesignSystem.Theme.v1";
        const string MotionKey = "Campus.DesignSystem.ReduceMotion.v1";
        static DesignSystemPalette palette;
        static DesignSystemKind current;
        static bool initialized, reduceMotion;
        public static event Action Changed;

        public static DesignSystemKind Current { get { EnsureInitialized(); return current; } }
        public static DesignSystemPalette Palette { get { EnsureInitialized(); return palette; } }
        public static bool ReduceMotion
        {
            get { EnsureInitialized(); return reduceMotion; }
            set
            {
                EnsureInitialized(); if (reduceMotion == value) return;
                reduceMotion = value; PlayerPrefs.SetInt(MotionKey, value ? 1 : 0); PlayerPrefs.Save(); Changed?.Invoke();
            }
        }

        [RuntimeInitializeOnLoadMethod(RuntimeInitializeLoadType.SubsystemRegistration)]
        static void ResetStatics() { initialized = false; palette = null; Changed = null; }

        static void EnsureInitialized()
        {
            if (initialized) return;
            initialized = true;
            int saved = PlayerPrefs.GetInt(ThemeKey, (int)DesignSystemKind.Overture);
            current = Enum.IsDefined(typeof(DesignSystemKind), saved) ? (DesignSystemKind)saved : DesignSystemKind.Overture;
            reduceMotion = PlayerPrefs.GetInt(MotionKey, 0) != 0;
            palette = Create(current);
        }

        public static void Set(DesignSystemKind kind)
        {
            EnsureInitialized();
            if (!Enum.IsDefined(typeof(DesignSystemKind), kind)) throw new ArgumentOutOfRangeException(nameof(kind));
            if (current == kind) return;
            current = kind; palette = Create(kind);
            PlayerPrefs.SetInt(ThemeKey, (int)kind); PlayerPrefs.Save(); Changed?.Invoke();
        }

        public static void Cycle() => Set((DesignSystemKind)(((int)Current + 1) % 3));
        public static string DisplayName => Current == DesignSystemKind.Overture ? "序曲 · Overture" :
            Current == DesignSystemKind.Lens ? "透镜 · Lens" : "点阵 · Lattice";

        public static void BindText(TMP_Text text, DesignTextRole role)
        {
            if (text == null) return;
            var binding = text.GetComponent<DesignTextBinding>() ?? text.gameObject.AddComponent<DesignTextBinding>();
            binding.Initialize(text, role);
        }
        public static void BindText(TMP_Text text, string role) => BindText(text, ParseTextRole(role));
        public static void BindSurface(UnityEngine.UI.Image image, DesignSurfaceRole role)
        {
            if (image == null) return;
            var binding = image.GetComponent<DesignSurfaceBinding>() ?? image.gameObject.AddComponent<DesignSurfaceBinding>();
            binding.Initialize(image, role);
        }
        public static void BindSurface(UnityEngine.UI.Image image, string role) => BindSurface(image, ParseSurfaceRole(role));
        public static void StyleButton(UnityEngine.UI.Button button, TMP_Text label, bool selected = false, string variant = null)
        {
            if (button == null) return;
            var binding = button.GetComponent<DesignButtonBinding>() ?? button.gameObject.AddComponent<DesignButtonBinding>();
            binding.Initialize(button, label, selected, variant);
        }
        public static void SetSelected(UnityEngine.UI.Button button, bool selected)
        {
            if (button == null) return;
            var binding = button.GetComponent<DesignButtonBinding>();
            if (binding == null) StyleButton(button, button.GetComponentInChildren<TMP_Text>(true), selected);
            else binding.SetSelected(selected);
        }
        public static void StyleInput(TMP_InputField input)
        {
            if (input == null) return;
            var binding = input.GetComponent<DesignInputBinding>() ?? input.gameObject.AddComponent<DesignInputBinding>();
            binding.Initialize(input);
        }

        public static Color TextColor(DesignTextRole role)
        {
            var p = Palette;
            switch (role)
            {
                case DesignTextRole.Muted: return p.Muted;
                case DesignTextRole.Accent: return p.Accent;
                case DesignTextRole.OnAccent: return p.OnAccent;
                case DesignTextRole.Danger: return p.Danger;
                default: return p.Text;
            }
        }

        static DesignTextRole ParseTextRole(string value)
        {
            if (string.IsNullOrEmpty(value)) return DesignTextRole.Body;
            if (string.Equals(value, "title", StringComparison.OrdinalIgnoreCase)) return DesignTextRole.Heading;
            if (string.Equals(value, "caption", StringComparison.OrdinalIgnoreCase) || string.Equals(value, "secondary", StringComparison.OrdinalIgnoreCase)) return DesignTextRole.Muted;
            return Enum.TryParse(value, true, out DesignTextRole role) ? role : DesignTextRole.Body;
        }
        static DesignSurfaceRole ParseSurfaceRole(string value)
        {
            if (string.IsNullOrEmpty(value)) return DesignSurfaceRole.Panel;
            switch (value.ToLowerInvariant())
            {
                case "bg": case "background": return DesignSurfaceRole.Canvas;
                case "surface": return DesignSurfaceRole.Panel;
                case "raised": return DesignSurfaceRole.Elevated;
                case "line": case "border": return DesignSurfaceRole.Divider;
                default: return Enum.TryParse(value, true, out DesignSurfaceRole role) ? role : DesignSurfaceRole.Panel;
            }
        }

        static DesignSystemPalette Create(DesignSystemKind kind)
        {
            var p = new DesignSystemPalette { Kind = kind };
            // Paper is Overture's documented warm-print theme; it keeps a portrait app readable over the stage.
            if (kind == DesignSystemKind.Overture)
            {
                p.Bg = Hex("eee8dc"); p.Surface = Hex("e5ddce"); p.Raised = Hex("f4eee3"); p.Inset = Hex("ddd3c3");
                p.Text = Hex("211a16"); p.Muted = Hex("65584d"); p.Subtle = Hex("88796b");
                p.Border = Hex("a39483"); p.SoftBorder = Hex("cfc2b1"); p.Accent = Hex("a02b1d"); p.OnAccent = Hex("fff8ef");
                p.Cold = Hex("1f4a8f"); p.Focus = Hex("1d4a92"); p.Success = Hex("385328"); p.Danger = Hex("a02b1d");
                p.PanelRadius = p.ControlRadius = p.Radius = 0; p.TransitionSeconds = .18f;
            }
            else if (kind == DesignSystemKind.Lens)
            {
                // Records/green variant: source records-glass.js paper and the source success control token.
                // Solid surfaces replace expensive browser backdrop blur on Android.
                p.Bg = Hex("e7efeb"); p.Surface = Hex("eef4f0"); p.Raised = Hex("f5f8fb"); p.Inset = Hex("deebe5");
                p.Text = Hex("22252b"); p.Muted = Hex("606873"); p.Subtle = Hex("84909d");
                p.Border = Hex("99ada3"); p.SoftBorder = Hex("c5d6cc"); p.Accent = Hex("236442"); p.OnAccent = Color.white;
                p.Cold = Hex("356d9d"); p.Focus = Hex("2576e8"); p.Success = Hex("236442"); p.Danger = Hex("ae323b");
                p.PanelRadius = p.Radius = 34; p.ControlRadius = 999; p.TransitionSeconds = .16f;
            }
            else
            {
                p.Bg = Hex("07080b"); p.Surface = Hex("0d0f14"); p.Raised = Hex("151920"); p.Inset = Hex("07080b");
                p.Text = Hex("ece7da"); p.Muted = Hex("9d988c"); p.Subtle = Hex("6c685f");
                p.Border = Alpha(p.Text, .30f); p.SoftBorder = Alpha(p.Text, .14f); p.Accent = Hex("ff5a1f"); p.OnAccent = Hex("07080b");
                p.Cold = Hex("7fd8ff"); p.Focus = Hex("7fd8ff"); p.Success = Hex("b6d3bf"); p.Danger = Hex("ff927c");
                p.PanelRadius = p.Radius = 12; p.ControlRadius = 999; p.TransitionSeconds = .16f;
            }
            var fallback = Resources.Load<TMP_FontAsset>("ShowcaseUIFont") ?? TMP_Settings.defaultFontAsset;
            p.BodyFont = Resources.Load<TMP_FontAsset>("DesignSystems/Manrope-Regular") ?? fallback;
            p.LabelFont = Resources.Load<TMP_FontAsset>("DesignSystems/Manrope-Semibold") ?? p.BodyFont;
            p.DisplayFont = kind == DesignSystemKind.Overture ? Resources.Load<TMP_FontAsset>("DesignSystems/BodoniModa-Regular") ?? p.BodyFont : p.LabelFont;
            return p;
        }

        public static Color Hex(string value)
        {
            return ColorUtility.TryParseHtmlString("#" + value.TrimStart('#'), out var color) ? color : Color.magenta;
        }
        public static Color Alpha(Color color, float alpha) { color.a = alpha; return color; }
    }
}
