using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class DesignInputBinding : MonoBehaviour, ISelectHandler, IDeselectHandler
    {
        TMP_InputField input;
        DesignSurfaceBinding surface;
        public void Initialize(TMP_InputField target)
        {
            input = target;
            var image = target.targetGraphic as UnityEngine.UI.Image ?? target.GetComponent<UnityEngine.UI.Image>();
            if (image != null)
            {
                DesignSystemTheme.BindSurface(image, DesignSurfaceRole.Input);
                surface = image.GetComponent<DesignSurfaceBinding>();
            }
            target.transition = UnityEngine.UI.Selectable.Transition.None;
            DesignSystemMetrics.EnsureTouchTarget(target); Apply();
        }
        void OnEnable() { DesignSystemTheme.Changed += Apply; if (input != null) Apply(); }
        void OnDisable() { DesignSystemTheme.Changed -= Apply; }
        public void OnSelect(BaseEventData data) { surface?.SetFocus(true); }
        public void OnDeselect(BaseEventData data) { surface?.SetFocus(false); }
        void Apply()
        {
            if (input == null) return;
            var p = DesignSystemTheme.Palette;
            DesignSystemTheme.BindText(input.textComponent, DesignTextRole.Body);
            if (input.placeholder is TMP_Text placeholder) DesignSystemTheme.BindText(placeholder, DesignTextRole.Muted);
            input.customCaretColor = true; input.caretColor = p.Accent;
            input.selectionColor = DesignSystemTheme.Alpha(p.Focus, .22f);
            surface?.SetFocus(input.isFocused);
        }
    }
}
