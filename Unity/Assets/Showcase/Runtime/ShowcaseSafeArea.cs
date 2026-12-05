using UnityEngine;

namespace Campus.Showcase
{
    [RequireComponent(typeof(RectTransform))]
    public sealed class ShowcaseSafeArea : MonoBehaviour
    {
        Rect last;
        Vector2Int lastSize;
        RectTransform rect;

        void Awake() { rect = GetComponent<RectTransform>(); Apply(); }
        void Update()
        {
            if (Screen.safeArea != last || lastSize.x != Screen.width || lastSize.y != Screen.height) Apply();
        }

        void Apply()
        {
            if (Screen.width < 1 || Screen.height < 1) return;
            last = Screen.safeArea;
            lastSize = new Vector2Int(Screen.width, Screen.height);
            rect.anchorMin = new Vector2(last.xMin / Screen.width, last.yMin / Screen.height);
            rect.anchorMax = new Vector2(last.xMax / Screen.width, last.yMax / Screen.height);
            rect.offsetMin = Vector2.zero;
            rect.offsetMax = Vector2.zero;
        }
    }
}
