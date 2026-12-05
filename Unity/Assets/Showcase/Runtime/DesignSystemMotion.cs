using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>One finite transform/opacity transition per visual target; no layout or texture animation.</summary>
    [DisallowMultipleComponent]
    public sealed class DesignSystemMotion : MonoBehaviour
    {
        RectTransform target;
        CanvasGroup group;
        Vector2 restPosition, fromPosition, toPosition;
        Vector3 restScale, fromScale, toScale;
        float fromAlpha, toAlpha, elapsed, duration;
        bool captured, running;
        Action complete;
        public bool IsRunning => running;

        public static void Show(RectTransform target, CanvasGroup group, Vector2 offset, bool visible, Action completed = null)
        {
            if (target == null) { completed?.Invoke(); return; }
            var motion = Get(target);
            if (visible && (group == null || group.alpha <= .001f)) target.anchoredPosition = motion.restPosition + offset;
            motion.group = group;
            if (group != null) { group.interactable = visible; group.blocksRaycasts = true; }
            motion.Begin(visible ? motion.restPosition : motion.restPosition + offset, motion.restScale,
                visible ? 1 : 0, .18f, completed);
        }
        public static void Press(RectTransform target, bool pressed)
        {
            if (target == null) return;
            var motion = Get(target);
            motion.group = null;
            motion.Begin(target.anchoredPosition, motion.restScale * (pressed ? .97f : 1), 1, .16f, null);
        }
        public static void CaptureRest(RectTransform target)
        {
            if (target == null) return;
            var motion = Get(target); motion.restPosition = target.anchoredPosition; motion.restScale = target.localScale;
        }
        /// <summary>Cancel a transition at its current pose; direct drag manipulation can take over immediately.</summary>
        public static void Stop(RectTransform target)
        {
            if (target == null) return;
            var motion = target.GetComponent<DesignSystemMotion>();
            if (motion == null) return;
            motion.running = false; motion.complete = null;
        }
        static DesignSystemMotion Get(RectTransform rect)
        {
            var motion = rect.GetComponent<DesignSystemMotion>() ?? rect.gameObject.AddComponent<DesignSystemMotion>();
            if (!motion.captured)
            {
                motion.target = rect; motion.restPosition = rect.anchoredPosition; motion.restScale = rect.localScale; motion.captured = true;
            }
            return motion;
        }
        void Begin(Vector2 position, Vector3 scale, float alpha, float seconds, Action callback)
        {
            fromPosition = target.anchoredPosition; fromScale = target.localScale; fromAlpha = group != null ? group.alpha : 1;
            toPosition = position; toScale = scale; toAlpha = alpha; elapsed = 0; duration = seconds; complete = callback; running = true;
            if (DesignSystemTheme.ReduceMotion || !isActiveAndEnabled) Finish();
        }
        void Update()
        {
            if (!running) return;
            if (DesignSystemTheme.ReduceMotion) { Finish(); return; }
            elapsed += Mathf.Min(Time.unscaledDeltaTime, .05f);
            float t = Mathf.Clamp01(elapsed / duration), spring = Settle(t);
            target.anchoredPosition = Vector2.LerpUnclamped(fromPosition, toPosition, spring);
            target.localScale = Vector3.LerpUnclamped(fromScale, toScale, spring);
            if (group != null) group.alpha = Mathf.Lerp(fromAlpha, toAlpha, Mathf.SmoothStep(0, 1, t));
            if (t >= 1) Finish();
        }
        /// <summary>Unit response with damping ratio .75, bounded to one 160/180 ms transition.</summary>
        public static float Settle(float normalizedTime)
        {
            if (normalizedTime <= 0) return 0; if (normalizedTime >= 1) return 1;
            const float zeta = .75f, omega = 10;
            float root = Mathf.Sqrt(1 - zeta * zeta), t = normalizedTime;
            return 1 - Mathf.Exp(-zeta * omega * t) * (Mathf.Cos(omega * root * t) + zeta / root * Mathf.Sin(omega * root * t));
        }
        void Finish()
        {
            if (!running) return;
            running = false; target.anchoredPosition = toPosition; target.localScale = toScale;
            if (group != null) group.alpha = toAlpha;
            var callback = complete; complete = null; callback?.Invoke();
        }
        void OnDisable() { if (running) Finish(); }
    }
}
