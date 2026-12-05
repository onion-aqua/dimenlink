using System;
using System.Collections.Generic;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>
    /// Recovered ActorAnimation AArch64 collider and limit rules. Evidence and validation:
    /// work/original_physics/collision-recovery.{json,md}. No 0.7 tuning or rest-overlap tolerance.
    /// Input values are original fields; their signs and units are not normalized by this helper.
    /// </summary>
    public static class OriginalSwingCollision
    {
        public enum ColliderType : byte { Sphere = 0, Capsule = 1, Line = 2, Plane = 3, None = 4 }

        [Serializable]
        public struct RawCollider
        {
            public ColliderType type;
            public int collisionMask, seatDynamicCorrectionDisableCollisionMask;
            public Vector3 vector3_A, vector3_B;
            public float float_A, float_B;
        }

        [Serializable]
        public struct JobCollider
        {
            public bool active;
            public ColliderType type;
            public int collisionMask, seatDynamicCorrectionDisableCollisionMask;
            public Vector3 fastHitPosition;
            public float fastHitRadius;
            public Vector3 float3_A, float3_B;
            public float float_A, float_B;
            public Vector3 position, subPosition;
            public float scale;
        }

        public struct HitInfo
        {
            public Vector3 normal, position;
            // Sphere/segment queries return summed radii, NOT penetration depth.
            // Plane queries return penetration depth and use the original point as position.
            public float length;
            public Vector3 ProjectedPosition => position + normal * length;
        }

        public struct AxisFlags
        {
            public bool x, y, z;
            public AxisFlags(bool x, bool y, bool z) { this.x = x; this.y = y; this.z = z; }
        }

        public struct CollisionState
        {
            public Vector3 normal, position;
            public byte hitCheckCount;
        }

        public struct ChainEndpoint
        {
            public Vector3 parentPosition;
            public float parentRootWeight, boneLength;
        }

        const float NormalEpsilon = .00001f;
        const float SegmentSquaredEpsilon = .00001f;

        /// <summary>CampusActorAnimationJob chain construction 0xDD32CD8..0xDD32D94 (base 0x6567500..0x65675BC).</summary>
        public static JobCollider BuildChain(float radius, int fromCollisionMask, int toCollisionMask,
            Vector3 fromPosition, Vector3 toPosition, Vector3 fromLossyScale)
        {
            float scale = Mathf.Min(fromLossyScale.x, Mathf.Min(fromLossyScale.y, fromLossyScale.z));
            var collider = new JobCollider
            {
                active = true, type = ColliderType.Line, collisionMask = fromCollisionMask | toCollisionMask,
                // Native constructor zeroes the seated disable mask and both inset vectors.
                scale = scale, float_A = radius * scale, float_B = radius * scale
            };
            Update(ref collider, fromPosition, toPosition, Quaternion.identity);
            return collider;
        }

        /// <summary>
        /// CheckDynamicCollision 0x6580318. Static array order is significant: each hit updates
        /// the child collider before the next query. Native reprojection applies to Slide too.
        /// </summary>
        public static void CheckDynamicCollision(ref JobCollider childCollider,
            IReadOnlyList<JobCollider> staticColliders, bool seated, Vector3 parentPosition,
            Quaternion parentRotation, float childBoneLength, ref Vector3 childPosition,
            out CollisionState collision)
        {
            collision = default;
            for (int i = 0; i < staticColliders.Count; ++i)
            {
                JobCollider target = staticColliders[i];
                if (!TryCollide(childCollider, target, seated, out HitInfo hit)) continue;
                Vector3 offset = hit.ProjectedPosition - parentPosition;
                float squared = offset.sqrMagnitude;
                childPosition = parentPosition + (squared > 9.999999439624929e-11f
                    ? offset * (childBoneLength / Mathf.Sqrt(squared)) : Vector3.zero);
                Update(ref childCollider, childPosition, parentPosition, parentRotation);
                collision.normal = hit.normal;
                collision.position = childPosition;
                collision.hitCheckCount = unchecked((byte)(collision.hitCheckCount + 1));
            }
        }

        /// <summary>
        /// CheckChainCollision 0x65805B4. Push both endpoints by the collision's component
        /// perpendicular to their segment, then constrain each to its own corrected parent.
        /// parentPosition is the parent dynamic bone's selfTx.translation, not the child pose.
        /// </summary>
        public static void CheckChainCollision(ref JobCollider chainCollider,
            IReadOnlyList<JobCollider> staticColliders, bool seated,
            ref Vector3 fromPosition, ref Vector3 toPosition, Quaternion fromRotation,
            ChainEndpoint from, ChainEndpoint to, Vector3 hipsPosition, float globalRootWeight,
            bool heightCorrectionNeeded, float inverseHeightCorrectionBoneScale,
            out CollisionState collision)
        {
            collision = default;
            Vector3 fromRoot = from.parentPosition + hipsPosition * ((1 - globalRootWeight * from.parentRootWeight)
                * (heightCorrectionNeeded ? inverseHeightCorrectionBoneScale : 1));
            Vector3 toRoot = to.parentPosition + hipsPosition * ((1 - globalRootWeight * to.parentRootWeight)
                * (heightCorrectionNeeded ? inverseHeightCorrectionBoneScale : 1));
            for (int i = 0; i < staticColliders.Count; ++i)
            {
                JobCollider target = staticColliders[i];
                if (!TryCollide(chainCollider, target, seated, out HitInfo hit)) continue;
                Vector3 direction = toPosition - fromPosition;
                // Original code divides directly; no invented degenerate-segment fallback.
                direction *= 1 / Mathf.Sqrt(direction.sqrMagnitude);
                Vector3 projected = hit.ProjectedPosition;
                Vector3 delta = projected - (fromPosition + direction * Vector3.Dot(direction, projected - fromPosition));
                fromPosition = ProjectToLength(fromRoot, fromPosition + delta, from.boneLength);
                toPosition = ProjectToLength(toRoot, toPosition + delta, to.boneLength);
                Update(ref chainCollider, fromPosition, toPosition, fromRotation);
                collision.normal = hit.normal;
                collision.position = chainCollider.fastHitPosition;
                collision.hitCheckCount = unchecked((byte)(collision.hitCheckCount + 1));
            }
        }

        static Vector3 ProjectToLength(Vector3 root, Vector3 candidate, float boneLength)
        {
            Vector3 delta = candidate - root;
            float squared = delta.sqrMagnitude;
            return root + (squared > 9.999999439624929e-11f
                ? delta / Mathf.Sqrt(squared) * boneLength : Vector3.zero);
        }

        /// <summary>ConvertJobCollider 0x657F91C. Line connects this transform to its PARENT.</summary>
        public static JobCollider Build(RawCollider raw, bool active, Vector3 position,
            Vector3 parentPosition, Quaternion rotation, Vector3 lossyScale, bool hasParent = true)
        {
            var job = new JobCollider
            {
                active = active, type = raw.type, collisionMask = raw.collisionMask,
                seatDynamicCorrectionDisableCollisionMask = raw.seatDynamicCorrectionDisableCollisionMask,
                scale = Mathf.Min(lossyScale.x, Mathf.Min(lossyScale.y, lossyScale.z))
            };
            switch (raw.type)
            {
                case ColliderType.Sphere:
                    job.float3_A = raw.vector3_A * job.scale;
                    job.float_A = raw.float_A * job.scale;
                    Update(ref job, position, Vector3.zero, rotation);
                    break;
                case ColliderType.Capsule:
                    job.float_A = raw.float_A * job.scale;
                    job.float_B = raw.float_B * job.scale;
                    int axis = (int)raw.vector3_B.x;
                    if (axis < 0 || axis > 2) throw new ArgumentOutOfRangeException(nameof(raw), "Original capsule axis must index 0..2.");
                    var offset = Vector3.zero;
                    // Native code subtracts radius A and DOES NOT clamp negative half-segments.
                    offset[axis] = raw.vector3_B.y * .5f * job.scale - job.float_A;
                    job.float3_A = raw.vector3_A * job.scale - offset;
                    job.float3_B = raw.vector3_A * job.scale + offset;
                    Update(ref job, position, Vector3.zero, rotation);
                    break;
                case ColliderType.Line:
                    if (hasParent)
                    {
                        job.float_A = raw.float_A * job.scale;
                        job.float_B = raw.float_B * job.scale;
                        job.float3_A = raw.vector3_A;
                        Update(ref job, position, parentPosition, Quaternion.identity);
                    }
                    else Update(ref job, Vector3.zero, Vector3.zero, Quaternion.identity);
                    break;
                case ColliderType.None:
                    UpdateFastHit(ref job);
                    break;
                case ColliderType.Plane:
                    // ConvertJobCollider has no serialized Plane branch. Native planes are supplied
                    // by another path; do not invent a raw A/B-to-plane conversion here.
                    throw new NotSupportedException("Native ConvertJobCollider has no raw Plane construction branch. Supply an already constructed plane JobCollider.");
                default:
                    throw new ArgumentOutOfRangeException(nameof(raw));
            }
            return job;
        }

        /// <summary>UpdateCollider 0x657FE64; positions/radii are native job fields.</summary>
        public static void Update(ref JobCollider job, Vector3 position, Vector3 parentPosition, Quaternion rotation)
        {
            if (job.type == ColliderType.Sphere)
                job.position = position + rotation * job.float3_A;
            else if (job.type == ColliderType.Capsule)
            {
                job.position = position + rotation * job.float3_A;
                job.subPosition = position + rotation * job.float3_B;
            }
            else if (job.type == ColliderType.Line)
            {
                if (job.float3_A.x > 0 || job.float3_A.y > 0)
                {
                    Vector3 span = parentPosition - position;
                    float distance = span.magnitude;
                    if (distance > .01f)
                    {
                        float a = Mathf.Max(0, job.float3_A.x) * job.scale;
                        float b = Mathf.Max(0, job.float3_A.y) * job.scale;
                        float sum = a + b;
                        if (distance < sum)
                        {
                            float excess = sum - distance;
                            a -= a * excess / sum;
                            // Deliberately sequential: 0x6580174..0x658018C uses updated a here.
                            b -= b * excess / (b + a);
                            a = Mathf.Max(0, a);
                            b = Mathf.Max(0, b);
                        }
                        span /= distance;
                        position += span * a;
                        parentPosition -= span * b;
                    }
                }
                job.position = position;
                job.subPosition = parentPosition;
            }
            UpdateFastHit(ref job);
        }

        /// <summary>UpdateFastHitCollider 0x65801FC: 10% broad-phase margin.</summary>
        public static void UpdateFastHit(ref JobCollider job)
        {
            if (job.type == ColliderType.Sphere || job.type == ColliderType.Plane)
            {
                job.fastHitPosition = job.position;
                job.fastHitRadius = job.float_A * 1.1f;
            }
            else if (job.type == ColliderType.Capsule || job.type == ColliderType.Line)
            {
                job.fastHitPosition = (job.position + job.subPosition) * .5f;
                job.fastHitRadius = ((job.position - job.subPosition).magnitude * .5f + Mathf.Max(job.float_A, job.float_B)) * 1.1f;
            }
        }

        /// <summary>
        /// ProcessColliderToCollider 0x6580BA8. Native dynamic callers are Sphere or Line;
        /// Capsule as the FROM type is intentionally not supported by this dispatch.
        /// The native method filters type/masks but does not inspect job.active.
        /// </summary>
        public static bool TryCollide(in JobCollider from, in JobCollider to, bool seated, out HitInfo hit)
        {
            hit = default;
            if (from.type == ColliderType.None || to.type == ColliderType.None) return false;
            int maskA = from.collisionMask, maskB = to.collisionMask;
            if (seated)
            {
                maskA &= ~from.seatDynamicCorrectionDisableCollisionMask;
                maskB &= ~to.seatDynamicCorrectionDisableCollisionMask;
            }
            if ((maskA & maskB) == 0) return false;
            if (to.type == ColliderType.Plane)
            {
                if (from.type == ColliderType.Sphere) return SpherePlane(from, to, out hit);
                if (from.type == ColliderType.Line) return CapsulePlane(from, to, out hit);
                return false;
            }
            float sum = from.fastHitRadius + to.fastHitRadius;
            if ((from.fastHitPosition - to.fastHitPosition).sqrMagnitude > sum * sum) return false;
            if (from.type == ColliderType.Sphere)
            {
                if (to.type == ColliderType.Sphere) return SphereSphere(from, to, out hit);
                if (to.type == ColliderType.Capsule || to.type == ColliderType.Line) return SphereCapsule(from, to, false, out hit);
            }
            else if (from.type == ColliderType.Line)
            {
                if (to.type == ColliderType.Sphere) return SphereCapsule(to, from, true, out hit);
                if (to.type == ColliderType.Capsule || to.type == ColliderType.Line) return CapsuleCapsule(from, to, out hit);
            }
            return false;
        }

        public static bool SphereSphere(in JobCollider a, in JobCollider b, out HitInfo hit)
            => Hit(a.position - b.position, b.position, a.float_A + b.float_A, out hit);

        /// <summary>CollisionSphereCapsule 0x6581090; radius interpolates at closest axial parameter.</summary>
        public static bool SphereCapsule(in JobCollider sphere, in JobCollider capsule, bool invert, out HitInfo hit)
        {
            Vector3 span = capsule.subPosition - capsule.position;
            float projection = Vector3.Dot(span, sphere.position - capsule.position);
            float t = projection <= 0 ? 0 : projection >= span.sqrMagnitude ? 1 : projection / span.sqrMagnitude;
            Vector3 point = capsule.position + span * t;
            float radius = sphere.float_A + capsule.float_A * (1 - t) + capsule.float_B * t;
            return invert ? Hit(point - sphere.position, sphere.position, radius, out hit)
                : Hit(sphere.position - point, point, radius, out hit);
        }

        /// <summary>CollisionCapsuleCapsule 0x658128C; native squared-length epsilon is 1e-5.</summary>
        public static bool CapsuleCapsule(in JobCollider a, in JobCollider b, out HitInfo hit)
        {
            Vector3 d1 = a.subPosition - a.position, d2 = b.subPosition - b.position, r = a.position - b.position;
            float aa = Vector3.Dot(d1, d1), ee = Vector3.Dot(d2, d2), f = Vector3.Dot(d2, r);
            float s, t;
            if (aa <= SegmentSquaredEpsilon && ee <= SegmentSquaredEpsilon) { s = t = 0; }
            else if (aa <= SegmentSquaredEpsilon) { s = 0; t = Mathf.Clamp01(f / ee); }
            else
            {
                float c = Vector3.Dot(d1, r);
                if (ee <= SegmentSquaredEpsilon) { t = 0; s = Mathf.Clamp01(-c / aa); }
                else
                {
                    float bb = Vector3.Dot(d1, d2), denominator = aa * ee - bb * bb;
                    s = denominator > SegmentSquaredEpsilon ? Mathf.Clamp01((bb * f - c * ee) / denominator) : 0;
                    t = (bb * s + f) / ee;
                    if (t < 0) { t = 0; s = Mathf.Clamp01(-c / aa); }
                    else if (t > 1) { t = 1; s = Mathf.Clamp01((bb - c) / aa); }
                }
            }
            Vector3 pa = a.position + d1 * s, pb = b.position + d2 * t;
            float radiusA = a.float_A * (1 - s) + a.float_B * s;
            float radiusB = b.float_A * (1 - t) + b.float_B * t;
            return Hit(pa - pb, pb, radiusA + radiusB, out hit);
        }

        public static bool SpherePlane(in JobCollider sphere, in JobCollider plane, out HitInfo hit)
        {
            float distance = Vector3.Dot(sphere.position, plane.subPosition) - plane.float_A;
            hit = default;
            if (distance > sphere.float_A) return false;
            hit = new HitInfo { normal = plane.subPosition, position = sphere.position, length = sphere.float_A - distance };
            return true;
        }

        public static bool CapsulePlane(in JobCollider capsule, in JobCollider plane, out HitInfo hit)
        {
            float a = Vector3.Dot(capsule.position, plane.subPosition) - plane.float_A;
            float b = Vector3.Dot(capsule.subPosition, plane.subPosition) - plane.float_A;
            bool useB = b < a;
            float distance = useB ? b : a, radius = useB ? capsule.float_B : capsule.float_A;
            hit = default;
            if (distance > radius) return false;
            hit = new HitInfo { normal = plane.subPosition, position = useB ? capsule.subPosition : capsule.position, length = radius - distance };
            return true;
        }

        static bool Hit(Vector3 difference, Vector3 target, float radiusSum, out HitInfo hit)
        {
            float squared = difference.sqrMagnitude;
            hit = default;
            if (squared > radiusSum * radiusSum) return false;
            float length = Mathf.Sqrt(squared);
            hit = new HitInfo { normal = length > NormalEpsilon ? difference / length : Vector3.zero, position = target, length = radiusSum };
            return true;
        }

        /// <summary>Native ToUnityEuler 0x6581A40/0x657DD9C; signed Z-X-Y angles, no [0,360) wrapping.</summary>
        public static Vector3 ToNativeEuler(Quaternion q)
        {
            float x2 = q.x * q.x, y2 = q.y * q.y, z2 = q.z * q.z, w2 = q.w * q.w;
            return new Vector3(
                (float)Math.Asin(2f * (q.y * q.z - q.w * q.x)),
                (float)Math.Atan2(-2f * (q.x * q.z + q.w * q.y), w2 - x2 - y2 + z2),
                (float)Math.Atan2(-2f * (q.x * q.y + q.w * q.z), w2 - x2 + y2 - z2)) * -57.295780181884766f;
        }

        /// <summary>Native ToUnityQuaternion 0x6581BAC. Explicit formula avoids Unity angle normalization.</summary>
        public static Quaternion FromNativeEuler(Vector3 degrees)
        {
            Vector3 half = degrees * .01745329238474369f * .5f;
            float sx = (float)Math.Sin(half.x), sy = (float)Math.Sin(half.y), sz = (float)Math.Sin(half.z);
            float cx = (float)Math.Cos(half.x), cy = (float)Math.Cos(half.y), cz = (float)Math.Cos(half.z);
            return new Quaternion(sy * sz * cx + sx * cy * cz, sy * cx * cz - sz * sx * cy,
                sz * cx * cy - sy * sx * cz, sx * sy * sz + cx * cy * cz);
        }

        /// <summary>
        /// CalcDynamicSwing 0x65783D4..0x65786BC limit block. Candidate is WORLD rotation;
        /// ordinary limits use parentTx.rotation space. Reference flags compare WORLD signed Euler.
        /// Reference constraints are only reached when useLimit=true, matching the native branch.
        /// </summary>
        public static Quaternion LimitSwing(Quaternion candidateWorld, Quaternion parentWorld,
            bool useLimit, Vector3 negative, Vector3 positive, bool seated, float seatDynamicCorrection,
            bool hasReference, Quaternion referenceWorld, AxisFlags referenceMin, AxisFlags referenceMax)
        {
            if (!useLimit) return candidateWorld;
            float inverseNorm = 1 / (parentWorld.x * parentWorld.x + parentWorld.y * parentWorld.y
                + parentWorld.z * parentWorld.z + parentWorld.w * parentWorld.w);
            var inverse = new Quaternion(-parentWorld.x * inverseNorm, -parentWorld.y * inverseNorm,
                -parentWorld.z * inverseNorm, parentWorld.w * inverseNorm);
            Vector3 angles = ToNativeEuler(inverse * candidateWorld);
            if (!(seated && (double)seatDynamicCorrection >= .00001d)) angles = ClampAxes(angles, negative, positive);
            candidateWorld = parentWorld * FromNativeEuler(angles);
            if (hasReference)
            {
                angles = ToNativeEuler(candidateWorld);
                Vector3 reference = ToNativeEuler(referenceWorld);
                if (referenceMax.x) angles.x = Mathf.Min(angles.x, reference.x);
                if (referenceMax.y) angles.y = Mathf.Min(angles.y, reference.y);
                if (referenceMax.z) angles.z = Mathf.Min(angles.z, reference.z);
                if (referenceMin.x) angles.x = Mathf.Max(angles.x, reference.x);
                if (referenceMin.y) angles.y = Mathf.Max(angles.y, reference.y);
                if (referenceMin.z) angles.z = Mathf.Max(angles.z, reference.z);
                candidateWorld = FromNativeEuler(angles);
            }
            return candidateWorld;
        }

        /// <summary>
        /// CalcDynamicSlide 0x6578748: child translation in parent selfTx space. Source integer
        /// limit values are millimetres for Slide, converted by .001; they are not Euler angles.
        /// </summary>
        public static Vector3 LimitSlide(Vector3 candidateLocal, Vector3 originalLocal, bool useLimit,
            Vector3 negative, Vector3 positive, float weight)
        {
            Vector3 delta = candidateLocal - originalLocal;
            if (useLimit) delta = ClampAxes(delta, negative * .001f, positive * .001f);
            return originalLocal + delta * weight;
        }

        static Vector3 ClampAxes(Vector3 v, Vector3 minimum, Vector3 maximum)
            => new Vector3(Mathf.Max(minimum.x, Mathf.Min(maximum.x, v.x)),
                Mathf.Max(minimum.y, Mathf.Min(maximum.y, v.y)), Mathf.Max(minimum.z, Mathf.Min(maximum.z, v.z)));
    }
}
