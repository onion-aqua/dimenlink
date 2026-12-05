using UnityEngine;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class DesignSurfaceBinding : MonoBehaviour
    {
        public DesignSurfaceRole Role { get; private set; }
        public DesignSystemSurface Surface { get; private set; }
        UnityEngine.UI.Image image;
        bool focused;
        public void Initialize(UnityEngine.UI.Image target, DesignSurfaceRole role)
        {
            image = target; Role = role;
            if (Surface == null) Surface = CreateSurface(target.transform);
            image.color = Color.clear;
            Apply();
        }
        public static DesignSystemSurface CreateSurface(Transform parent)
        {
            var child = new GameObject("DesignSurface", typeof(RectTransform), typeof(CanvasRenderer),
                typeof(UnityEngine.UI.LayoutElement), typeof(DesignSystemSurface));
            var rect = (RectTransform)child.transform; rect.SetParent(parent, false); rect.SetAsFirstSibling();
            rect.anchorMin = Vector2.zero; rect.anchorMax = Vector2.one; rect.offsetMin = rect.offsetMax = Vector2.zero;
            child.GetComponent<UnityEngine.UI.LayoutElement>().ignoreLayout = true;
            var graphic = child.GetComponent<DesignSystemSurface>(); graphic.raycastTarget = false;
            return graphic;
        }
        public void SetFocus(bool value) { focused = value; Apply(); }
        void OnEnable() { DesignSystemTheme.Changed += Apply; if (image != null) Apply(); }
        void OnDisable() { DesignSystemTheme.Changed -= Apply; }
        public void Apply()
        {
            if (Surface == null) return;
            var p = DesignSystemTheme.Palette;
            Color fill = p.Surface, border = p.SoftBorder;
            float radius = p.PanelRadius;
            switch (Role)
            {
                case DesignSurfaceRole.Canvas: fill = p.Bg; border = Color.clear; radius = 0; break;
                case DesignSurfaceRole.Elevated: fill = p.Raised; break;
                case DesignSurfaceRole.Inset: fill = p.Inset; break;
                case DesignSurfaceRole.Input: fill = p.Raised; border = focused ? p.Focus : p.Border; radius = p.Kind == DesignSystemKind.Lens ? 14 : p.PanelRadius; break;
                case DesignSurfaceRole.Accent: fill = p.Accent; border = Color.clear; break;
                case DesignSurfaceRole.Selected: fill = Color.Lerp(p.Surface, p.Accent, .12f); border = p.Accent; break;
                case DesignSurfaceRole.Divider: fill = p.SoftBorder; border = Color.clear; radius = 0; break;
            }
            Surface.SetAppearance(fill, border, radius,
                p.Kind == DesignSystemKind.Lens && Role != DesignSurfaceRole.Canvas ? DesignSystemTheme.Alpha(Color.white, .8f) : Color.clear,
                focused ? p.Focus : p.Accent, focused && p.Kind == DesignSystemKind.Overture,
                p.Kind == DesignSystemKind.Lattice && (Role == DesignSurfaceRole.Panel || Role == DesignSurfaceRole.Divider), focused ? 1.5f : 0);
            if (image != null) image.color = Color.clear;
        }
    }
}
