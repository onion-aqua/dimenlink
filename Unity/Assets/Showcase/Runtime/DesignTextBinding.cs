using TMPro;
using UnityEngine;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class DesignTextBinding : MonoBehaviour
    {
        public DesignTextRole Role { get; private set; }
        TMP_Text target;
        float originalTracking;
        bool initialized, colorOverridden;
        Color colorOverride;
        public void Initialize(TMP_Text text, DesignTextRole role)
        {
            target = text; Role = role; colorOverridden = false;
            if (!initialized) { originalTracking = text.characterSpacing; initialized = true; }
            Apply();
        }
        void OnEnable() { DesignSystemTheme.Changed += Apply; if (initialized) Apply(); }
        void OnDisable() { DesignSystemTheme.Changed -= Apply; }
        public void SetColorOverride(Color value) { colorOverride = value; colorOverridden = true; if (target != null) target.color = value; }
        public void Apply()
        {
            if (target == null) return;
            var p = DesignSystemTheme.Palette;
            var font = Role == DesignTextRole.Display ? p.DisplayFont :
                Role == DesignTextRole.Heading || Role == DesignTextRole.Label ? p.LabelFont : p.BodyFont;
            if (font != null) target.font = font;
            target.color = colorOverridden ? colorOverride : DesignSystemTheme.TextColor(Role);
            var size = Role == DesignTextRole.Display ? DesignTypeSize.Display : Role == DesignTextRole.Heading ? DesignTypeSize.Heading :
                Role == DesignTextRole.Muted ? DesignTypeSize.Caption : DesignTypeSize.Body;
            target.fontSize = DesignSystemMetrics.TypeSize(size);
            target.enableAutoSizing = false;
            target.characterSpacing = Role == DesignTextRole.Display && p.Kind == DesignSystemKind.Overture ? -1.1f :
                Role == DesignTextRole.Label && p.Kind == DesignSystemKind.Lattice ? 1.5f : originalTracking;
            target.fontStyle = Role == DesignTextRole.Display && p.Kind == DesignSystemKind.Overture ? FontStyles.Normal : target.fontStyle;
        }
    }
}
