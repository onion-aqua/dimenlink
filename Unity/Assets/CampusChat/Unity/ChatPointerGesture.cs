using System;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Campus.Chat
{
    /// <summary>One pointer owns a press, hold, and optional left swipe. Positions are screen pixels.</summary>
    [DisallowMultipleComponent]
    public sealed class ChatPointerGesture : MonoBehaviour, IPointerDownHandler, IPointerUpHandler,
        IInitializePotentialDragHandler, IBeginDragHandler, IDragHandler, IEndDragHandler, ICancelHandler
    {
        public Action<Vector2> Pressed, Held, Moved, Released, Tapped, SwipedLeft;
        public float LongPressSeconds = .32f;
        public float SwipeThreshold = 56;
        public bool IsPressed { get; private set; }
        public bool HasHeld { get; private set; }
        public int ActivePointerId { get; private set; } = int.MinValue;

        Vector2 origin, current;
        float startedAt, maximumTravel;
        bool swiped;
        Canvas canvas;
        const float TapSlop = 8, MinimumSwipeHold = .14f;

        float Scale
        {
            get
            {
                if (canvas == null) canvas = GetComponentInParent<Canvas>();
                return canvas != null ? Mathf.Max(.01f, canvas.rootCanvas.scaleFactor) : 1;
            }
        }

        public void OnPointerDown(PointerEventData data)
        {
            if (!isActiveAndEnabled || IsPressed || data.button != PointerEventData.InputButton.Left) return;
            IsPressed = true; HasHeld = swiped = false; ActivePointerId = data.pointerId;
            origin = current = data.position; maximumTravel = 0; startedAt = Time.unscaledTime;
            Pressed?.Invoke(current);
        }

        public void OnInitializePotentialDrag(PointerEventData data)
        {
            // Receive the first actual movement, so the selected history tick follows the finger directly.
            data.useDragThreshold = false;
        }
        public void OnBeginDrag(PointerEventData data) { Move(data); }
        public void OnDrag(PointerEventData data) { Move(data); }

        void Move(PointerEventData data)
        {
            if (!Owns(data)) return;
            current = data.position;
            maximumTravel = Mathf.Max(maximumTravel, Vector2.Distance(origin, current) / Scale);
            Moved?.Invoke(current);
            if (IsPressed) TrySwipe();
        }

        void Update()
        {
            if (!IsPressed) return;
            TryHold();
            if (IsPressed) TrySwipe();
        }

        void TryHold()
        {
            if (!HasHeld && Time.unscaledTime - startedAt >= Mathf.Max(.05f, LongPressSeconds))
            {
                HasHeld = true; Held?.Invoke(current);
            }
        }

        void TrySwipe()
        {
            if (swiped || (!HasHeld && Time.unscaledTime - startedAt < MinimumSwipeHold)) return;
            Vector2 delta = (current - origin) / Scale;
            if (-delta.x < Mathf.Max(16, SwipeThreshold) || -delta.x <= Mathf.Abs(delta.y) * 1.2f) return;
            swiped = true; SwipedLeft?.Invoke(current);
        }

        public void OnPointerUp(PointerEventData data)
        {
            if (!Owns(data)) return;
            current = data.position;
            maximumTravel = Mathf.Max(maximumTravel, Vector2.Distance(origin, current) / Scale);
            TryHold();
            if (!IsPressed) return;
            TrySwipe();
            if (!IsPressed) return;
            bool tapped = !HasHeld && !swiped && maximumTravel <= TapSlop;
            ClearPointer();
            Released?.Invoke(current);
            if (tapped && isActiveAndEnabled) Tapped?.Invoke(current);
        }

        public void OnEndDrag(PointerEventData data)
        {
            // EventSystem normally sends PointerUp first. If a module ends drag without it, cancel safely.
            if (Owns(data)) CancelGesture();
        }
        public void OnCancel(BaseEventData data) { CancelGesture(); }
        void OnDisable() { CancelGesture(); }
        void OnApplicationFocus(bool focused) { if (!focused) CancelGesture(); }
        void OnApplicationPause(bool paused) { if (paused) CancelGesture(); }

        /// <summary>Always releases the owner's UI lock; cancellation never generates a tap or swipe.</summary>
        public void CancelGesture()
        {
            if (!IsPressed) return;
            ClearPointer(); Released?.Invoke(current);
        }
        bool Owns(PointerEventData data) => IsPressed && data.pointerId == ActivePointerId;
        void ClearPointer() { IsPressed = false; ActivePointerId = int.MinValue; }
    }
}
