using UnityEngine;

namespace Campus.Chat
{
    /// <summary>Right-aligned conversation ticks. Geometry is rebuilt only when its state changes.</summary>
    [AddComponentMenu("Campus Chat/History Rail Graphic")]
    [RequireComponent(typeof(CanvasRenderer))]
    public sealed class HistoryRailGraphic : UnityEngine.UI.MaskableGraphic
    {
        public const int MaximumTicks = 50;
        int turnCount, selectedIndex = -1;
        Color inactiveColor = new Color(1, 1, 1, .24f), activeColor = Color.white;

        public void Configure(int count, int selected, Color inactive, Color active)
        {
            count = Mathf.Clamp(count, 0, MaximumTicks);
            selected = count == 0 ? -1 : Mathf.Clamp(selected, 0, count - 1);
            if (turnCount == count && selectedIndex == selected && inactiveColor == inactive && activeColor == active) return;
            turnCount = count; selectedIndex = selected; inactiveColor = inactive; activeColor = active;
            SetVerticesDirty();
        }

        /// <summary>Oldest is 1 (top), newest is 0 (bottom); a single turn is centred.</summary>
        public float PositionForIndex(int index)
        {
            if (turnCount <= 1) return .5f;
            return 1 - Mathf.Clamp(index, 0, turnCount - 1) / (float)(turnCount - 1);
        }

        public int IndexForNormalized(float normalizedPosition)
        {
            if (turnCount == 0) return -1;
            if (turnCount == 1) return 0;
            return Mathf.Clamp(Mathf.RoundToInt((1 - Mathf.Clamp01(normalizedPosition)) * (turnCount - 1)), 0, turnCount - 1);
        }

        protected override void OnPopulateMesh(UnityEngine.UI.VertexHelper vh)
        {
            vh.Clear();
            var rect = rectTransform.rect;
            if (rect.width <= 0 || rect.height <= 0) return;
            int ticks = turnCount;
            if (ticks == 0) return;
            // A narrow visible rail can live inside a full 48dp transparent touch target.
            float right = rect.xMax - Mathf.Min(8, rect.width * .15f);
            float top = rect.yMax - 2, bottom = rect.yMin + 2;
            float selectedPosition = PositionForIndex(selectedIndex);
            float pitch = ticks > 1 ? (top - bottom) / (ticks - 1) : top - bottom;
            for (int i = 0; i < ticks; i++)
            {
                float position = ticks == 1 ? .5f : 1 - i / (float)(ticks - 1);
                float distance = turnCount > 0 ? Mathf.Abs(position - selectedPosition) * Mathf.Max(1, ticks - 1) : 20;
                // Exactly one tick per visible turn; the selected tick is drawn separately.
                if (turnCount > 0 && distance < .42f) continue;
                float proximity = Mathf.Clamp01(1 - distance / 4);
                float width = Mathf.Min(rect.width - 4, Mathf.Lerp(6, 23, proximity * proximity));
                Color line = Color.Lerp(inactiveColor, activeColor, proximity * .42f);
                if (turnCount == 0) line.a *= .45f;
                float y = Mathf.Lerp(bottom, top, position);
                Quad(vh, right - width, y - .8f, right, y + .8f, line * color);
            }
            if (turnCount > 0)
            {
                float y = Mathf.Lerp(bottom, top, selectedPosition);
                float width = Mathf.Min(rect.width - 4, 31);
                float thickness = Mathf.Min(2, Mathf.Max(1, pitch * .32f));
                Quad(vh, right - width, y - thickness * .5f, right, y + thickness * .5f, activeColor * color);
            }
        }

        static void Quad(UnityEngine.UI.VertexHelper vh, float left, float bottom, float right, float top, Color tint)
        {
            if (right <= left || top <= bottom) return;
            int start = vh.currentVertCount;
            vh.AddVert(new Vector3(left, bottom), tint, Vector2.zero);
            vh.AddVert(new Vector3(left, top), tint, Vector2.zero);
            vh.AddVert(new Vector3(right, top), tint, Vector2.zero);
            vh.AddVert(new Vector3(right, bottom), tint, Vector2.zero);
            vh.AddTriangle(start, start + 1, start + 2);
            vh.AddTriangle(start, start + 2, start + 3);
        }
    }
}
