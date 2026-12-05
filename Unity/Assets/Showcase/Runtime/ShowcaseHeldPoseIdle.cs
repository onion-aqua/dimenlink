using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    internal sealed class ShowcaseHeldPoseIdle
    {
        const string ResourcePath = "Showcase/IdleBodyMotion";

        [Serializable]
        sealed class Library
        {
            public int schema;
            public Profile[] profiles;
        }

        [Serializable]
        sealed class Profile
        {
            public string characterId;
            public float durationSeconds;
            public Bone[] bones;
        }

        [Serializable]
        sealed class Bone
        {
            public string name;
            public Quaternion[] samples;
        }

        sealed class Track
        {
            internal Transform bone;
            internal Quaternion[] samples;
            internal Quaternion poseRotation;
        }

        static Dictionary<string, Profile> profiles;
        readonly float duration;
        readonly Track[] tracks;
        bool applied;

        ShowcaseHeldPoseIdle(float duration, Track[] tracks)
        {
            this.duration = duration;
            this.tracks = tracks;
        }

        internal static ShowcaseHeldPoseIdle Create(GameObject model, ShowcaseReactionProfile profile)
        {
            if (profile?.idle == null || !profile.idleLoop) return null;

            profiles ??= LoadProfiles();
            if (!profiles.TryGetValue(profile.characterId, out var data) || data.durationSeconds <= 0f)
                return null;

            var transforms = model.GetComponentsInChildren<Transform>(true);
            var tracks = new List<Track>(data.bones.Length);
            foreach (var motion in data.bones)
            {
                var bone = Array.Find(transforms, candidate => candidate.name == motion.name);
                if (bone != null && motion.samples.Length >= 2)
                    tracks.Add(new Track { bone = bone, samples = motion.samples });
            }
            return tracks.Count == 0 ? null : new ShowcaseHeldPoseIdle(data.durationSeconds, tracks.ToArray());
        }

        static Dictionary<string, Profile> LoadProfiles()
        {
            var asset = Resources.Load<TextAsset>(ResourcePath);
            var data = asset != null ? JsonUtility.FromJson<Library>(asset.text) : null;
            return data?.schema == 1
                ? data.profiles.ToDictionary(profile => profile.characterId, StringComparer.Ordinal)
                : new Dictionary<string, Profile>(StringComparer.Ordinal);
        }

        internal void Restore()
        {
            if (!applied) return;
            foreach (var track in tracks)
                track.bone.localRotation = track.poseRotation;
            applied = false;
        }

        internal void Apply(double idleClipTime, float weight)
        {
            Restore();
            if (weight <= 0f) return;

            double phase = idleClipTime / duration;
            phase -= Math.Floor(phase);
            foreach (var track in tracks)
            {
                double index = phase * (track.samples.Length - 1);
                int previous = Math.Min((int)index, track.samples.Length - 2);
                var delta = Quaternion.Slerp(track.samples[previous], track.samples[previous + 1], (float)(index - previous));
                track.poseRotation = track.bone.localRotation;
                track.bone.localRotation = track.poseRotation * Quaternion.Slerp(Quaternion.identity, delta, weight);
            }
            applied = true;
        }
    }
}
