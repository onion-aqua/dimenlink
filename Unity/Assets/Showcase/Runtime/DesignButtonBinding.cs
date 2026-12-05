using System;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class DesignButtonBinding : MonoBehaviour, IPointerEnterHandler, IPointerExitHandler,
        IPointerDownHandler, IPointerUpHandler, ISelectHandler, IDeselectHandler
    {
        UnityEngine.UI.Button button;
        TMP_Text label;
        DesignSystemSurface surface;
        string variant;
        bool selected, hovered, pressed, focused, lastEnabled;
        public bool IsSelected => selected;
        public void Initialize(UnityEngine.UI.Button target, TMP_Text text, bool selection, string style)
        {
            button = target; label = text; selected = selection;
            variant = string.IsNullOrWhiteSpace(style) ? "secondary" : style.ToLowerInvariant();
            var image = target.targetGraphic as UnityEngine.UI.Image ?? target.GetComponent<UnityEngine.UI.Image>();
            if (image != null) image.color = Color.clear;
            var existingSurface = target.GetComponent<DesignSurfaceBinding>();
            surface = existingSurface != null ? existingSurface.Surface : surface;
            if (surface == null) surface = DesignSurfaceBinding.CreateSurface(target.transform);
            button.transition = UnityEngine.UI.Selectable.Transition.None;
            DesignSystemMetrics.EnsureTouchTarget(button);
            if (label != null) label.raycastTarget = false;
            lastEnabled = button.IsInteractable(); Apply();
        }
        public void SetSelected(bool value) { if (selected == value) return; selected = value; Apply(); }
        void OnEnable() { DesignSystemTheme.Changed += Apply; if (button != null) Apply(); }
        void OnDisable() { DesignSystemTheme.Changed -= Apply; pressed = hovered = focused = false; if (surface != null) DesignSystemMotion.Press(surface.rectTransform, false); }
        void Update()
        {
            if (button != null && button.IsInteractable() != lastEnabled) { lastEnabled = button.IsInteractable(); Apply(); }
        }
        public void OnPointerEnter(PointerEventData data) { hovered = true; Apply(); }
        public void OnPointerExit(PointerEventData data) { hovered = false; pressed = false; AnimatePress(); Apply(); }
        public void OnPointerDown(PointerEventData data) { if (button != null && button.IsInteractable()) { pressed = true; AnimatePress(); Apply(); } }
        public void OnPointerUp(PointerEventData data) { pressed = false; AnimatePress(); Apply(); }
        public void OnSelect(BaseEventData data) { focused = true; Apply(); }
        public void OnDeselect(BaseEventData data) { focused = false; Apply(); }
        void AnimatePress() { if (surface != null) DesignSystemMotion.Press(surface.rectTransform, pressed); }
        public void Apply()
        {
            if (button == null || surface == null) return;
            var p = DesignSystemTheme.Palette;
            bool enabled = button.IsInteractable(), primary = variant == "primary", danger = variant == "danger";
            bool solid = primary || selected || danger;
            Color action = danger ? p.Danger : p.Accent;
            Color fill = solid ? action : variant == "ghost" ? Color.clear : p.Raised;
            Color border = solid ? action : p.Border;
            Color text = solid ? p.OnAccent : p.Text;
            if (hovered && enabled)
            {
                fill = solid ? Color.Lerp(fill, p.Text, .08f) : Color.Lerp(p.Raised, p.Cold, .08f);
                border = p.Cold;
            }
            if (pressed && enabled) fill = solid ? Color.Lerp(fill, p.Text, .14f) : Color.Lerp(p.Raised, p.Cold, .16f);
            if (!enabled) { fill = Color.Lerp(p.Surface, fill, .35f); border = p.SoftBorder; text = p.Subtle; }
            bool overture = p.Kind == DesignSystemKind.Overture;
            surface.SetAppearance(fill, focused && enabled ? p.Focus : border, p.ControlRadius,
                p.Kind == DesignSystemKind.Lens && !solid ? DesignSystemTheme.Alpha(Color.white, .9f) : Color.clear,
                selected ? p.OnAccent : focused ? p.Focus : p.Cold,
                overture && enabled && (selected || focused || hovered),
                p.Kind == DesignSystemKind.Lattice && selected, focused && enabled ? 1.7f : 0);
            if (label != null)
            {
                DesignSystemTheme.BindText(label, solid ? DesignTextRole.OnAccent : DesignTextRole.Label);
                label.GetComponent<DesignTextBinding>().SetColorOverride(text);
            }
        }
    }
}
