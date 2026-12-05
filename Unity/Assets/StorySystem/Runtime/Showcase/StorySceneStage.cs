using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Campus.Showcase;
using UnityEngine;
using UnityEngine.Rendering;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    internal sealed class StorySceneStage : IDisposable
    {
        const float actorClearance = .29f;
        const float castSpacing = 1.25f;
        const float SpeakerCameraAngleScale = .5f;
        static readonly float[] speakerAngles = { 13.5f, -13.5f, 7f, -7f, 0f };
        readonly GameObject scene;
        readonly ClassroomEnvironment environment;
        readonly BoxCollider floor;
        readonly Bounds[] obstacles;
        readonly Vector3 origin;
        readonly Vector3 entrancePoint;
        readonly Quaternion facing;

        internal string Id { get; }
        internal float FarClip { get; }
        internal SceneCameraClearance CameraClearance { get; }
        internal WardrobeEnvironment ActorLighting { get; }
        internal bool HasActorShadows => environment.HasActorShadows;

        internal StorySceneStage(ShowcaseApp app, Camera camera, StoryAsset asset)
        {
            Id = asset.AssetId;
            var wardrobe = Resources.Load<GameObject>("Showcase/Wardrobe/Room");
            var preset = wardrobe != null ? wardrobe.GetComponent<WardrobeEnvironment>() : null;
            string path = app.RemoteStagePath(asset.RuntimeKey);
            var bundle = path != null && File.Exists(path) ? AssetBundle.LoadFromFile(path) : null;
            try
            {
                var model = bundle?.LoadAsset<GameObject>(asset.RuntimeKey) ?? asset.LoadAsset<GameObject>();
                if (model == null || preset == null || !model.TryGetComponent<ClassroomEnvironment>(out _))
                    throw new InvalidOperationException("缺少剧情实景或其光照配置 " + Id);
                scene = Object.Instantiate(model, app.transform, false);
                if (bundle != null)
                    Debug.Log($"REMOTE_STAGE_LOADED key={asset.RuntimeKey} release={app.RemoteStageRelease}");
            }
            finally { bundle?.Unload(false); }

            var light = Object.FindFirstObjectByType<Light>();
            var volume = Object.FindFirstObjectByType<Volume>();
            try
            {
                floor = scene.transform.Find("Floor")?.GetComponent<BoxCollider>();
                var entrance = scene.transform.Find("Entrance");
                var stand = scene.transform.Find("ActorStand");
                if (floor == null || entrance == null || stand == null)
                    throw new InvalidOperationException("剧情实景缺少地面或站位 " + Id);
                origin = OnFloor(stand.position, .32f);
                entrancePoint = OnFloor(entrance.position, actorClearance);
                var forward = Vector3.ProjectOnPlane(entrance.position - stand.position, Vector3.up).normalized;
                facing = Quaternion.LookRotation(forward);
                CameraClearance = new SceneCameraClearance(floor);
                var obstacleRoot = scene.transform.Find("Obstacles");
                obstacles = obstacleRoot == null ? Array.Empty<Bounds>() :
                    obstacleRoot.GetComponentsInChildren<BoxCollider>().Select(box => box.bounds).ToArray();
                environment = scene.GetComponent<ClassroomEnvironment>();
                ActorLighting = environment.Initialize(camera, light, volume, preset);
                FarClip = camera.farClipPlane;
                Debug.Log($"STORY_SCENE_LIVE id={Id} source={asset.SourceId} " +
                    $"stand={origin:F2} entrance={entrance.position:F2}");
            }
            catch
            {
                Dispose();
                throw;
            }
        }

        internal Vector3 WorldPoint(Vector3 value) => origin + facing * value;
        internal Quaternion WorldRotation(Quaternion value) => facing * value;

        internal Vector3 StoryPoint(Vector3 value) => Quaternion.Inverse(facing) * (value - origin);
        internal Quaternion StoryRotation(Quaternion value) => Quaternion.Inverse(facing) * value;
        internal bool RefreshActorLighting() => environment.RefreshActorLighting();

        internal Vector3 StagePassage(Vector3 stand, float distance, IEnumerable<StoryActorRuntime> cast)
        {
            var inward = Vector3.ProjectOnPlane(entrancePoint - stand, Vector3.up);
            var right = facing * Vector3.right;
            var aim = stand + Vector3.up * .62f;
            var best = stand;
            foreach (var direction in new[] { inward.normalized, right, -right, facing * Vector3.back })
            {
                var point = CameraClearance.Clip(aim, aim + direction * distance, actorClearance) - Vector3.up * .62f;
                var path = Vector3.ProjectOnPlane(point - stand, Vector3.up);
                var travel = path.magnitude;
                if (travel <= StageDistance(stand, best)) continue;
                var unit = path / travel;
                foreach (var actor in cast)
                {
                    if (!actor.IsPresent || StageDistance(actor.StagePosition, stand) < .1f) continue;
                    var nearest = stand + unit * Mathf.Clamp(Vector3.Dot(actor.StagePosition - stand, unit), 0, travel);
                    if (StageDistance(nearest, actor.StagePosition) >= .55f) continue;
                    point = stand;
                    break;
                }
                if (point == stand) continue;
                best = OnFloor(point, actorClearance);
                if (travel >= distance * .85f) break;
            }
            return best;
        }

        internal Vector3 ActorPoint(Vector3 value)
        {
            var point = OnFloor(WorldPoint(value), actorClearance);
            float lift = Mathf.Max(0, value.y);
            foreach (var bounds in obstacles)
            {
                if (bounds.max.y <= point.y + lift + .02f) continue;
                var expanded = bounds;
                expanded.Expand(new Vector3(actorClearance * 2f, 0, actorClearance * 2f));
                if (point.x <= expanded.min.x || point.x >= expanded.max.x ||
                    point.z <= expanded.min.z || point.z >= expanded.max.z) continue;

                // Use the closest available side when an authored layout overlaps furniture.
                var best = point;
                float distance = float.PositiveInfinity;
                TrySide(expanded.min.x, point.z);
                TrySide(expanded.max.x, point.z);
                TrySide(point.x, expanded.min.z);
                TrySide(point.x, expanded.max.z);
                point = best;

                void TrySide(float x, float z)
                {
                    var candidate = OnFloor(new Vector3(x, point.y, z), actorClearance);
                    if (candidate.x > expanded.min.x && candidate.x < expanded.max.x &&
                        candidate.z > expanded.min.z && candidate.z < expanded.max.z) return;
                    float step = (candidate - point).sqrMagnitude;
                    if (step >= distance) return;
                    best = candidate;
                    distance = step;
                }
            }
            return point + Vector3.up * lift;
        }

        internal static Vector3[] CastPoints(StorySceneStage stage, Vector3[] requested)
        {
            int count = requested.Length;
            var formation = requested;
            for (int i = 1; i < count; i++)
                if (DistanceToCast(requested[i], requested, i) < castSpacing - .001f)
                {
                    formation = CastFormation(requested, count <= 3 ? count : (count + 1) / 2);
                    break;
                }
            if (stage == null) return formation;

            var positions = new Vector3[count];
            if (stage.TryFitCast(formation, positions)) return positions;
            for (int columns = (count + 1) / 2 - 1; columns >= 2; columns--)
                if (stage.TryFitCast(CastFormation(requested, columns), positions))
                    return positions;
            if (stage.TryStaggerCast(formation, positions)) return positions;
            stage.FindCastPoints(formation, positions);
            return positions;
        }

        static Vector3[] CastFormation(Vector3[] requested, int columns)
        {
            var formation = new Vector3[requested.Length];
            float centerX = requested.Average(point => point.x);
            float front = requested.Max(point => point.z);
            for (int start = 0, row = 0; start < formation.Length; start += columns, row++)
            {
                int length = Mathf.Min(columns, formation.Length - start);
                for (int i = 0; i < length; i++)
                {
                    float x = (i - (length - 1) * .5f) * castSpacing;
                    float depth = row * castSpacing;
                    if (columns < formation.Length && length == columns)
                        x += (row % 2 == 0 ? -.15f : .15f) * castSpacing;
                    else if (columns == formation.Length && length > 2)
                        depth += .12f * Mathf.Abs(x);
                    formation[start + i] = new Vector3(centerX + x, requested[start + i].y, front - depth);
                }
            }
            return formation;
        }

        bool TryFitCast(Vector3[] formation, Vector3[] positions)
        {
            const float step = .25f;
            const int searchSteps = 10;
            var points = new Vector3[positions.Length];
            float nearest = float.PositiveInfinity;
            for (int z = -searchSteps; z <= searchSteps; z++)
                for (int x = -searchSteps; x <= searchSteps; x++)
                {
                    float distance = x * x + z * z;
                    if (distance >= nearest) continue;
                    var offset = new Vector3(x * step, 0, z * step);
                    int i = 0;
                    for (; i < formation.Length; i++)
                    {
                        var requested = formation[i] + offset;
                        var point = WorldPoint(requested);
                        var grounded = OnFloor(point, actorClearance);
                        if (StageDistance(point, grounded) > .001f ||
                            !CanStand(grounded + Vector3.up * Mathf.Max(0, requested.y))) break;
                        points[i] = grounded + Vector3.up * Mathf.Max(0, requested.y);
                    }
                    if (i != formation.Length) continue;
                    nearest = distance;
                    Array.Copy(points, positions, points.Length);
                    if (distance == 0) return true;
                }
            return nearest < float.PositiveInfinity;
        }

        bool TryStaggerCast(Vector3[] formation, Vector3[] positions)
        {
            // Fit staggered rows around furniture when a fixed formation cannot fit the room.
            const int offsetsPerAxis = 11;
            var center = new Vector3(formation.Average(point => point.x), 0, formation.Max(point => point.z));
            float rowSpacing = castSpacing * Mathf.Sqrt(3) * .5f;
            var free = new List<Vector3>();
            var found = Array.Empty<Vector3>();
            float nearest = float.PositiveInfinity;
            int reach = formation.Length / 2 + 1;
            for (int xShift = 0; xShift < offsetsPerAxis; xShift++)
                for (int zShift = 0; zShift < offsetsPerAxis; zShift++)
                {
                    free.Clear();
                    for (int row = -reach; row <= reach; row++)
                        for (int col = -reach; col <= reach; col++)
                        {
                            var local = center + new Vector3((row + (float)xShift / offsetsPerAxis) * rowSpacing, 0,
                                (col + (row % 2 == 0 ? 0 : .5f) + (float)zShift / offsetsPerAxis) * castSpacing);
                            var point = WorldPoint(local);
                            var grounded = OnFloor(point, actorClearance);
                            if (StageDistance(point, grounded) <= .001f && CanStand(grounded))
                                free.Add(local);
                        }
                    if (free.Count < positions.Length) continue;
                    var group = free.OrderBy(point => (point - center).sqrMagnitude).Take(positions.Length).ToArray();
                    float distance = group.Sum(point => (point - center).sqrMagnitude);
                    if (distance >= nearest) continue;
                    nearest = distance;
                    found = group;
                }
            if (found.Length == 0) return false;

            var ordered = found.OrderBy(point => point.x).ThenByDescending(point => point.z).ToArray();
            int index = 0;
            foreach (int actor in Enumerable.Range(0, formation.Length).OrderBy(i => formation[i].x))
            {
                var point = OnFloor(WorldPoint(ordered[index++]), actorClearance);
                positions[actor] = point + Vector3.up * Mathf.Max(0, formation[actor].y);
            }
            return true;
        }

        void FindCastPoints(Vector3[] formation, Vector3[] positions)
        {
            const float step = .15f;
            var half = floor.size * .5f;
            var height = half.y;
            for (int i = 0; i < formation.Length; i++)
            {
                var desired = WorldPoint(formation[i]);
                float lift = Mathf.Max(0, formation[i].y);
                float bestClearance = -1f, nearest = float.PositiveInfinity;
                positions[i] = ActorPoint(formation[i]);
                for (float x = -half.x + actorClearance; x <= half.x - actorClearance; x += step)
                    for (float z = -half.z + actorClearance; z <= half.z - actorClearance; z += step)
                    {
                        var point = floor.transform.TransformPoint(floor.center + new Vector3(x, height, z)) +
                            Vector3.up * lift;
                        float clearance = Mathf.Min(castSpacing, DistanceToCast(point, positions, i));
                        float distance = StageDistance(point, desired);
                        if (clearance < bestClearance || (clearance == bestClearance && distance >= nearest) ||
                            !CanStand(point)) continue;
                        bestClearance = clearance;
                        nearest = distance;
                        positions[i] = point;
                    }
            }
        }

        bool CanStand(Vector3 point)
        {
            foreach (var bounds in obstacles)
                if (point.y + .02f < bounds.max.y && point.y + 1.85f > bounds.min.y &&
                    point.x > bounds.min.x - actorClearance && point.x < bounds.max.x + actorClearance &&
                    point.z > bounds.min.z - actorClearance && point.z < bounds.max.z + actorClearance)
                    return false;
            return true;
        }

        static float DistanceToCast(Vector3 point, Vector3[] positions, int count)
        {
            float distance = float.PositiveInfinity;
            for (int i = 0; i < count; i++) distance = Mathf.Min(distance, StageDistance(point, positions[i]));
            return distance;
        }

        static float StageDistance(Vector3 first, Vector3 second) =>
            new Vector2(first.x - second.x, first.z - second.z).magnitude;

        internal bool TryCameraPoint(Vector3 value, float radius, out Vector3 position)
        {
            var aim = origin + Vector3.up * Mathf.Clamp(value.y, .95f, 1.6f);
            position = CameraClearance.Clip(aim, WorldPoint(value), radius);
            return (position - aim).sqrMagnitude >= .12f && CameraClearance.PositionClear(position, radius);
        }

        internal bool TryTwoActorCamera(Camera camera, StoryActorRuntime focus, StoryActorRuntime partner,
            out Pose pose, out float fieldOfView)
        {
            pose = default;
            fieldOfView = 0;
            if (focus?.IsPresent != true || partner?.IsPresent != true || focus == partner) return false;
            var heads = new[] { focus.ModelHeadPosition, partner.ModelHeadPosition };
            var feet = new[] { focus.ActorRoot.transform.position, partner.ActorRoot.transform.position };
            var aim = (heads[0] + heads[1]) * .5f - Vector3.up * .28f;
            var front = facing * Vector3.forward;
            float distance = Mathf.Max(2.45f, StageDistance(feet[0], feet[1]) * 2.1f);
            float radius = SceneCameraClearance.Radius(camera.nearClipPlane, 72f, camera.aspect);
            foreach (float side in speakerAngles)
            {
                var direction = Quaternion.AngleAxis(side, Vector3.up) * front;
                var position = CameraClearance.Clip(aim, aim + direction * distance + Vector3.up * .12f, radius);
                if (!CameraClearance.PositionClear(position, radius) ||
                    !CameraClearance.SightlineClear(position, heads[0]) ||
                    !CameraClearance.SightlineClear(position, heads[1])) continue;
                var rotation = Quaternion.LookRotation(aim - position);
                var inverse = Quaternion.Inverse(rotation);
                float slope = 0;
                for (int i = 0; i < heads.Length; i++)
                {
                    var head = inverse * (heads[i] - position);
                    var hips = inverse * (Vector3.Lerp(feet[i], heads[i], .56f) - position);
                    float depth = Mathf.Min(head.z, hips.z);
                    if (depth < .45f) { slope = float.PositiveInfinity; break; }
                    float width = Mathf.Max(Mathf.Abs(head.x), Mathf.Abs(hips.x)) + .26f;
                    float height = Mathf.Max(Mathf.Abs(head.y + .19f), Mathf.Abs(hips.y - .18f));
                    slope = Mathf.Max(slope, Mathf.Max(width / camera.aspect, height) / (.86f * depth));
                }
                float fov = Mathf.Max(34f, Mathf.Atan(slope) * Mathf.Rad2Deg * 2f);
                if (fov > 72f) continue;
                pose = new Pose(position, rotation);
                fieldOfView = fov;
                return true;
            }
            return false;
        }

        internal bool TryEnvironmentCamera(Camera camera, IEnumerable<StoryActorRuntime> cast, out Pose pose)
        {
            pose = default;
            const float fieldOfView = 34f;
            float radius = SceneCameraClearance.Radius(camera.nearClipPlane, fieldOfView, camera.aspect);
            float halfHeight = Mathf.Tan(fieldOfView * .5f * Mathf.Deg2Rad);
            foreach (float side in new[] { -1f, 1f })
            {
                var aim = WorldPoint(new Vector3(side * 1.45f, 1.58f, -.42f));
                if (!TryCameraPoint(new Vector3(side * .68f, 1.4f, 2.35f), radius, out var position) ||
                    (aim - position).sqrMagnitude < .64f || !CameraClearance.SightlineClear(position, aim)) continue;
                var rotation = Quaternion.LookRotation(aim - position);
                var inverse = Quaternion.Inverse(rotation);
                bool actorInFrame = cast.Any(actor => actor.IsPresent &&
                    (Visible(actor.ModelHeadPosition) ||
                     Visible(Vector3.Lerp(actor.ActorRoot.transform.position, actor.ModelHeadPosition, .70f))));
                if (actorInFrame) continue;
                pose = new Pose(position, rotation);
                return true;

                bool Visible(Vector3 point)
                {
                    var local = inverse * (point - position);
                    return local.z > 0 && Mathf.Abs(local.x) < local.z * halfHeight * camera.aspect + .27f &&
                        Mathf.Abs(local.y) < local.z * halfHeight + .15f;
                }
            }
            return false;
        }

        internal static bool TrySpeakerCamera(StoryActorRuntime speaker, IReadOnlyCollection<StoryActorRuntime> actors,
            float aspect, float near, SceneCameraClearance clearance, out Pose pose, out float fieldOfView,
            string shot = "speaker_upper_body",
            string side = null, string pitch = null, Bounds? headMotion = null)
        {
            pose = default;
            fieldOfView = 0f;
            if (speaker?.Model == null || speaker.ActorRoot == null || !speaker.IsPresent ||
                !speaker.ActorRoot.activeInHierarchy) return false;

            var anchor = speaker.ActorRoot.transform;
            var forward = Vector3.ProjectOnPlane(anchor.forward, Vector3.up).normalized;
            if (forward.sqrMagnitude < .01f) forward = Vector3.forward;
            var right = Vector3.Cross(Vector3.up, forward);
            var head = speaker.ModelHeadPosition;
            float headHeight = Mathf.Max(.8f, head.y - anchor.position.y);
            var crop = DialogueCameraFraming.Crop(shot);
            var lower = Vector3.LerpUnclamped(anchor.position, head, crop.bottom);
            float headroom = pitch == "high" ? .16f : .12f;
            var crown = head + Vector3.up * (headroom * headHeight);
            var aim = Vector3.Lerp(lower, crown, .43f);
            float distance = Mathf.Clamp((crown.y - lower.y) * 2.65f, .88f, 4.6f);
            if (headMotion.HasValue) aim += (headMotion.Value.center - head) * .85f;
            float natural = Mathf.Atan2(anchor.position.y + 1.47f - head.y, distance) * Mathf.Rad2Deg;
            float elevation = DialogueCameraFraming.Elevation(pitch, natural) * SpeakerCameraAngleScale;
            float cameraHeight = aim.y + distance * Mathf.Tan(elevation * Mathf.Deg2Rad);
            float preferredSide = 1f;
            float nearest = float.PositiveInfinity;
            foreach (var actor in actors)
            {
                if (actor == speaker || !actor.IsPresent || actor.ActorRoot == null || !actor.ActorRoot.activeInHierarchy) continue;
                var offset = actor.ActorRoot.transform.position - anchor.position;
                if (offset.sqrMagnitude >= nearest) continue;
                nearest = offset.sqrMagnitude;
                preferredSide = Vector3.Dot(offset, right) > 0f ? -1f : 1f;
            }

            var angles = side == null ? speakerAngles : new[] { DialogueCameraFraming.Yaw(side) };
            float radius = SceneCameraClearance.Radius(near, 74f, aspect);
            foreach (float angle in angles)
            {
                float yaw = angle * SpeakerCameraAngleScale * (side == null ? preferredSide : 1f);
                var orbit = Quaternion.AngleAxis(yaw, Vector3.up) * forward;
                var requested = new Vector3(aim.x, cameraHeight, aim.z) + orbit * distance;
                var position = clearance?.Clip(aim, requested, radius) ?? requested;
                var offset = position - aim;
                float horizontal = Vector3.ProjectOnPlane(offset, Vector3.up).magnitude;
                if ((pitch == "high" && offset.y < .12f * SpeakerCameraAngleScale * horizontal) ||
                    (pitch == "low" && offset.y > -.10f * SpeakerCameraAngleScale * horizontal)) continue;
                if ((position - aim).sqrMagnitude < .16f ||
                    Vector3.Dot(Vector3.ProjectOnPlane(position - aim, Vector3.up).normalized, forward) < .65f) continue;
                if (clearance != null && (!clearance.PositionClear(position, radius) ||
                    !clearance.SightlineClear(position, head))) continue;

                var rotation = Quaternion.LookRotation(aim - position);
                var toCamera = Quaternion.Inverse(rotation);
                var top = toCamera * (crown - position);
                var bottom = toCamera * (lower - position);
                if (top.z <= .2f || bottom.z <= .2f) continue;
                float halfHeight = Mathf.Max(top.y / (.83f * top.z), -bottom.y / (.62f * bottom.z));
                float halfWidth = crop.halfWidth * headHeight / (.88f * Mathf.Max(.1f, aspect) * (position - aim).magnitude);
                float halfAngle = Mathf.Max(halfHeight, halfWidth);
                if (headMotion is Bounds envelope)
                {
                    envelope.Expand(.20f * headHeight);
                    for (int corner = 0; corner < 8; corner++)
                    {
                        var point = new Vector3((corner & 1) == 0 ? envelope.min.x : envelope.max.x,
                            (corner & 2) == 0 ? envelope.min.y : envelope.max.y,
                            (corner & 4) == 0 ? envelope.min.z : envelope.max.z);
                        var view = toCamera * (point - position);
                        if (view.z <= .2f) { halfAngle = float.PositiveInfinity; break; }
                        halfAngle = Mathf.Max(halfAngle, Mathf.Max(Mathf.Abs(view.y),
                            Mathf.Abs(view.x) / Mathf.Max(.1f, aspect)) / (.86f * view.z));
                    }
                }
                float fov = 2f * Mathf.Atan(halfAngle) * Mathf.Rad2Deg;
                if (fov > 74f) continue;

                bool includesPartner = false;
                bool blocked = false;
                foreach (var actor in actors)
                {
                    if (actor == speaker || !actor.IsPresent || actor.ActorRoot == null || !actor.ActorRoot.activeInHierarchy) continue;
                    var feet = actor.ActorRoot.transform.position;
                    if (clearance != null && StageDistance(position, feet) < .32f)
                    {
                        blocked = true;
                        break;
                    }
                    var torso = feet + Vector3.up * (.82f * headHeight);
                    var neighbor = toCamera * (torso - position);
                    if (neighbor.z <= .2f) continue;
                    includesPartner |= Mathf.Abs(neighbor.x) < neighbor.z * Mathf.Tan(fov * .5f * Mathf.Deg2Rad) * aspect + .2f;
                    blocked |= neighbor.z < (position - aim).magnitude && Mathf.Abs(neighbor.x) < .22f;
                }
                if (blocked || (includesPartner && fieldOfView > 0f)) continue;
                pose = new Pose(position, rotation);
                fieldOfView = fov;
                if (!includesPartner) return true;
            }
            return fieldOfView > 0f;
        }

        Vector3 OnFloor(Vector3 point, float margin)
        {
            var space = floor.transform;
            var local = space.InverseTransformPoint(point) - floor.center;
            var half = floor.size * .5f;
            local.x = Mathf.Clamp(local.x, -half.x + margin, half.x - margin);
            local.z = Mathf.Clamp(local.z, -half.z + margin, half.z - margin);
            local.y = half.y;
            return space.TransformPoint(local + floor.center);
        }

        public void Dispose()
        {
            environment?.Restore();
            scene.SetActive(false);
            Object.Destroy(scene);
        }
    }
}
