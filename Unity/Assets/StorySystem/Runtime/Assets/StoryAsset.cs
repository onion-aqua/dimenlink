using System;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    public enum StoryAssetStatus
    {
        IndexedOnly,
        Mapped,
        RuntimeResolved,
        PlaybackVerified,
        Missing,
        Ambiguous,
        Unsupported
    }

    [Serializable]
    public sealed class StoryAsset
    {
        [field: SerializeField] public string AssetId { get; set; }
        [field: SerializeField] public string SourceId { get; set; }
        [field: SerializeField] public string Type { get; set; }
        [field: SerializeField] public string CharacterId { get; set; }
        [field: SerializeField] public string[] OutfitIds { get; set; } = Array.Empty<string>();
        [field: SerializeField] public string Track { get; set; }
        [field: SerializeField] public float DurationSeconds { get; set; }
        [field: SerializeField] public bool Loop { get; set; }
        [field: SerializeField] public string[] SemanticTags { get; set; } = Array.Empty<string>();
        [field: SerializeField] public StoryAssetStatus Status { get; set; }
        [field: SerializeField] public string RuntimeKind { get; set; }
        [field: SerializeField] public string RuntimeKey { get; set; }
        [field: SerializeField] public string RuntimePath { get; set; }
        [field: SerializeField] public string ResourcesPath { get; set; }
        [field: SerializeField] public string Guid { get; set; }
        [field: SerializeField] public Object Asset { get; set; }
        [field: SerializeField] public string SourceBundle { get; set; }
        [field: SerializeField] public string SourcePathId { get; set; }
        [field: SerializeField] public string SourceClipName { get; set; }
        [field: SerializeField] public int SourceSubstream { get; set; }
        [field: SerializeField] public string VerifiedBy { get; set; }

        public string StatusId => Status switch
        {
            StoryAssetStatus.IndexedOnly => "indexed_only",
            StoryAssetStatus.Mapped => "mapped",
            StoryAssetStatus.RuntimeResolved => "runtime_resolved",
            StoryAssetStatus.PlaybackVerified => "playback_verified",
            StoryAssetStatus.Missing => "missing",
            StoryAssetStatus.Ambiguous => "ambiguous",
            StoryAssetStatus.Unsupported => "unsupported",
            _ => throw new ArgumentOutOfRangeException(nameof(Status))
        };

        public bool HasRuntimeReference => RuntimeKind switch
        {
            "animation_clip" => Asset is AnimationClip,
            "audio_clip" => Asset is AudioClip,
            "texture" => Asset is Texture2D || !string.IsNullOrEmpty(ResourcesPath),
            "sprite" => Asset is Sprite,
            "prefab" => !string.IsNullOrEmpty(ResourcesPath),
            "expression" => !string.IsNullOrEmpty(RuntimeKey) && !string.IsNullOrEmpty(ResourcesPath),
            "camera_inline" => !string.IsNullOrEmpty(RuntimeKey),
            _ => false
        };

        public T LoadAsset<T>() where T : Object =>
            string.IsNullOrEmpty(ResourcesPath) ? Asset as T : Resources.Load<T>(ResourcesPath);

        public bool CanLoadRuntimeReference() => HasRuntimeReference && (RuntimeKind switch
        {
            "prefab" or "expression" => LoadAsset<GameObject>() != null,
            "texture" => LoadAsset<Texture2D>() != null,
            _ => true
        });

        public bool IsPlaybackAvailable =>
            Status == StoryAssetStatus.PlaybackVerified && !string.IsNullOrWhiteSpace(VerifiedBy) ||
            Status == StoryAssetStatus.RuntimeResolved &&
                (Type is ("character" or "scene" or "background" or "body_motion" or "expression") ||
                 Type == "face_motion" && RuntimeKind == "animation_clip" && !string.IsNullOrWhiteSpace(VerifiedBy));
    }
}
