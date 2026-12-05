using System;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed class WardrobePerformance : ScriptableObject
    {
        public Outfit[] outfits;
        public Voice[] voices;
        public CharacterAct[] characterActs;
        public SceneAct[] sceneActs;
        public AudioClip cloth;

        [Serializable]
        public sealed class SceneAct
        {
            public string sourceId;
            public AnimationCurve x, z;
            public CameraTrack camera;

            public Vector3 Position(float time) => new(x.Evaluate(time), 0f, z.Evaluate(time));
        }

        [Serializable]
        public sealed class CameraTrack
        {
            public AnimationCurve x, y, z, qx, qy, qz, qw, fieldOfView;

            public Vector3 Position(float time) => new(x.Evaluate(time), y.Evaluate(time), z.Evaluate(time));

            public Quaternion Rotation(float time) =>
                new Quaternion(qx.Evaluate(time), qy.Evaluate(time), qz.Evaluate(time), qw.Evaluate(time)).normalized;
        }

        [Serializable]
        public sealed class Outfit
        {
            public string id;
            public AnimationClip idle, walk, changing, reveal;
            public Motion[] idlePoses, changes, reveals;
            public Motion characterChange, characterReveal;
        }

        [Serializable]
        public sealed class CharacterAct
        {
            public string characterId;
            public Motion changing, reveal;
        }

        [Serializable]
        public sealed class Motion
        {
            public string sourceId;
            public AnimationClip body;
        }

        [Serializable]
        public sealed class Voice
        {
            public string characterId, sourceId;
            public AudioClip clip;
        }
    }
}
