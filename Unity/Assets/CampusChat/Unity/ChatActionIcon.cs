using UnityEngine;

namespace Campus.Chat
{
    public enum ChatIcon { Chat, Send, Plus, Close, Stop, Back }

    /// <summary>Small line icons independent of font coverage. The surrounding button owns its touch target.</summary>
    [RequireComponent(typeof(CanvasRenderer))]
    public sealed class ChatActionIcon : UnityEngine.UI.MaskableGraphic
    {
        ChatIcon icon;
        Color tint = Color.white;

        public void Configure(ChatIcon value, Color iconColor)
        {
            icon = value; tint = iconColor; raycastTarget = false; SetVerticesDirty();
        }

        protected override void OnPopulateMesh(UnityEngine.UI.VertexHelper vh)
        {
            vh.Clear();
            var rect = rectTransform.rect;
            if (rect.width <= 0 || rect.height <= 0) return;
            float size = Mathf.Min(26, Mathf.Min(rect.width, rect.height) - 4);
            if (size <= 0) return;
            float scale = size / 24;
            Vector2 origin = rect.center;
            Color ink = tint * color;
            if (icon == ChatIcon.Chat)
            {
                // Closed bubble with a short lower-left tail.
                Line(vh, origin, scale, -7, 8, 7, 8, ink);
                Arc(vh, origin, scale, 7, 5, 3, 90, 0, ink);
                Line(vh, origin, scale, 10, 5, 10, -3, ink);
                Arc(vh, origin, scale, 7, -3, 3, 0, -90, ink);
                Line(vh, origin, scale, 7, -6, -2, -6, ink);
                Line(vh, origin, scale, -2, -6, -8, -10, ink);
                Line(vh, origin, scale, -8, -10, -8, -5.8f, ink);
                Arc(vh, origin, scale, -7, -3, 3, -110, -180, ink);
                Line(vh, origin, scale, -10, -3, -10, 5, ink);
                Arc(vh, origin, scale, -7, 5, 3, 180, 90, ink);
            }
            else if (icon == ChatIcon.Send)
            {
                Line(vh, origin, scale, -9, 9, 11, 0, ink);
                Line(vh, origin, scale, 11, 0, -9, -9, ink);
                Line(vh, origin, scale, -9, -9, -5, 0, ink);
                Line(vh, origin, scale, -5, 0, -9, 9, ink);
                Line(vh, origin, scale, -5, 0, 10, 0, ink);
            }
            else if (icon == ChatIcon.Plus)
            {
                Line(vh, origin, scale, -8, 0, 8, 0, ink);
                Line(vh, origin, scale, 0, -8, 0, 8, ink);
            }
            else if (icon == ChatIcon.Close)
            {
                Line(vh, origin, scale, -7, -7, 7, 7, ink);
                Line(vh, origin, scale, -7, 7, 7, -7, ink);
            }
            else if (icon == ChatIcon.Stop)
            {
                Line(vh, origin, scale, -7, -7, -7, 7, ink);
                Line(vh, origin, scale, -7, 7, 7, 7, ink);
                Line(vh, origin, scale, 7, 7, 7, -7, ink);
                Line(vh, origin, scale, 7, -7, -7, -7, ink);
            }
            else
            {
                Line(vh, origin, scale, -9, 0, 9, 0, ink);
                Line(vh, origin, scale, -9, 0, -2, 7, ink);
                Line(vh, origin, scale, -9, 0, -2, -7, ink);
            }
        }

        static void Arc(UnityEngine.UI.VertexHelper vh, Vector2 origin, float scale,
            float cx, float cy, float radius, float start, float end, Color ink)
        {
            const int segments = 6;
            for (int i = 0; i < segments; i++)
            {
                float a = Mathf.Lerp(start, end, i / (float)segments) * Mathf.Deg2Rad;
                float b = Mathf.Lerp(start, end, (i + 1) / (float)segments) * Mathf.Deg2Rad;
                Line(vh, origin, scale, cx + Mathf.Cos(a) * radius, cy + Mathf.Sin(a) * radius,
                    cx + Mathf.Cos(b) * radius, cy + Mathf.Sin(b) * radius, ink);
            }
        }

        static void Line(UnityEngine.UI.VertexHelper vh, Vector2 origin, float scale,
            float ax, float ay, float bx, float by, Color ink)
        {
            Vector2 a = origin + new Vector2(ax, ay) * scale, b = origin + new Vector2(bx, by) * scale;
            Vector2 difference = b - a;
            if (difference.sqrMagnitude < .0001f) return;
            Vector2 normal = new Vector2(-difference.y, difference.x).normalized; // 2dp total stroke.
            int first = vh.currentVertCount;
            vh.AddVert(a - normal, ink, Vector2.zero); vh.AddVert(a + normal, ink, Vector2.zero);
            vh.AddVert(b + normal, ink, Vector2.zero); vh.AddVert(b - normal, ink, Vector2.zero);
            vh.AddTriangle(first, first + 1, first + 2); vh.AddTriangle(first, first + 2, first + 3);
        }
    }
}
