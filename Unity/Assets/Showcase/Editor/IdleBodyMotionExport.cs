using System;
using System.IO;
using System.Linq;
using System.Text;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class IdleBodyMotionExport
    {
        const string ResourceFolder = "Assets/Resources/Showcase";
        const string Output = ResourceFolder + "/IdleBodyMotion.json";
        const float SampleRate = 15f;
        const float MinimumMovement = .025f;
        static readonly string[] TorsoBones =
        {
            "Spine", "Spine1", "Spine2", "Bip001 Spine", "Bip001 Spine1", "Bip001 Spine2"
        };

        [Serializable]
        sealed class Library
        {
            public int schema = 1;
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

        [MenuItem("Window/CampusShowcase/Export Idle Body Motion")]
        public static void Export()
        {
            var profiles = AssetDatabase.FindAssets("t:ShowcaseReactionProfile", new[] { ResourceFolder })
                .Select(AssetDatabase.GUIDToAssetPath)
                .Select(AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>)
                .Where(profile => profile.idleLoop && profile.idle != null && profile.idle.length > 0f)
                .ToDictionary(profile => profile.characterId, StringComparer.Ordinal);
            var library = new Library
            {
                profiles = profiles.OrderBy(pair => pair.Key, StringComparer.Ordinal)
                    .Select(pair => SampleProfile(pair.Value)).Where(profile => profile.bones.Length > 0).ToArray()
            };

            File.WriteAllText(Output, JsonUtility.ToJson(library) + "\n", new UTF8Encoding(false));
            AssetDatabase.ImportAsset(Output);
            Debug.Log($"IDLE_BODY_MOTION profiles={library.profiles.Length} bones={library.profiles.Sum(profile => profile.bones.Length)} resource={Output}");
        }

        static Profile SampleProfile(ShowcaseReactionProfile profile)
        {
            var clip = profile.idle;
            int intervals = Mathf.Max(2, Mathf.RoundToInt(clip.length * SampleRate));
            var paths = AnimationUtility.GetCurveBindings(clip)
                .Where(binding => binding.type == typeof(Transform) && binding.propertyName == "m_LocalRotation.w")
                .Where(binding => TorsoBones.Contains(Path.GetFileName(binding.path)))
                .Select(binding => binding.path).OrderBy(path => path, StringComparer.Ordinal);
            return new Profile
            {
                characterId = profile.characterId,
                durationSeconds = clip.length,
                bones = paths.Select(path => SampleBone(profile, path, intervals)).Where(bone => bone != null).ToArray()
            };
        }

        static Bone SampleBone(ShowcaseReactionProfile profile, string path, int intervals)
        {
            var clip = profile.idle;
            var curves = new[] { "x", "y", "z", "w" }.Select(axis => AnimationUtility.GetEditorCurve(clip,
                EditorCurveBinding.FloatCurve(path, typeof(Transform), "m_LocalRotation." + axis))).ToArray();
            if (curves.Any(curve => curve == null))
                throw new InvalidDataException($"Incomplete idle rotation on {profile.characterId}/{path}");

            Quaternion Rotation(float time) => new Quaternion(curves[0].Evaluate(time), curves[1].Evaluate(time),
                curves[2].Evaluate(time), curves[3].Evaluate(time)).normalized;

            Quaternion inverseStart = Quaternion.Inverse(Rotation(0f));
            Quaternion Delta(float time) => (inverseStart * Rotation(time)).normalized;
            var samples = new Quaternion[intervals + 1];
            samples[0] = Quaternion.identity;
            float peak = 0f;
            int peakIndex = 0;
            for (int frame = 1; frame <= intervals; frame++)
            {
                var sample = Delta(clip.length * frame / intervals);
                if (Quaternion.Dot(samples[frame - 1], sample) < 0f)
                    sample.Set(-sample.x, -sample.y, -sample.z, -sample.w);
                samples[frame] = sample;
                float angle = Angle(sample);
                if (angle > peak)
                {
                    peak = angle;
                    peakIndex = frame;
                }
            }
            if (peak < MinimumMovement) return null;

            float seam = Angle(samples[^1]);
            if (seam > .06f)
                throw new InvalidDataException($"Idle loop does not close for {profile.characterId}/{path}: {seam:F4} degrees");
            samples[^1] = Quaternion.identity;
            float interpolationError = 0f;
            for (int frame = 0; frame < intervals; frame++)
            {
                var exact = Delta(clip.length * (frame + .5f) / intervals);
                var interpolated = Quaternion.Slerp(samples[frame], samples[frame + 1], .5f);
                interpolationError = Mathf.Max(interpolationError, Angle(Quaternion.Inverse(exact) * interpolated));
            }
            string name = Path.GetFileName(path);
            Debug.Log($"IDLE_BODY_TRACK actor={profile.characterId} bone={name} clip={AssetDatabase.GetAssetPath(clip)} " +
                $"samples={samples.Length} duration={clip.length:F4} peakDegrees={peak:F4} " +
                $"peakTime={clip.length * peakIndex / intervals:F4} seamDegrees={seam:F5} errorDegrees={interpolationError:F5}");
            return new Bone { name = name, samples = samples };
        }

        static float Angle(Quaternion rotation) => 2f * Mathf.Atan2(
            new Vector3(rotation.x, rotation.y, rotation.z).magnitude, Mathf.Abs(rotation.w)) * Mathf.Rad2Deg;
    }
}
