using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>
    /// Arithmetic recovered from the original ARM64 ActorAnimation.Runtime implementation.
    /// The caller supplies authored/root-space poses, original parameters, collision and limit stages.
    /// Address evidence and unboxed field layouts: work/original_physics/.
    /// </summary>
    public static class OriginalSwingCore
    {
        public const float NativeStepSeconds = .01667f;
        public const float NativeStepGain = .6668f;
        public const int Swing = 0;
        public const int Slide = 1;
        const float NativeEpsilon = .00001f;
        const float NativeSquaredEpsilon = 9.999999439624929e-11f;

        [Serializable]
        public struct Pose
        {
            public Vector3 position;
            public Quaternion rotation;
            public Pose(Vector3 position, Quaternion rotation) { this.position = position; this.rotation = rotation; }
            public static Pose Identity => new Pose(Vector3.zero, Quaternion.identity);
            public Vector3 TransformPoint(Vector3 point) => position + rotation * point;
            public static Pose Multiply(Pose parent, Pose local)
                => new Pose(parent.TransformPoint(local.position), parent.rotation * local.rotation);
            public static Pose Relative(Pose parent, Pose world)
            {
                var inverse = Inverse(parent.rotation);
                return new Pose(inverse * (world.position - parent.position), inverse * world.rotation);
            }
        }

        [Serializable]
        public struct OriginalBone
        {
            public int dynamicType, resetType;
            // These describe this node relative to its parent, not this node's child.
            public Vector3 boneAxis;
            public float boneLength;
            public float damping, stiffness, spring, pendulum, pendulumRange, mass;
            public float axisAddXToY, axisAddXToZ, wind, rootWeight;
            public bool useWindGlobalForce;
        }

        [Serializable]
        public struct State
        {
            public Pose localPose, selfPose;
            // Native job stores a child's displacement on the parent node (unboxed 0x11c).
            public Vector3 childSpeed;
            public int prewarmCount;
        }

        // ActorSwingJobDynamicBoneCash, unboxed size 0x40. This cache is only
        // used to terminate prewarming once five successive positions settle.
        public struct PrewarmCache
        {
            public Vector3 position0, position1, position2, position3, position4;
            public int count;
        }

        // Original Add/IsConverged at 0x65789f4 / 0x6578a8c.
        public static bool CachePrewarmPosition(ref PrewarmCache cache, Vector3 position)
        {
            switch (cache.count % 5)
            {
                case 0: cache.position0 = position; break;
                case 1: cache.position1 = position; break;
                case 2: cache.position2 = position; break;
                case 3: cache.position3 = position; break;
                case 4: cache.position4 = position; break;
            }
            cache.count++;
            if (cache.count < 5) return false;
            float sum = (cache.position0 - cache.position1).sqrMagnitude + (cache.position1 - cache.position2).sqrMagnitude;
            sum += (cache.position2 - cache.position3).sqrMagnitude;
            sum += (cache.position3 - cache.position4).sqrMagnitude;
            sum += (cache.position4 - cache.position0).sqrMagnitude;
            return sum < .000001f;
        }

        // ActorSwingJobDynamicBone.Reset, 0x6578b8c. initialLocal is explicitly selected by the caller.
        public static State Initialize(ref OriginalBone bone, Pose initialLocal, Pose initialRootSpace, int prewarmCount = 5)
        {
            float length = initialLocal.position.magnitude;
            bone.boneLength = length;
            bone.boneAxis = length > NativeEpsilon ? initialLocal.position / length : Vector3.right;
            return new State { localPose = initialLocal, selfPose = initialRootSpace, childSpeed = Vector3.zero, prewarmCount = prewarmCount };
        }

        // ActorSwingUtility.UpdateSpringPosition, 0x6581968.
        public static Vector3 UpdateSpringPosition(Vector3 selfPosition, Vector3 childPosition, float length)
        {
            var difference = childPosition - selfPosition;
            float squared = Vector3.Dot(difference, difference);
            return squared > NativeSquaredEpsilon ? selfPosition + difference * (length / Mathf.Sqrt(squared)) : selfPosition;
        }

        // ActorAnimationSwingJobSkeleton.CalcStiffnessPendulum, 0x6575f6c.
        public static Vector3 CalcStiffnessPendulum(OriginalBone child, Pose selfPose, Pose childPose, Pose childDefaultPose)
        {
            float subtraction = 0;
            if (child.dynamicType == Swing)
            {
                if (child.pendulum > NativeEpsilon && child.pendulumRange > NativeEpsilon)
                {
                    // Native code compares these root-space translations directly; it does not
                    // subtract selfPose.position in this pendulum term.
                    float cosine = Mathf.Abs(Vector3.Dot(childPose.position, childDefaultPose.position)) /
                        (childPose.position.magnitude * childDefaultPose.position.magnitude);
                    float excess = cosine - (1 - child.pendulumRange);
                    subtraction = (float.IsNaN(excess) ? 0 : Mathf.Max(0, excess)) / child.pendulumRange * child.pendulum;
                }
                return selfPose.rotation * child.boneAxis * (child.stiffness - subtraction);
            }
            if (child.pendulum > NativeEpsilon && child.pendulumRange > NativeEpsilon)
            {
                float distance = Vector3.Distance(childDefaultPose.position, childPose.position) * 10;
                subtraction = (1 - Mathf.Min(distance, child.pendulumRange) / child.pendulumRange) * child.pendulum;
            }
            return (selfPose.TransformPoint(child.boneAxis * child.boneLength) - childPose.position) * (child.stiffness - subtraction);
        }

        // Force stage of ProcessDynamicBones, 0x6574ea4..0x65753ac.
        // child parameters are read through pChildDynamic; parent.childSpeed is the spring history.
        // windRootSpace is already multiplied by child.wind and converted to simulation root space.
        // On prewarm passes native code disables spring and axis coupling, but retains other terms.
        public static Vector3 IntegrateChild(ref State parent, OriginalBone parentParameters, OriginalBone childParameters,
            Pose parentPose, Pose childPose, Pose childDefaultPose, float swingPower, Vector3 windRootSpace,
            Quaternion previousParentRotation, float stepSeconds = NativeStepSeconds, bool prewarming = false)
        {
            float dampingComplement = 1 - childParameters.damping;
            Vector3 force = (childDefaultPose.position - childPose.position) * (dampingComplement * dampingComplement);
            force += CalcStiffnessPendulum(childParameters, parentPose, childPose, childDefaultPose);
            force.y -= childParameters.mass * .01f;
            if (parentParameters.useWindGlobalForce) force += windRootSpace;
            if (!prewarming) force += parent.childSpeed * childParameters.spring;
            if (parentParameters.dynamicType == Slide && !prewarming)
            {
                var local = Inverse(previousParentRotation) * force;
                local.y += childParameters.axisAddXToY * NativeSign(local.y) * Mathf.Abs(local.x);
                local.z += childParameters.axisAddXToZ * NativeSign(local.z) * Mathf.Abs(local.x);
                force = previousParentRotation * local;
            }
            float gain = stepSeconds > NativeStepSeconds ? NativeStepGain : stepSeconds * 40;
            Vector3 displacement = force * (gain * swingPower);
            parent.childSpeed = displacement;
            return childPose.position + displacement;
        }

        // ActorSwingUtility.GetRootCorrectionCancelPosition, 0x6582074.
        public static Vector3 RootCorrectionCancelPosition(Vector3 rootPosition,
            float globalRootWeight, float horizontalWeight, float verticalWeight,
            float boneHorizontalWeight, float boneVerticalWeight)
        {
            return new Vector3(rootPosition.x * (1 - globalRootWeight * horizontalWeight * boneHorizontalWeight),
                rootPosition.y * (1 - globalRootWeight * verticalWeight * boneVerticalWeight),
                rootPosition.z * (1 - globalRootWeight * horizontalWeight * boneHorizontalWeight));
        }

        // Candidate before original angle/reference constraints, CalcDynamicSwing 0x65782a8..0x65783cc.
        public static Quaternion SwingCandidate(Pose parentPose, Pose childPose, Vector3 childAxis)
            => FromToRotation(parentPose.rotation * childAxis, childPose.position - parentPose.position) * parentPose.rotation;

        // ProcessDynamicBones, 0x65754b8..0x65755e0. This intermediate update
        // precedes length projection and collisions. During prewarming the
        // right factor stays at the rotation saved before the local loop.
        public static Quaternion IntegrateSwingRotation(Pose parentPose, Pose childPose, Vector3 childAxis, Quaternion defaultRotation)
            => FromToRotation(parentPose.rotation * childAxis, childPose.position - parentPose.position) * defaultRotation;

        // CalcDynamicSwing's final weight stage, 0x65786c0. Limits act on candidate before this stage.
        public static Pose FinishSwing(Pose parentPose, Quaternion defaultRotation, Quaternion limitedCandidate, float weight)
            => new Pose(parentPose.position, NativeSlerp(defaultRotation, limitedCandidate, weight));

        // CalcDynamicSlide, 0x65787b4..0x6578930. Limits are in original millimetres, not degrees.
        public static Pose CalcDynamicSlide(Pose parentPose, Pose childPose, Pose originalChildLocal,
            bool useLimits, Vector3 minimumMillimetres, Vector3 maximumMillimetres, float weight)
        {
            Pose local = Pose.Relative(parentPose, childPose);
            var delta = local.position - originalChildLocal.position;
            if (useLimits)
            {
                delta.x = Mathf.Clamp(delta.x, minimumMillimetres.x * .001f, maximumMillimetres.x * .001f);
                delta.y = Mathf.Clamp(delta.y, minimumMillimetres.y * .001f, maximumMillimetres.y * .001f);
                delta.z = Mathf.Clamp(delta.z, minimumMillimetres.z * .001f, maximumMillimetres.z * .001f);
            }
            local.position = originalChildLocal.position + delta * weight;
            return Pose.Multiply(parentPose, local);
        }

        // ActorSwingUtility.FromToRotation, 0x6581c74. Preserve native tiny/opposite-vector branches.
        public static Quaternion FromToRotation(Vector3 from, Vector3 to)
        {
            var normalizedFrom = NormalizeSafe(from);
            var normalizedTo = NormalizeSafe(to);
            float cosine = Vector3.Dot(normalizedFrom, normalizedTo);
            if (cosine >= 1) return Quaternion.identity;
            if (cosine <= -1)
            {
                var axis = new Vector3(0, from.z, -from.y);
                if (axis.sqrMagnitude < 1.000000013351432e-10f) axis = new Vector3(-from.z, 0, from.x);
                // Native antiparallel branch does not normalize its selected cross axis.
                return new Quaternion(axis.x, axis.y, axis.z, -4.371138828673793e-08f);
            }
            var rotationAxis = NormalizeSafe(Vector3.Cross(from, to));
            float angle = (float)Math.Acos(cosine) * .5f;
            float sine = (float)Math.Sin(angle);
            return new Quaternion(rotationAxis.x * sine, rotationAxis.y * sine, rotationAxis.z * sine, (float)Math.Cos(angle));
        }

        // Native affine inverse, also usable without Unity's native quaternion bindings in offline tests.
        public static Quaternion Inverse(Quaternion q)
        {
            float inverseNorm = 1 / (q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w);
            return new Quaternion(-q.x * inverseNorm, -q.y * inverseNorm, -q.z * inverseNorm, q.w * inverseNorm);
        }

        // Original shared slerp implementation at 0x656cb90; weight is not clamped.
        public static Quaternion NativeSlerp(Quaternion a, Quaternion b, float weight)
        {
            float cosine = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w;
            if (cosine < 0) { cosine = -cosine; b = new Quaternion(-b.x, -b.y, -b.z, -b.w); }
            if (cosine >= .9994999766349792f)
            {
                var q = new Quaternion(a.x + (b.x - a.x) * weight, a.y + (b.y - a.y) * weight,
                    a.z + (b.z - a.z) * weight, a.w + (b.w - a.w) * weight);
                float inverseLength = 1 / Mathf.Sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w);
                return new Quaternion(q.x * inverseLength, q.y * inverseLength, q.z * inverseLength, q.w * inverseLength);
            }
            float angle = (float)Math.Acos(cosine), inverseSine = 1 / Mathf.Sqrt(1 - cosine * cosine);
            float first = (float)Math.Sin((1 - weight) * angle) * inverseSine;
            float second = (float)Math.Sin(weight * angle) * inverseSine;
            return new Quaternion(a.x * first + b.x * second, a.y * first + b.y * second,
                a.z * first + b.z * second, a.w * first + b.w * second);
        }

        static Vector3 NormalizeSafe(Vector3 value)
        {
            float squared = value.sqrMagnitude;
            return squared > 1.1754943508222875e-38f ? value * (1 / Mathf.Sqrt(squared)) : Vector3.zero;
        }

        static float NativeSign(float value) => value > 0 ? 1 : value < 0 ? -1 : 0;
    }
}
