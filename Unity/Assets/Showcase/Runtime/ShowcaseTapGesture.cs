using System;

namespace Campus.Showcase
{
    /// <summary>Pure pointer classification shared by mouse and touch; no Unity or frame dependency.</summary>
    public sealed class ShowcaseTapGesture
    {
        public bool Active { get; private set; }
        public bool IsDragging { get; private set; }
        public bool IsBlocked { get; private set; }
        bool tapEligible;
        int pointerId, pointerCount;
        float originX, originY, thresholdSquared;
        double startedAt;

        public void Begin(int id, float x, float y, double time, float movementThreshold, bool overUi)
        {
            Active = true; IsDragging = false; IsBlocked = overUi; tapEligible = !overUi;
            pointerId = id; pointerCount = 1; originX = x; originY = y; startedAt = time;
            thresholdSquared = Math.Max(1f, movementThreshold) * Math.Max(1f, movementThreshold);
        }
        /// <returns>True only when this update can rotate the character view.</returns>
        public bool Move(int count, int id, float x, float y, bool overUi = false)
        {
            if (!Active) return false;
            if (overUi) { IsBlocked = true; tapEligible = false; }
            if (count != 1)
            {
                tapEligible = false; IsDragging = false; pointerCount = count;
                return false;
            }
            if (pointerCount != 1 || id != pointerId)
            {
                // After a pinch or finger replacement use a new drag anchor, never a new tap.
                tapEligible = false; IsDragging = false; pointerId = id; pointerCount = 1;
                originX = x; originY = y;
                return false;
            }
            float dx = x - originX, dy = y - originY;
            if (dx * dx + dy * dy > thresholdSquared) { tapEligible = false; IsDragging = true; }
            return IsDragging && !IsBlocked;
        }
        public bool End(int id, float x, float y, double time, bool overUi, bool cancelled = false)
        {
            if (!Active) return false;
            float dx = x - originX, dy = y - originY; double duration = time - startedAt;
            bool tap = !cancelled && !overUi && !IsBlocked && tapEligible && !IsDragging &&
                pointerCount == 1 && id == pointerId && duration >= 0 && duration <= .5 &&
                dx * dx + dy * dy <= thresholdSquared;
            Cancel(); return tap;
        }
        public void Cancel()
        { Active = false; IsDragging = false; IsBlocked = false; tapEligible = false; pointerCount = 0; }
    }
}
