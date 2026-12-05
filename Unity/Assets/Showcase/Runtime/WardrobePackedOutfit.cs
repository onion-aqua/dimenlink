using UnityEngine;

namespace Campus.Showcase
{
    public sealed class WardrobePackedOutfit : ScriptableObject
    {
        public GameObject prefab;
        public ShowcaseOriginalPhysicsProfile physics;
        public ShowcaseFaceDetailProfile faceDetails;
        public WardrobePerformance.Outfit performance;
    }
}
