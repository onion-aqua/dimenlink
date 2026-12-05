using System.Collections.Generic;
using UnityEngine;

namespace Campus.Showcase
{
    // Track the evaluated pose in local space so bone lengths, root motion and finger animation stay authored.
    internal sealed class ShowcasePoseTracking
    {
        sealed class Bone
        {
            internal readonly Transform Transform;
            internal readonly float HalfLife, DegreesPerSecond;
            internal Quaternion Authored, FrameStart, Displayed;

            internal Bone(Transform transform, float halfLife, float degreesPerSecond)
            {
                Transform = transform;
                HalfLife = halfLife;
                DegreesPerSecond = degreesPerSecond;
            }
        }

        readonly List<Bone> bones = new();
        int sampledFrame = -1;
        bool initialized;

        internal ShowcasePoseTracking(GameObject model)
        {
            foreach (var transform in model.GetComponentsInChildren<Transform>(true))
                switch (transform.name)
                {
                    case "Head" or "Bip001 Head":
                        bones.Add(new Bone(transform, .085f, 175f));
                        break;
                    case "LeftForeArm" or "RightForeArm" or "Bip001 L Forearm" or "Bip001 R Forearm":
                        bones.Add(new Bone(transform, .048f, 280f));
                        break;
                    case "LeftHand" or "RightHand" or "Bip001 L Hand" or "Bip001 R Hand":
                        bones.Add(new Bone(transform, .065f, 320f));
                        break;
                }
        }

        internal void RestoreAuthored()
        {
            if (!initialized) return;
            foreach (var bone in bones)
                bone.Transform.localRotation = bone.Authored;
        }

        internal void Apply(int frame, float delta, bool smooth = true)
        {
            foreach (var bone in bones)
            {
                bone.Authored = bone.Transform.localRotation;
                if (!initialized || !smooth)
                    bone.FrameStart = bone.Authored;
                else if (sampledFrame != frame)
                    bone.FrameStart = bone.Displayed;
                bone.Displayed = Follow(bone.FrameStart, bone.Authored, delta, bone.HalfLife, bone.DegreesPerSecond);
                bone.Transform.localRotation = bone.Displayed;
            }
            sampledFrame = frame;
            initialized = true;
        }

        internal static Quaternion Follow(Quaternion source, Quaternion target, float delta, float halfLife, float maxRate)
        {
            float distance = Quaternion.Angle(source, target);
            if (distance < .05f) return target;
            delta = Mathf.Clamp(delta, 0f, .1f);
            float step = Mathf.Min(distance * Blend(delta, halfLife), maxRate * delta);
            return Quaternion.RotateTowards(source, target, step);
        }

        internal static float Blend(float delta, float halfLife) => 1f - Mathf.Pow(.5f, delta / halfLife);
    }
}
