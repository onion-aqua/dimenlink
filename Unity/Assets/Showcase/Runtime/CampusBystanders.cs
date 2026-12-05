using System.Collections.Generic;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

namespace Campus.Showcase
{
    internal sealed class CampusBystanders : MonoBehaviour
    {
        const int Geometry = 1 << SceneCameraClearance.NavigationLayer;
        const float WalkSpeed = 1.05f;
        static readonly int MainColor = Shader.PropertyToID("_MatCapLightColor");
        static readonly int MainDirection = Shader.PropertyToID("_MatCapMainLight");
        static readonly int ShadeMultiply = Shader.PropertyToID("_ShadeMultiplyColor");
        static readonly float[] IdleSpeed = { .88f, 1.06f, .96f, 1.13f, .81f };
        static readonly Vector2[] Spots =
        {
            new(-.9f, 3.15f), new(.92f, 4.5f), new(-1.0f, 5.3f),
            new(-1.65f, 2.5f), new(1.55f, 3.5f), new(-2.45f, 4.9f),
            new(2.8f, 5.4f), new(-1.4f, 5.8f), new(1.9f, 7.6f),
            new(-2.4f, 1.8f), new(2.4f, 2.3f), new(-.75f, 5.2f),
            new(.9f, 6.4f), new(-3.6f, 4.2f), new(3.6f, 4.6f),
            new(-1.55f, -.8f), new(1.65f, -.8f)
        };

        sealed class Person
        {
            public Transform body, spine, head;
            public RestEye[] eyes;
            public SkinnedMeshRenderer[] renderers;
            public Vector3 a, b, target;
            public AnimationMixerPlayable mixer;
            public float walking, walkSpeed, phase, facingBias;
            public int lightingVolume = -2;
            public Quaternion authoredHead, authoredSpine;
            public bool hasIdleGesture;
        }

        readonly struct RestEye
        {
            readonly Transform eye;
            readonly Vector3 position;
            readonly Quaternion rotation;
            readonly Vector3 scale;

            internal RestEye(Transform eye, Vector3 forward)
            {
                this.eye = eye;
                // The pupil surface is skinned to the eye, while the sclera belongs to the face.
                position = eye.localPosition + eye.parent.InverseTransformVector(forward * .004f);
                rotation = eye.localRotation;
                scale = eye.localScale;
            }

            internal void Apply()
            {
                eye.SetLocalPositionAndRotation(position, rotation);
                eye.localScale = scale;
            }
        }

        readonly List<Person> people = new();
        MaterialPropertyBlock lightingProperties;
        ClassroomEnvironment environment;
        PlayableGraph graph;

        internal static void Populate(ClassroomEnvironment sceneEnvironment, BoxCollider floor, Transform entrance,
            Transform actorStand, string scene, string period)
        {
            string site = scene.Split('-')[0];
            int count = site switch
            {
                "adv_hotspring" or "photo_hotspring" => 0,
                "adv_toschool" or "adv_courtyard" or "adv_hallexterior" or "adv_ground" or "adv_schoolgarden" => 5,
                "adv_corridor" or "adv_hallway" or "adv_riverbed" or "adv_sharedspace" => 4,
                "adv_rooftop" or "adv_dormitory" or "adv_dormterrace" or "adv_consultingroom"
                    or "adv_councilroom" or "adv_offstage" or "adv_waitingroom" => 2,
                "live_all001" => 0,
                _ => 3
            };
            if (period == "night") count = (count + 1) / 2;
            if (count == 0) return;
            var library = Resources.Load<CampusBystanderLibrary>("Showcase/Bystanders");
            if (library == null) return;
            var crowd = new GameObject("Campus bystanders").AddComponent<CampusBystanders>();
            crowd.transform.SetParent(floor.transform.parent, false);
            crowd.environment = sceneEnvironment;
            crowd.lightingProperties = new MaterialPropertyBlock();
            crowd.Spawn(library, floor, entrance, actorStand, scene, count,
                site is "adv_hallexterior" or "adv_riverbed" or "adv_toschool");
        }

