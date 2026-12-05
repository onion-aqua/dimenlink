using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Original ActorSwing parameters consumed by the explicitly adapted showcase solver.</summary>
    [CreateAssetMenu(menuName = "Campus/Character Secondary Motion")]
    public sealed class ShowcaseSecondaryMotionProfile : ScriptableObject
    {
        public string characterId;
        public string outfitId;
        public bool originalAlgorithmRecovered = false;
        public bool simulationEnabled = true;
        [Min(0)] public float responseScale = 1.25f;
        [Range(0, 1)] public float inertia = .25f;
        [Range(0, 60)] public float maxAngle = 15;
        public Bone[] bones = Array.Empty<Bone>();
        public Collider[] colliders = Array.Empty<Collider>();
        public Link[] links = Array.Empty<Link>();
        public Driver[] garmentDrivers = Array.Empty<Driver>();

        [Serializable]
        public sealed class Bone
        {
            public string name;
            public string childName;
            public string category;
            public int sourceDynamicType;
            public Vector3 tip;
            public float damping, stiffness, spring, mass, rootWeight, pointRadius;
            public int collisionMask;
            public bool useLimits;
            public Vector3 minAngles, maxAngles;
        }

        [Serializable]
        public sealed class Collider
        {
            public string boneName;
            public string endBoneName;
            public int sourceType, mask, axis;
            public Vector3 center;
            // For type 1, source B.y is explicitly adapted as the full axis segment length.
            public float length, radiusA, radiusB;
        }

        [Serializable]
        public sealed class Link
        {
            public string a, b;
            public float radius;
        }

        [Serializable]
        public sealed class Driver
        {
            public string boneName, referenceBoneName;
            public int rotationOrder, connectionAxis;
            public Vector3 inner, outer, minAngles, maxAngles;
        }
    }
}
