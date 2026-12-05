using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    [CreateAssetMenu(menuName="Campus/Character Reactions")]
    public sealed class ShowcaseReactionProfile : ScriptableObject
    {
        public string characterId;
        public AnimationClip idle;
        public string idleSourceId;
        public string idleSourceKind;
        public bool idleLoop=true;
        [Min(0)] public float idlePlaybackSpeed=1f;
        public Reaction[] reactions=Array.Empty<Reaction>();
        public Reaction[] videoCallReactions=Array.Empty<Reaction>();
        public IEnumerable<Reaction> CallReactions => reactions.Concat(videoCallReactions).Where(reaction => reaction?.CanPlayInCall == true);
        public AudioClip[] voices=Array.Empty<AudioClip>();
        public string[] voiceSourceIds=Array.Empty<string>();
        public string voiceCategory;
        public string mouthOpenShape;
        public DialogueTap[] dialogueTaps = Array.Empty<DialogueTap>();

        [Serializable] public sealed class DialogueTap
        {
            public string response;
            public string motionId;
            public AnimationClip body, face;
            public AudioClip voice;
        }

        [Serializable] public sealed class Reaction
        {
            public string sourceMotionId;
            public bool sharedOriginalMotion;
            public string displayName;
            public string category;
            [TextArea] public string description;
            public bool isGenerated;
            public AnimationClip clip;

            public bool CanPlayInCall => !isGenerated && clip != null && clip.length > 0 &&
                !string.IsNullOrEmpty(sourceMotionId);
        }
    }
}
