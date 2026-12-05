using UnityEngine;

namespace Campus.Showcase
{
    public enum DesignTypeSize { Caption, Body, Heading, Display }

    public static class DesignSystemMetrics
    {
        public const float TouchSize = 48, Gap = 8, BottomPadding = 16;
        /// <summary>Final logical canvas width override for deterministic Editor QA. Zero restores automatic sizing.</summary>
        public static float LogicalWidthOverride { get; set; }
        public static float LogicalShortSide
        {
            get
            {
                float shortPixels = Mathf.Min(Screen.width, Screen.height), dpi = Screen.dpi;
                if (Application.platform == RuntimePlatform.Android && dpi >= 120 && dpi <= 800)
                {
                    float candidate = shortPixels * 160 / dpi;
                    if (candidate >= 300 && candidate <= 600) return Mathf.Clamp(candidate, 360, 430);
                }
                return 390;
            }
        }
        public static float LogicalWidth => LogicalWidthOverride > 0 ? LogicalWidthOverride :
            LogicalShortSide * Mathf.Max(1, Screen.width / Mathf.Max(1f, Screen.height));
        public static float Dp(float value) => value;
        public static float TypeSize(DesignTypeSize size) => size == DesignTypeSize.Caption ? 12 :
            size == DesignTypeSize.Heading ? 22 : size == DesignTypeSize.Display ? 32 : 16;

        public static void ConfigureCanvas(Canvas canvas, float logicalWidth = 0)
        {
            if (canvas == null) return;
            var scaler = canvas.GetComponent<UnityEngine.UI.CanvasScaler>() ?? canvas.gameObject.AddComponent<UnityEngine.UI.CanvasScaler>();
            float width = logicalWidth > 0 ? logicalWidth : LogicalWidth;
            scaler.uiScaleMode = UnityEngine.UI.CanvasScaler.ScaleMode.ScaleWithScreenSize;
            scaler.referenceResolution = new Vector2(width, width * Screen.height / Mathf.Max(1f, Screen.width));
            scaler.screenMatchMode = UnityEngine.UI.CanvasScaler.ScreenMatchMode.MatchWidthOrHeight;
            scaler.matchWidthOrHeight = 0;
            scaler.referencePixelsPerUnit = 100;
        }

        public static void EnsureTouchTarget(UnityEngine.UI.Selectable target)
        {
            if (target == null) return;
            var layout = target.GetComponent<UnityEngine.UI.LayoutElement>() ?? target.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            layout.minWidth = Mathf.Max(TouchSize, layout.minWidth); layout.minHeight = Mathf.Max(TouchSize, layout.minHeight);
        }

        /// <summary>Use on a direct, stretched canvas child. Call again after orientation or safe-area changes.</summary>
        public static void ApplySafeArea(RectTransform target)
        {
            if (target == null || Screen.width <= 0 || Screen.height <= 0) return;
            var safe = Screen.safeArea;
            target.anchorMin = new Vector2(safe.xMin / Screen.width, safe.yMin / Screen.height);
            target.anchorMax = new Vector2(safe.xMax / Screen.width, safe.yMax / Screen.height);
            target.offsetMin = target.offsetMax = Vector2.zero;
        }

        public static float KeyboardInset(Canvas canvas, float baselineScreenHeight = 0)
        {
            if (!TouchScreenKeyboard.visible || canvas == null) return 0;
            var keyboard = TouchScreenKeyboard.area;
            if (keyboard.height <= 0) return 0;
            float resized = baselineScreenHeight - Screen.height;
            if (baselineScreenHeight > 0 && resized >= keyboard.height - 24) return 0;
            float physical = Mathf.Clamp(keyboard.yMax, 0, Screen.height) - Mathf.Clamp(keyboard.yMin, 0, Screen.height);
            return Mathf.Max(0, physical / Mathf.Max(.01f, canvas.scaleFactor));
        }
    }
}
