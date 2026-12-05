using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Flat, allocation-stable uGUI geometry. Rounded fills, optical rims and printed/dotted state marks.</summary>
    public sealed class DesignSystemSurface : UnityEngine.UI.MaskableGraphic
    {
        Color fill, stroke, topRim, marks;
        float radius, lineWidth = .65f, focusWidth;
        bool corners, dotted;
        readonly Vector2[] outer = new Vector2[28];
        readonly Vector2[] inner = new Vector2[28];

        public void SetAppearance(Color background, Color border, float rounding, Color highlight,
            Color indicator, bool focusCorners, bool dottedRule, float focusedWidth = 0)
        {
            fill = background; stroke = border; radius = rounding; topRim = highlight; marks = indicator;
            corners = focusCorners; dotted = dottedRule; focusWidth = focusedWidth;
            SetVerticesDirty();
        }

        protected override void OnPopulateMesh(UnityEngine.UI.VertexHelper vh)
        {
            vh.Clear(); var rect = rectTransform.rect;
            if (rect.width <= 0 || rect.height <= 0) return;
            int count = Outline(rect, radius, outer);
            if (fill.a > 0) Fill(vh, outer, count, fill);
            float thickness = Mathf.Max(lineWidth, focusWidth);
            if (stroke.a > 0 && rect.width > thickness * 2 && rect.height > thickness * 2)
            {
                var inset = new Rect(rect.xMin + thickness, rect.yMin + thickness, rect.width - thickness * 2, rect.height - thickness * 2);
                int inside = Outline(inset, Mathf.Max(0, radius - thickness), inner);
                if (inside == count) Ring(vh, outer, inner, count, stroke);
            }
            if (topRim.a > 0)
                Quad(vh, rect.xMin + Mathf.Min(radius, rect.width / 2), rect.yMax - 1.3f,
                    rect.xMax - Mathf.Min(radius, rect.width / 2), rect.yMax - .65f, topRim);
            if (dotted)
            {
                float y = rect.yMin + 2.5f;
                for (float x = rect.xMin + 8; x < rect.xMax - 8; x += 9)
                    Quad(vh, x, y, x + 1.4f, y + 1.4f, marks);
            }
            if (corners)
            {
                float length = Mathf.Min(12, Mathf.Min(rect.width, rect.height) * .24f), w = focusWidth > 0 ? 1.8f : 1;
                float inset = 3;
                for (int side = 0; side < 4; side++)
                {
                    bool right = side == 1 || side == 2, top = side < 2;
                    float x = right ? rect.xMax - inset : rect.xMin + inset, y = top ? rect.yMax - inset : rect.yMin + inset;
                    Quad(vh, right ? x - length : x, top ? y - w : y, right ? x : x + length, top ? y : y + w, marks);
                    Quad(vh, right ? x - w : x, top ? y - length : y, right ? x : x + w, top ? y : y + length, marks);
                }
            }
        }

        static int Outline(Rect r, float round, Vector2[] points)
        {
            float rad = Mathf.Clamp(round, 0, Mathf.Min(r.width, r.height) / 2);
            // Keep the vertex count equal for nested rings, even when an inner radius reaches zero.
            int index = 0;
            for (int corner = 0; corner < 4; corner++)
            {
                var center = new Vector2(corner == 0 || corner == 3 ? r.xMax - rad : r.xMin + rad,
                    corner < 2 ? r.yMax - rad : r.yMin + rad);
                for (int step = 0; step <= 6; step++)
                {
                    float angle = (corner * 90 + step * 15) * Mathf.Deg2Rad;
                    points[index++] = center + new Vector2(Mathf.Cos(angle), Mathf.Sin(angle)) * rad;
                }
            }
            return index;
        }
        static void Fill(UnityEngine.UI.VertexHelper vh, Vector2[] points, int count, Color c)
        {
            int start = vh.currentVertCount; Vector2 center = (points[0] + points[count / 2]) * .5f;
            vh.AddVert(center, c, Vector2.zero);
            for (int i = 0; i < count; i++) vh.AddVert(points[i], c, Vector2.zero);
            for (int i = 0; i < count; i++) vh.AddTriangle(start, start + 1 + i, start + 1 + (i + 1) % count);
        }
        static void Ring(UnityEngine.UI.VertexHelper vh, Vector2[] a, Vector2[] b, int count, Color c)
        {
            int start = vh.currentVertCount;
            for (int i = 0; i < count; i++) { vh.AddVert(a[i], c, Vector2.zero); vh.AddVert(b[i], c, Vector2.zero); }
            for (int i = 0; i < count; i++)
            {
                int next = (i + 1) % count;
                vh.AddTriangle(start + i * 2, start + next * 2, start + next * 2 + 1);
                vh.AddTriangle(start + i * 2, start + next * 2 + 1, start + i * 2 + 1);
            }
        }
        static void Quad(UnityEngine.UI.VertexHelper vh, float x0, float y0, float x1, float y1, Color c)
        {
            if (x1 <= x0 || y1 <= y0) return;
            int start = vh.currentVertCount;
            vh.AddVert(new Vector2(x0, y0), c, Vector2.zero); vh.AddVert(new Vector2(x0, y1), c, Vector2.zero);
            vh.AddVert(new Vector2(x1, y1), c, Vector2.zero); vh.AddVert(new Vector2(x1, y0), c, Vector2.zero);
            vh.AddTriangle(start, start + 1, start + 2); vh.AddTriangle(start, start + 2, start + 3);
        }
    }
}
