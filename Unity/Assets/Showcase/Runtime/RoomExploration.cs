using UnityEngine;

namespace Campus.Showcase
{
    internal sealed class RoomExploration
    {
        const float EyeHeight = 1.46f;
        const float StepLength = .44f;
        const float WalkSpeed = 1.95f;
        const float ActorClearance = .88f;
        // Keep the greeting action close to the actor. ActorClearance still prevents contact.
        const float GreetingDistance = 1.05f;
        const float PlayerRadius = .23f;
        const int SceneGeometryLayer = SceneCameraClearance.NavigationLayer;

        // The open floor of NoonRoom, with a margin between the player and the changing booths.
        static readonly Rect wardrobeFloor = Rect.MinMaxRect(-2.05f, -1.20f, 4.08f, 2.70f);

        readonly ShowcaseDressingRoom room;
        readonly Camera camera;
        readonly Vector3 actorPosition;
        readonly BoxCollider sceneFloor;
        readonly Transform floorSpace;
        readonly Rect walkableFloor;
        readonly float floorHeight;
        readonly string place;
        Vector3 position, destination;
        Vector2 stickDirection;
        bool stickActive;
        internal bool ActorPresent { get; set; } = true;
        internal Transform[] EncounterActors { get; set; }
        internal SceneCameraClearance CameraClearance { get; }
        Collider blockingCollider;
        float yaw;
        float pitch = 10f;

        internal RoomExploration(ShowcaseDressingRoom room, Camera camera, BoxCollider sceneFloor, string place)
        {
            this.room = room;
            this.camera = camera;
            this.sceneFloor = sceneFloor;
            this.place = place;
            Vector3 inward = Vector3.ProjectOnPlane(room.stand.position - room.entrance.position, Vector3.up).normalized;
            if (sceneFloor != null)
            {
                CameraClearance = new SceneCameraClearance(sceneFloor);
                // Floor, Entrance and ActorStand are authored together in each imported scene.
                floorSpace = sceneFloor.transform;
                Vector3 minimum = sceneFloor.center - sceneFloor.size * .5f;
                Vector3 maximum = sceneFloor.center + sceneFloor.size * .5f;
                floorHeight = maximum.y;
                walkableFloor = Rect.MinMaxRect(minimum.x + .26f, minimum.z + .26f, maximum.x - .26f, maximum.z - .26f);
                position = destination = RestrictToFloor(room.entrance.position);
                actorPosition = room.stand.position;
            }
            else
            {
                floorSpace = room.transform;
                floorHeight = room.stand.localPosition.y;
                walkableFloor = wardrobeFloor;
                position = destination = RestrictToFloor(room.entrance.position + inward * .42f);
                actorPosition = room.stand.position + inward * .72f;
            }
            yaw = Quaternion.LookRotation(inward).eulerAngles.y;
            room.PlaceForExploration(actorPosition, position);
            Frame(0f);
        }

        internal bool NearActor => ActorPresent && WithinActorRange(position, GreetingDistance);

        bool WithinActorRange(Vector3 point, float radius)
        {
            float limit = radius * radius;
            if (EncounterActors == null) return (point - actorPosition).sqrMagnitude <= limit;
            foreach (var actor in EncounterActors)
                if (actor != null && (point - actor.position).sqrMagnitude <= limit) return true;
            return false;
        }

        internal void Step(string direction)
        {
            if (stickActive) return;
            Quaternion heading = Quaternion.Euler(0f, yaw, 0f);
            Vector3 movement = direction switch
            {
                "forward" => Vector3.forward,
                "back" => Vector3.back,
                "left" => Vector3.left,
                "right" => Vector3.right,
                _ => Vector3.zero
            };
            if (movement == Vector3.zero) return;
            // A repeated input can queue the next step as the current step completes.
            destination = RestrictToFloor(destination + (heading * movement) * StepLength);
        }

        internal void SetStick(bool active, Vector2 direction)
        {
            if (stickActive != active) destination = position;
            stickActive = active;
            stickDirection = active ? Vector2.ClampMagnitude(direction, 1f) : Vector2.zero;
        }

        internal void Look(Vector2 screenDelta)
        {
            yaw += screenDelta.x / Mathf.Max(Screen.width, 1) * 124f;
            pitch = Mathf.Clamp(pitch - screenDelta.y / Mathf.Max(Screen.height, 1) * 96f, -24f, 40f);
        }

        internal void TapFloor(Vector2 screenPosition)
        {
            if (stickActive) return;
            var ray = camera.ScreenPointToRay(screenPosition);
            if (sceneFloor != null)
            {
                if (Physics.Raycast(ray, out var hit, 100f, 1 << SceneGeometryLayer, QueryTriggerInteraction.Ignore) &&
                    hit.collider == sceneFloor)
                    destination = RestrictToFloor(hit.point);
                return;
            }
            var floor = new Plane(Vector3.up, room.stand.position);
            if (!floor.Raycast(ray, out float distance)) return;
            Vector3 point = ray.GetPoint(distance);
            Vector3 local = room.transform.InverseTransformPoint(point);
            if (walkableFloor.Contains(new Vector2(local.x, local.z))) destination = point;
        }

        internal void Frame(float delta)
        {
            float distance = WalkSpeed * delta;
            Vector3 next;
            if (stickActive)
            {
                var heading = Quaternion.Euler(0f, yaw, 0f);
                var movement = new Vector3(stickDirection.x, 0f, stickDirection.y);
                next = RestrictToFloor(position + heading * movement * distance);
            }
            else
                next = Vector3.MoveTowards(position, destination, distance);
            if (sceneFloor != null)
            {
                Collider blockedBy = null;
                Vector3 step = next - position;
                float length = step.magnitude;
                const float clearance = .025f;
                if (length > 0f && Physics.CapsuleCast(position + Vector3.up * (PlayerRadius + .04f),
                        position + Vector3.up * (EyeHeight - PlayerRadius), PlayerRadius, step / length, out var hit,
                        length + clearance, 1 << SceneGeometryLayer, QueryTriggerInteraction.Ignore))
                {
                    next = position + step / length * Mathf.Max(hit.distance - clearance, 0f);
                    destination = next;
                    blockedBy = hit.collider;
                    if (blockedBy != blockingCollider)
                        Debug.Log(place == "classroom"
                            ? "CLASSROOM_WALK_BLOCKED " + blockedBy.name
                            : $"CAMPUS_WALK_BLOCKED place={place} collider={blockedBy.name}");
                }
                blockingCollider = blockedBy;
            }
            if (!ActorPresent || !WithinActorRange(next, ActorClearance))
                position = next;
            else
                destination = position;
            camera.fieldOfView = 48f;
            camera.transform.SetPositionAndRotation(position + Vector3.up * EyeHeight,
                Quaternion.Euler(pitch, yaw, 0f));
            room.FaceVisitor(position, delta);
        }

        Vector3 RestrictToFloor(Vector3 world)
        {
            Vector3 local = floorSpace.InverseTransformPoint(world);
            local.x = Mathf.Clamp(local.x, walkableFloor.xMin, walkableFloor.xMax);
            local.y = floorHeight;
            local.z = Mathf.Clamp(local.z, walkableFloor.yMin, walkableFloor.yMax);
            return floorSpace.TransformPoint(local);
        }
    }
}
