using UnityEngine;

namespace Campus.Showcase
{
    internal sealed class SceneCameraClearance
    {
        internal const int NavigationLayer = 14;
        const int SurfaceLayer = 15;
        const int GeometryMask = (1 << NavigationLayer) | (1 << SurfaceLayer);
        const float SurfaceMargin = .025f;
        readonly BoxCollider floor;

        internal SceneCameraClearance(BoxCollider floor)
        {
            this.floor = floor;
            floor.gameObject.layer = NavigationLayer;
            var room = floor.transform.parent;
            var obstacles = room.Find("Obstacles");
            if (obstacles != null)
                foreach (var box in obstacles.GetComponentsInChildren<BoxCollider>())
                    box.gameObject.layer = NavigationLayer;
            var surfaces = room.Find("Camera Surfaces");
            if (surfaces != null) surfaces.gameObject.layer = SurfaceLayer;
            Physics.SyncTransforms();
        }

        internal static float Radius(float near, float verticalFov, float aspect)
        {
            float halfHeight = near * Mathf.Tan(verticalFov * .5f * Mathf.Deg2Rad);
            float halfWidth = halfHeight * aspect;
            float upperEdge = halfHeight * (1f + 2f * DialogueCameraFraming.ScreenDrop);
            return Mathf.Max(.13f, Mathf.Sqrt(near * near + halfWidth * halfWidth + upperEdge * upperEdge) + SurfaceMargin);
        }

        internal Vector3 Clip(Vector3 aim, Vector3 requested, float radius)
        {
            var space = floor.transform;
            var local = space.InverseTransformPoint(requested) - floor.center;
            var half = floor.size * .5f;
            var scale = space.lossyScale;
            var margin = new Vector3(radius / Mathf.Abs(scale.x), radius / Mathf.Abs(scale.y), radius / Mathf.Abs(scale.z));
            float x = Mathf.Max(0, half.x - margin.x);
            float z = Mathf.Max(0, half.z - margin.z);
            local.x = Mathf.Clamp(local.x, -x, x);
            local.y = Mathf.Max(local.y, half.y + margin.y + SurfaceMargin);
            local.z = Mathf.Clamp(local.z, -z, z);
            var allowed = space.TransformPoint(floor.center + local);
            var path = allowed - aim;
            float length = path.magnitude;
            if (length > .001f && Physics.SphereCast(aim, radius, path / length, out var hit, length,
                    GeometryMask, QueryTriggerInteraction.Ignore))
                return aim + path / length * Mathf.Max(0, hit.distance - SurfaceMargin);
            return allowed;
        }

        internal bool PositionClear(Vector3 position, float radius) =>
            !Physics.CheckSphere(position, radius, GeometryMask, QueryTriggerInteraction.Ignore);

        internal bool SightlineClear(Vector3 position, Vector3 subject) =>
            !Physics.Linecast(position, subject, GeometryMask, QueryTriggerInteraction.Ignore);

        internal bool CanMove(Vector3 from, Vector3 to, float radius)
        {
            var step = to - from;
            float length = step.magnitude;
            return length < .001f || !Physics.SphereCast(from, radius, step / length, out _, length,
                GeometryMask, QueryTriggerInteraction.Ignore);
        }
    }
}
