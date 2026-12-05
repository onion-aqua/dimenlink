using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Story
{
    public sealed class StoryAssetRegistry : ScriptableObject
    {
        public const string ResourcePath = "StorySystem/AssetRegistry";

        [SerializeField] StoryAsset[] entries = Array.Empty<StoryAsset>();
        ILookup<string, StoryAsset> byRuntimeId;
        ILookup<(string type, string source), StoryAsset> bySource;

        public IReadOnlyList<StoryAsset> Entries => entries;
        public static StoryAssetRegistry LoadDefault() => Resources.Load<StoryAssetRegistry>(ResourcePath);

        public void SetEntries(IEnumerable<StoryAsset> assets)
        {
            entries = assets.ToArray();
            ResetLookup();
        }

        void ResetLookup() { byRuntimeId = null; bySource = null; }
        void OnValidate() => ResetLookup();

        public bool TryResolve(string type, string sourceId, string runtimeId, string characterId, string outfitId,
            out StoryAsset entry, out string reason)
        {
            return TryResolve(type, sourceId, runtimeId, characterId, outfitId, false, out entry, out reason);
        }

        internal bool TryResolve(string type, string sourceId, string runtimeId, string characterId, string outfitId,
            bool editorVerification, out StoryAsset entry, out string reason)
        {
            if (!TryGetCandidate(type, sourceId, runtimeId, characterId, outfitId, out entry, out reason)) return false;
            bool allowed = entry.IsPlaybackAvailable;
            #if UNITY_EDITOR
            allowed |= editorVerification && entry.Status is StoryAssetStatus.Mapped or StoryAssetStatus.RuntimeResolved;
            #endif
            if (!allowed)
            {
                reason = $"{entry.AssetId} is {entry.StatusId}.";
                entry = null;
                return false;
            }
            if (entry.RuntimeKind == "prefab" ? entry.HasRuntimeReference : entry.CanLoadRuntimeReference()) return true;

            reason = $"{entry.AssetId} has an unavailable {entry.RuntimeKind} reference.";
            entry = null;
            return false;
        }

        public bool TryGetCandidate(string type, string sourceId, string runtimeId, string characterId, string outfitId,
            out StoryAsset entry, out string reason)
        {
            entry = null;
            if (string.IsNullOrWhiteSpace(type) ||
                string.IsNullOrWhiteSpace(sourceId) && string.IsNullOrWhiteSpace(runtimeId))
            {
                reason = "A resource type and an asset ID are required.";
                return false;
            }

            var pool = !string.IsNullOrEmpty(runtimeId)
                ? (byRuntimeId ??= entries.ToLookup(asset => asset.AssetId, StringComparer.Ordinal))[runtimeId]
                : (bySource ??= entries.ToLookup(asset => (asset.Type, asset.SourceId)))[(type, sourceId)];
            var matches = pool.Where(asset => asset.Type == type &&
                (string.IsNullOrEmpty(sourceId) || asset.SourceId == sourceId) &&
                (string.IsNullOrEmpty(asset.CharacterId) || asset.CharacterId == characterId) &&
                (asset.OutfitIds.Length == 0 || Array.IndexOf(asset.OutfitIds, outfitId) >= 0)).ToArray();
            var bound = matches.Where(asset => asset.HasRuntimeReference).ToArray();
            var candidates = bound.Length > 0 ? bound : matches;
            if (candidates.Length == 1)
            {
                entry = candidates[0];
                reason = null;
                return true;
            }

            string lookup = string.IsNullOrEmpty(runtimeId) ? sourceId : runtimeId;
            reason = candidates.Length == 0
                ? $"No {type} mapping for '{lookup}' on '{characterId}/{outfitId}'."
                : $"Ambiguous {type} mapping for '{lookup}' on '{characterId}/{outfitId}'.";
            return false;
        }
    }
}
