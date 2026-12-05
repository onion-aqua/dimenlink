using UnityEngine;

namespace Campus.Chat
{
    /// <summary>Transparent native pill surface, without reflection, rim, blur or texture sampling.</summary>
    [RequireComponent(typeof(CanvasRenderer))]
    public sealed class ChatGlassGraphic : UnityEngine.UI.MaskableGraphic
    {
        const int CornerSteps = 10;
        const int PointCount = (CornerSteps + 1) * 4;
        readonly Vector2[] outside = new Vector2[PointCount], inside = new Vector2[PointCount];
        Color topColor = new Color(.18f, .20f, .24f, .35f);
        Color bottomColor = new Color(.18f, .20f, .24f, .35f);
        Color borderColor = new Color(1, 1, 1, .18f);
        float radius = 28;

        public void Configure(Color top, Color bottom, Color border, float radius)
        {
            topColor = top; bottomColor = bottom; borderColor = border; this.radius = Mathf.Max(0, radius);
            SetVerticesDirty();
        }

        protected override void OnPopulateMesh(UnityEngine.UI.VertexHelper vh)
        {
            vh.Clear();
            Rect rect = rectTransform.rect;
            if (rect.width <= 0 || rect.height <= 0) return;
            Outline(rect, radius, outside);
            Fill(vh, rect, outside);
            // One logical pixel follows the CanvasScaler, like the rest of the mobile UI.
            const float borderWidth = 1;
            if (borderColor.a <= 0 || rect.width <= borderWidth * 2 || rect.height <= borderWidth * 2) return;
            var inset = new Rect(rect.xMin + borderWidth, rect.yMin + borderWidth,
                rect.width - borderWidth * 2, rect.height - borderWidth * 2);
            Outline(inset, Mathf.Max(0, radius - borderWidth), inside);
            int first = vh.currentVertCount;
            Color tint = borderColor * color;
            for (int i = 0; i < PointCount; i++)
            {
                vh.AddVert(outside[i], tint, Vector2.zero);
                vh.AddVert(inside[i], tint, Vector2.zero);
            }
            for (int i = 0; i < PointCount; i++)
            {
                int next = (i + 1) % PointCount;
                vh.AddTriangle(first + i * 2, first + next * 2, first + next * 2 + 1);
                vh.AddTriangle(first + i * 2, first + next * 2 + 1, first + i * 2 + 1);
            }
        }

        void Fill(UnityEngine.UI.VertexHelper vh, Rect rect, Vector2[] points)
        {
            if (topColor.a <= 0 && bottomColor.a <= 0) return;
            int first = vh.currentVertCount;
            vh.AddVert(rect.center, Color.Lerp(bottomColor, topColor, .5f) * color, Vector2.zero);
            for (int i = 0; i < PointCount; i++)
            {
                float fraction = Mathf.InverseLerp(rect.yMin, rect.yMax, points[i].y);
                vh.AddVert(points[i], Color.Lerp(bottomColor, topColor, fraction) * color, Vector2.zero);
            }
            for (int i = 0; i < PointCount; i++) vh.AddTriangle(first, first + 1 + i, first + 1 + (i + 1) % PointCount);
        }

        static void Outline(Rect rect, float rounding, Vector2[] points)
        {
            float r = Mathf.Clamp(rounding, 0, Mathf.Min(rect.width, rect.height) * .5f);
            int index = 0;
            for (int corner = 0; corner < 4; corner++)
            {
                Vector2 centre = new Vector2(corner == 0 || corner == 3 ? rect.xMax - r : rect.xMin + r,
                    corner < 2 ? rect.yMax - r : rect.yMin + r);
                for (int step = 0; step <= CornerSteps; step++)
                {
                    float angle = (corner * 90 + step * 90f / CornerSteps) * Mathf.Deg2Rad;
                    points[index++] = centre + new Vector2(Mathf.Cos(angle), Mathf.Sin(angle)) * r;
                }
            }
        }
    }
}
