using System;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed class CampusActorEyeHighlight : MonoBehaviour
    {
        static readonly int BaseMap = Shader.PropertyToID("_BaseMap");
        static readonly int ShaderType = Shader.PropertyToID("_ShaderType");

        SkinnedMeshRenderer face;
        (Material material, Vector2 offset)[] layers = Array.Empty<(Material, Vector2)>();
        (int index, float coefficient)[] shapes = Array.Empty<(int, float)>();
        float displacement;
        internal float Displacement => displacement;

        internal bool Initialize(SkinnedMeshRenderer surface, ShowcaseFaceDetailProfile.EyeHighlightShape[] source)
        {
            face = surface;
            // ShowcaseApp owns per-character material instances before loading facial details.
            layers = surface.sharedMaterials.Where(material => material != null &&
                material.HasProperty(ShaderType) && Mathf.RoundToInt(material.GetFloat(ShaderType)) == 5)
                .Distinct().Select(material => (material, material.GetTextureOffset(BaseMap))).ToArray();
            shapes = source.Select(shape => (surface.sharedMesh.GetBlendShapeIndex(shape.shapeName), shape.coefficient))
                .Where(shape => shape.Item1 >= 0).ToArray();
            return layers.Length > 0 && shapes.Length > 0;
        }

        internal void ApplyPose()
        {
            if (!isActiveAndEnabled) return;
            // Translate the iris highlight toward the narrowing opening, using the final eye pose.
            float shift = 0;
            foreach (var shape in shapes)
                shift += shape.coefficient * Mathf.Clamp01(face.GetBlendShapeWeight(shape.index) * .01f);
            SetDisplacement(shift);
        }

        internal void ResetPose() => SetDisplacement(0);

        void SetDisplacement(float value)
        {
            if (value == displacement) return;
            displacement = value;
            foreach (var layer in layers)
                if (layer.material != null)
                    layer.material.SetTextureOffset(BaseMap, layer.offset + new Vector2(0, value));
        }

        void OnDisable() => ResetPose();
    }
}
