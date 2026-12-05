using System;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    [Serializable]
    public sealed class ShowcaseCatalogData
    {
        public const string DefaultResourcePath = "Showcase/catalog";
        const string ExternalResourcePath = "Showcase/External/Robin/catalog";

        public ShowcaseCharacter[] entries = Array.Empty<ShowcaseCharacter>();

        public static ShowcaseCatalogData Load(string resourcePath)
        {
            var source = Resources.Load<TextAsset>(resourcePath);
            if (source == null) return null;
            var catalog = JsonUtility.FromJson<ShowcaseCatalogData>(source.text);
            if (catalog == null || resourcePath != DefaultResourcePath) return catalog;

            var external = Resources.Load<TextAsset>(ExternalResourcePath);
            if (external == null) return catalog;
            var baseIds = catalog.entries.Select(entry => entry.id).ToHashSet(StringComparer.Ordinal);
            catalog.entries = catalog.entries.Concat(JsonUtility.FromJson<ShowcaseCatalogData>(external.text).entries
                .Where(entry => !string.IsNullOrEmpty(entry.characterId) && baseIds.Add(entry.id))).ToArray();
            return catalog;
        }
    }

    [Serializable]
    public sealed class ShowcaseCharacter
    {
        public string id;
        public string characterId;
        public string CharacterId => string.IsNullOrEmpty(characterId) ? id.Split('-')[0] : characterId;
        public string displayName;
        public string outfitId;
        public string resourcePath;
        public string reactionResourcePath;
        public string physicsResourcePath;
        public float height;
        public bool previewOnly;
        [NonSerialized] public string wardrobeBundle;
    }

    [Serializable]
    internal sealed class SavedWardrobeLook
    {
        public string characterId, outfitId, headId;
    }
}