        void Spawn(CampusBystanderLibrary library, BoxCollider floor, Transform entrance,
            Transform actorStand, string scene, int count, bool mixedClothes)
        {
            graph = PlayableGraph.Create("Campus bystander animation");
            graph.SetTimeUpdateMode(DirectorUpdateMode.GameTime);
            Physics.SyncTransforms();
            Vector3 forward = Vector3.ProjectOnPlane(actorStand.position - entrance.position, Vector3.up).normalized;
            if (forward == Vector3.zero) forward = entrance.forward;
            Vector3 right = Vector3.Cross(Vector3.up, forward);
            var bounds = floor.bounds;

            bool OnFloor(Vector3 point) =>
                point.x > bounds.min.x + .36f && point.x < bounds.max.x - .36f &&
                point.z > bounds.min.z + .36f && point.z < bounds.max.z - .36f;

            bool Clear(Vector3 a, Vector3 b)
            {
                if (!OnFloor(a) || !OnFloor(b) ||
                    Mathf.Min(DistanceToRoute(entrance.position, a, b), DistanceToRoute(actorStand.position, a, b)) < 1.25f)
                    return false;
                foreach (var person in people)
                    if (DistanceToRoute(person.a, a, b) < 1.05f || DistanceToRoute(person.b, a, b) < 1.05f ||
                        DistanceToRoute(a, person.a, person.b) < 1.05f || DistanceToRoute(b, person.a, person.b) < 1.05f)
                        return false;
                Vector3 foot = Vector3.up * .29f, head = Vector3.up * 1.53f;
                if (Physics.CheckCapsule(a + foot, a + head, .25f, Geometry, QueryTriggerInteraction.Ignore) ||
                    Physics.CheckCapsule(b + foot, b + head, .25f, Geometry, QueryTriggerInteraction.Ignore))
                    return false;
                Vector3 movement = b - a;
                return movement.sqrMagnitude < .001f || !Physics.CapsuleCast(a + foot, a + head, .25f,
                    movement.normalized, movement.magnitude, Geometry, QueryTriggerInteraction.Ignore);
            }

            foreach (var spot in Spots)
            {
                Vector3 a = entrance.position + spot.x * right + spot.y * forward;
                a.y = bounds.max.y;
                if (!Clear(a, a)) continue;
                Vector3 b = a;
                if (count >= 3 && people.Count % 2 == 0)
                {
                    Vector3 across = a + Mathf.Sign(spot.x) * right * 2.2f;
                    Vector3 along = a + forward * 2.65f;
                    if (Clear(a, across)) b = across;
                    else if (Clear(a, along)) b = along;
                }
                int index = mixedClothes ? people.Count % library.models.Length : people.Count % 2;
                AddPerson(library.models[index], a, b, spot.x > 0 ? -right : right);
                if (people.Count == count) break;
            }
            graph.Play();
            Debug.Log($"CAMPUS_BYSTANDERS scene={scene} count={people.Count} walkers={people.FindAll(p => p.a != p.b).Count}");
        }

        static float DistanceToRoute(Vector3 point, Vector3 a, Vector3 b)
        {
            point.y = a.y;
            Vector3 route = b - a;
            if (route.sqrMagnitude < .001f) return Vector3.Distance(point, a);
            float t = Mathf.Clamp01(Vector3.Dot(point - a, route) / route.sqrMagnitude);
            return Vector3.Distance(point, a + t * route);
        }

