using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>The complete recovered per-outfit component configuration, without showcase tuning overrides.</summary>
    [CreateAssetMenu(menuName="Campus/Original Physics Configuration")]
    public sealed class ShowcaseOriginalPhysicsProfile:ScriptableObject
    {
        public string characterId,outfitId;
        public string hipsBoneName="Hips";
        public TextAsset originalConfiguration;
        public string configurationSha256;
        public int sourceDynamicBones,sourceStaticColliders,sourceChains,sourceHairDrivers,sourceSkirtDrivers;
    }
}
