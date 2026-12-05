using System.Collections.Generic;
using UnityEngine;
using UnityEngine.EventSystems;
#if ENABLE_INPUT_SYSTEM
using UnityEngine.InputSystem;
#endif

namespace Campus.Showcase
{
    /// <summary>Tap, orbit and pinch are exclusive gestures; visible UI never forwards a tap.</summary>
    public sealed class ShowcaseOrbitInput
    {
        readonly ShowcaseApp app;
        readonly List<RaycastResult> hits = new List<RaycastResult>();
        readonly ShowcaseTapGesture tap = new ShowcaseTapGesture();
        bool pointerDown, suppressMouseUntilReleased, suppressTouchesUntilReleased;
        int previousTouchCount, previousFinger;
        Vector2 lastPointer;
        Vector2 lastTouchCenter;
        float lastPinch;

        public ShowcaseOrbitInput(ShowcaseApp owner) { app = owner; }

        public void Reset()
        {
            tap.Cancel(); pointerDown = false; previousTouchCount = 0; lastPinch = 0f;
            // A pointer held through a focus change/character switch must be released first.
            suppressMouseUntilReleased = true; suppressTouchesUntilReleased = true;
        }
        float MovementThreshold => Screen.dpi > 0 ? Mathf.Clamp(Screen.dpi * .075f, 12f, 36f) : 12f;

        public void Tick(bool allowNavigation)
        {
            int count = 0, finger = 0;
            bool released = false, cancelled = false;
            Vector2 first = Vector2.zero, second = Vector2.zero, releasePosition = lastPointer;
#if ENABLE_INPUT_SYSTEM
            var screen = Touchscreen.current;
            if (screen != null)
            {
                foreach (var touch in screen.touches)
                {
                    var phase = touch.phase.ReadValue();
                    if (previousTouchCount > 0 && touch.touchId.ReadValue() == previousFinger &&
                        (phase == UnityEngine.InputSystem.TouchPhase.Ended || phase == UnityEngine.InputSystem.TouchPhase.Canceled))
                    {
                        released = true;
                        cancelled |= phase == UnityEngine.InputSystem.TouchPhase.Canceled;
                        releasePosition = touch.position.ReadValue();
                    }
                    if (!touch.press.isPressed) continue;
                    if (count == 0) { first = touch.position.ReadValue(); finger = touch.touchId.ReadValue(); }
                    else if (count == 1) second = touch.position.ReadValue();
                    count++;
                }
            }
#else
            for (int i = 0; i < Input.touchCount; i++)
            {
                var touch = Input.GetTouch(i);
                if (touch.phase == TouchPhase.Ended || touch.phase == TouchPhase.Canceled)
                {
                    if (previousTouchCount > 0 && touch.fingerId == previousFinger)
                    {
                        released = true; cancelled |= touch.phase == TouchPhase.Canceled;
                        releasePosition = touch.position;
                    }
                    continue;
                }
                if (count == 0) { first = touch.position; finger = touch.fingerId; }
                else if (count == 1) second = touch.position;
                count++;
            }
#endif
            if (suppressTouchesUntilReleased)
            {
                if (count > 0) return;
                suppressTouchesUntilReleased = false;
            }
            if (count > 0)
            {
                suppressMouseUntilReleased = true;
                ProcessTouches(count, finger, first, second);
                return;
            }
            if (previousTouchCount > 0)
            {
                EndTouches(releasePosition, cancelled || !released);
                suppressMouseUntilReleased = true;
                return;
            }
#if ENABLE_INPUT_SYSTEM
            var mouse = Mouse.current;
            if (mouse != null)
                ProcessMouse(mouse.leftButton.isPressed, mouse.position.ReadValue(), mouse.scroll.ReadValue().y / 120f);
            if (!allowNavigation) return;
            var keyboard = Keyboard.current;
            if (keyboard != null)
            {
                if (keyboard.leftArrowKey.wasPressedThisFrame) app.NextCharacter(-1);
                if (keyboard.rightArrowKey.wasPressedThisFrame) app.NextCharacter(1);
                if (keyboard.rKey.wasPressedThisFrame) app.ResetView();
            }
#else
            ProcessMouse(Input.GetMouseButton(0), Input.mousePosition, Input.mouseScrollDelta.y);
            if (!allowNavigation) return;
            if (Input.GetKeyDown(KeyCode.LeftArrow)) app.NextCharacter(-1);
            if (Input.GetKeyDown(KeyCode.RightArrow)) app.NextCharacter(1);
            if (Input.GetKeyDown(KeyCode.R)) app.ResetView();
#endif
        }

        void ProcessTouches(int count, int finger, Vector2 first, Vector2 second)
        {
            pointerDown = false;
            bool overUi = OverUi(first) || (count > 1 && OverUi(second));
            if (previousTouchCount == 0)
                tap.Begin(finger, first.x, first.y, Time.unscaledTimeAsDouble, MovementThreshold, overUi);
            bool rotate = tap.Move(count, finger, first.x, first.y, overUi);
            if (!tap.IsBlocked)
            {
                if (rotate && previousTouchCount == 1 && previousFinger == finger) app.Orbit(first - lastPointer);
                else if (count == 2)
                {
                    float current = Vector2.Distance(first, second);
                    Vector2 center = (first + second) * .5f;
                    if (previousTouchCount == 2 && previousFinger == finger && current > 1f && lastPinch > 1f)
                    {
                        app.PanWardrobeView(center - lastTouchCenter);
                        app.Zoom(lastPinch / current);
                    }
                    lastPinch = current;
                    lastTouchCenter = center;
                }
            }
            lastPointer = first; previousFinger = finger; previousTouchCount = count;
        }
        void EndTouches(Vector2 position, bool cancelled)
        {
            bool clicked = tap.End(previousFinger, position.x, position.y, Time.unscaledTimeAsDouble, OverUi(position), cancelled);
            previousTouchCount = 0; lastPinch = 0f;
            if (clicked) app.TapCharacter(position);
        }
        void ProcessMouse(bool down, Vector2 position, float scroll)
        {
            if (suppressMouseUntilReleased)
            {
                if (!down) suppressMouseUntilReleased = false;
                pointerDown = false; return;
            }
            bool overUi = OverUi(position);
            if (down && !pointerDown)
                tap.Begin(-1, position.x, position.y, Time.unscaledTimeAsDouble, MovementThreshold, overUi);
            else if (down && pointerDown && tap.Move(1, -1, position.x, position.y, overUi)) app.Orbit(position - lastPointer);
            else if (!down && pointerDown && tap.End(-1, position.x, position.y, Time.unscaledTimeAsDouble, overUi)) app.TapCharacter(position);
            if (Mathf.Abs(scroll) > .001f && !overUi)
            {
                // Scrolling while holding the mouse is navigation, never a pending tap.
                if (down) tap.Move(2, -1, position.x, position.y);
                app.Zoom(Mathf.Exp(-scroll * .12f));
            }
            lastPointer = position; pointerDown = down;
        }
        bool OverUi(Vector2 position)
        {
            var system = EventSystem.current;
            if (system == null) return false;
            hits.Clear(); system.RaycastAll(new PointerEventData(system) { position = position }, hits);
            foreach (var hit in hits) if (hit.module is UnityEngine.UI.GraphicRaycaster) return true;
            return false;
        }
    }
}