        void AddPerson(CampusBystanderLibrary.Model model, Vector3 a, Vector3 b, Vector3 facing)
        {
            bool mobile = a != b;
            Transform body = Instantiate(model.prefab, a,
                Quaternion.LookRotation(mobile ? b - a : facing), transform).transform;
            WardrobePlanarReflections.SetActorLayer(body.gameObject, bystander: true);
            var renderers = body.GetComponentsInChildren<SkinnedMeshRenderer>();
            foreach (var renderer in renderers)
                renderer.updateWhenOffscreen = false;
            var animator = body.gameObject.AddComponent<Animator>();
            animator.cullingMode = AnimatorCullingMode.CullUpdateTransforms;
            animator.applyRootMotion = false;
            int index = people.Count;
            float pace = IdleSpeed[index % IdleSpeed.Length];
            var idle = AnimationClipPlayable.Create(graph, model.idle);
            var walk = AnimationClipPlayable.Create(graph, model.walk);
            idle.SetApplyFootIK(false);
            walk.SetApplyFootIK(false);
            idle.SetTime(model.idle.length * Mathf.Repeat(index * .618f, 1f));
            walk.SetTime(model.walk.length * Mathf.Repeat(index * .381f, 1f));
            idle.SetSpeed(pace);
            walk.SetSpeed(pace);
            var mixer = AnimationMixerPlayable.Create(graph, 2);
            graph.Connect(idle, 0, mixer, 0);
            graph.Connect(walk, 0, mixer, 1);
            mixer.SetInputWeight(0, 1f);
            AnimationPlayableOutput.Create(graph, body.name, animator).SetSourcePlayable(mixer);
            var person = new Person
            {
                body = body, renderers = renderers, a = a, b = b, target = b, mixer = mixer,
                phase = index * 2.39996f, walkSpeed = WalkSpeed * pace, facingBias = index % 2 == 0 ? 1 : -1
            };
            var eyes = new List<RestEye>(2);
            foreach (var bone in body.GetComponentsInChildren<Transform>())
            {
                if (bone.name == "Spine") person.spine = bone;
                else if (bone.name == "Head") person.head = bone;
                else if (bone.name is "LeftEye" or "RightEye") eyes.Add(new RestEye(bone, body.forward));
            }
            person.eyes = eyes.ToArray();
            ApplyLighting(person);
            people.Add(person);
        }

        void ApplyLighting(Person person)
        {
            int volume = environment.FindActorLightingVolume(person.body.position + Vector3.up * .85f);
            if (volume == person.lightingVolume) return;
            person.lightingVolume = volume;
            var lighting = environment.ActorLightingForVolume(volume);
            lightingProperties.SetVector(MainColor, lighting.MainColor);
            lightingProperties.SetVector(MainDirection, lighting.MainDirection);
            lightingProperties.SetVector(ShadeMultiply, lighting.ShadeMultiply);
            foreach (var renderer in person.renderers) renderer.SetPropertyBlock(lightingProperties);
        }

        void Update()
        {
            float delta = Time.deltaTime;
            foreach (var person in people)
            {
                if (person.hasIdleGesture)
                {
                    if (person.head != null) person.head.localRotation = person.authoredHead;
                    if (person.spine != null) person.spine.localRotation = person.authoredSpine;
                    person.hasIdleGesture = false;
                }
                if (person.a == person.b) continue;
                Vector3 position = person.body.position;
                if ((person.target - position).sqrMagnitude < .0225f)
                    person.target = person.target == person.b ? person.a : person.b;
                Quaternion heading = Quaternion.LookRotation(person.target - position);
                person.body.rotation = Quaternion.RotateTowards(person.body.rotation, heading, 225f * delta);
                bool facingRoute = Quaternion.Angle(person.body.rotation, heading) < 18f;
                person.walking = Mathf.MoveTowards(person.walking, facingRoute ? 1f : 0f, 5f * delta);
                person.mixer.SetInputWeight(0, 1f - person.walking);
                person.mixer.SetInputWeight(1, person.walking);
                if (facingRoute)
                {
                    person.body.position = Vector3.MoveTowards(position, person.target, person.walkSpeed * person.walking * delta);
                    ApplyLighting(person);
                }
            }
        }

        void LateUpdate()
        {
            foreach (var person in people)
            {
                foreach (var eye in person.eyes) eye.Apply();
                float idleWeight = 1f - person.walking;
                if (idleWeight <= 0f) continue;
                float phase = Time.time * .57f + person.phase;
                float glance = Mathf.Sin(phase);
                float look = glance * Mathf.Abs(glance) * 15f * person.facingBias;
                if (person.head != null)
                {
                    person.authoredHead = person.head.localRotation;
                    person.head.Rotate(0, look * idleWeight, 0, Space.Self);
                }
                if (person.spine != null)
                {
                    person.authoredSpine = person.spine.localRotation;
                    person.spine.Rotate(0, 0, Mathf.Sin(phase * .76f) * 2.2f * idleWeight, Space.Self);
                }
                person.hasIdleGesture = true;
            }
        }

        void OnDestroy()
        {
            if (graph.IsValid()) graph.Destroy();
        }
    }
}
