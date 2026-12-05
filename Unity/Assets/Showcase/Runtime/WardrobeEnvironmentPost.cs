using System;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Showcase
{
    [Serializable, VolumeComponentMenu("Campus/Wardrobe Environment Post")]
    public sealed class WardrobeEnvironmentPost : VolumeComponent
    {
        public MinFloatParameter bloomIntensity = new(0f, 0f);
        public MinFloatParameter bloomThreshold = new(1f, 0f);
        public ClampedIntParameter bloomDiffusion = new(6, 1, 10);
        public ColorParameter bloomTint = new(Color.white, true, false, true);
        public ClampedFloatParameter diffusion = new(0f, 0f, 1f);
        public ClampedFloatParameter contrastThreshold = new(.5f, .001f, .999f);
        public ClampedFloatParameter contrastPower = new(0f, 0f, 1f);
        public ClampedFloatParameter diffusionBlend = new(0f, 0f, 1f);
        public Vector4Parameter gt = new(new Vector4(.9f, 1f, 1f, .5f));
        public MinFloatParameter depthFogDensity = new(0f, 0f);
        public ClampedFloatParameter depthFogMaxAmount = new(0f, 0f, 1f);
        public ColorParameter depthFogColor = new(Color.gray, true, false, true);
        public BoolParameter depthFogApplySkybox = new(false);
        public Vector3Parameter sphereFogCenter = new(Vector3.zero);
        public MinFloatParameter sphereFogRadius = new(0f, 0f);
        public MinFloatParameter sphereFogDensity = new(0f, 0f);
        public ClampedFloatParameter sphereFogMaxAmount = new(0f, 0f, 1f);
        public ColorParameter sphereFogColor = new(Color.gray, true, false, true);

        internal bool HasFog =>
            depthFogDensity.value > 0f && depthFogMaxAmount.value > 0f ||
            sphereFogRadius.value > 0f && sphereFogDensity.value > 0f && sphereFogMaxAmount.value > 0f;
    }
}
