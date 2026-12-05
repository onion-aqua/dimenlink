using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.RenderGraphModule;
using UnityEngine.Rendering.RenderGraphModule.Util;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase
{
    public sealed class WardrobePostFeature : ScriptableRendererFeature
    {
        [SerializeField] Shader shader;
        Material material;
        WardrobePass fog, bloom, diffusion, tonemap;

        enum Effect { DepthFog, Bloom, Diffusion, Tonemap }

        public override void Create()
        {
            CoreUtils.Destroy(material);
            if (shader == null) return;
            material = CoreUtils.CreateEngineMaterial(shader);
            fog = new WardrobePass(material, RenderPassEvent.BeforeRenderingPostProcessing, Effect.DepthFog);
            fog.ConfigureInput(ScriptableRenderPassInput.Depth);
            bloom = new WardrobePass(material, RenderPassEvent.BeforeRenderingPostProcessing, Effect.Bloom);
            diffusion = new WardrobePass(material, RenderPassEvent.BeforeRenderingPostProcessing, Effect.Diffusion);
            tonemap = new WardrobePass(material, RenderPassEvent.AfterRenderingPostProcessing, Effect.Tonemap);
        }

        public override void AddRenderPasses(ScriptableRenderer renderer, ref RenderingData renderingData)
        {
            if (material == null || !renderingData.cameraData.postProcessEnabled) return;
            var settings = VolumeManager.instance.stack.GetComponent<WardrobeEnvironmentPost>();
            if (settings == null || !settings.active) return;
            if (settings.HasFog) renderer.EnqueuePass(fog);
            if (settings.bloomIntensity.value > 0f) renderer.EnqueuePass(bloom);
            if (settings.diffusion.value > 0f && settings.diffusionBlend.value > 0f) renderer.EnqueuePass(diffusion);
            if (settings.gt.overrideState) renderer.EnqueuePass(tonemap);
        }

        protected override void Dispose(bool disposing) => CoreUtils.Destroy(material);

        sealed class WardrobePass : ScriptableRenderPass
        {
            static readonly int Params = Shader.PropertyToID("_WardrobePostParams");
            static readonly int OriginalColor = Shader.PropertyToID("_WardrobeOriginalColor");
            static readonly int FogDepth = Shader.PropertyToID("_WardrobeFogDepth");
            static readonly int FogColor = Shader.PropertyToID("_WardrobeFogColor");
            static readonly int SphereFogBounds = Shader.PropertyToID("_CampusSphereFogBounds");
            static readonly int SphereFogSettings = Shader.PropertyToID("_CampusSphereFogSettings");
            static readonly int SphereFogColor = Shader.PropertyToID("_CampusSphereFogColor");
            static readonly int BlitSource = Shader.PropertyToID("_BlitTexture");
            static readonly int ScaleBias = Shader.PropertyToID("_BlitScaleBias");
            static readonly int TexelSize = Shader.PropertyToID("_BlitTexture_TexelSize");
            readonly Material material;
            readonly Effect effect;
            readonly TextureHandle[] bloomPyramid = new TextureHandle[10];

            internal WardrobePass(Material material, RenderPassEvent injection, Effect effect)
            {
                this.material = material;
                this.effect = effect;
                renderPassEvent = injection;
                requiresIntermediateTexture = true;
            }

            public override void RecordRenderGraph(RenderGraph graph, ContextContainer frameData)
            {
                var resources = frameData.Get<UniversalResourceData>();
                if (resources.isActiveTargetBackBuffer) return;
                if (effect == Effect.DepthFog && !resources.cameraDepthTexture.IsValid()) return;
                var settings = VolumeManager.instance.stack.GetComponent<WardrobeEnvironmentPost>();
                var source = resources.activeColorTexture;
                var desc = source.GetDescriptor(graph);
                desc.depthBufferBits = DepthBits.None;
                desc.msaaSamples = MSAASamples.None;
                desc.bindTextureMS = false;
                desc.clearBuffer = false;
                desc.name = "Wardrobe environment color";
                var output = graph.CreateTexture(desc);

                if (effect == Effect.DepthFog)
                {
                    Draw(graph, "Campus scene fog", source, output, 5,
                        new Vector4(FogExtinction(settings.depthFogDensity.value), settings.depthFogMaxAmount.value,
                            settings.depthFogApplySkybox.value ? 1f : 0f, 0f),
                        depth: resources.cameraDepthTexture, fog: settings);
                }
                else if (effect == Effect.Bloom)
                {
                    var camera = frameData.Get<UniversalCameraData>().cameraTargetDescriptor;
                    DrawBloom(graph, source, output, desc, camera.width, camera.height, settings);
                }
                else if (effect == Effect.Tonemap)
                {
                    Draw(graph, "Wardrobe GT tonemapping", source, output, 4, settings.gt.value);
                }
                else
                {
                    desc.sizeMode = TextureSizeMode.Scale;
                    desc.scale = new Vector2(.5f, .5f);
                    desc.name = "Wardrobe diffusion prefilter";
                    var low = graph.CreateTexture(desc);
                    desc.name = "Wardrobe diffusion horizontal";
                    var horizontal = graph.CreateTexture(desc);
                    desc.name = "Wardrobe diffusion vertical";
                    var vertical = graph.CreateTexture(desc);

                    graph.AddBlitPass(new RenderGraphUtils.BlitMaterialParameters(source, low, material, 0),
                        "Wardrobe diffusion prefilter");
                    float radius = settings.diffusion.value;
                    Draw(graph, "Wardrobe diffusion horizontal", low, horizontal, 1, new Vector4(radius, 0, 0, 0));
                    Draw(graph, "Wardrobe diffusion vertical", horizontal, vertical, 2, new Vector4(radius, 0, 0, 0));
                    Draw(graph, "Wardrobe diffusion composite", vertical, output, 3,
                        new Vector4(settings.contrastThreshold.value, settings.contrastPower.value,
                            settings.diffusionBlend.value, 0), source);
                }
                resources.cameraColor = output;
            }

            void DrawBloom(RenderGraph graph, TextureHandle source, TextureHandle output, TextureDesc desc,
                           int width, int height, WardrobeEnvironmentPost settings)
            {
                // Logarithmic diffusion keeps the apparent radius stable across display resolutions.
                float radius = Mathf.Log(Mathf.Max(width, height), 2f) - 11f + settings.bloomDiffusion.value;
                int levels = Mathf.Clamp(Mathf.FloorToInt(radius), 1, bloomPyramid.Length);
                float spread = .5f + radius - Mathf.Floor(radius);
                float threshold = Mathf.GammaToLinearSpace(settings.bloomThreshold.value);
                desc.sizeMode = TextureSizeMode.Explicit;
                desc.filterMode = FilterMode.Bilinear;
                desc.name = "Scene bloom downsample";
                TextureHandle low = source;
                for (int i = 0; i < levels; i++)
                {
                    width = Mathf.Max(1, width / 2);
                    height = Mathf.Max(1, height / 2);
                    desc.width = width;
                    desc.height = height;
                    var level = graph.CreateTexture(desc);
                    Draw(graph, "Scene bloom downsample", low, level, i == 0 ? 6 : 0, new Vector4(threshold, 0f, 0f, 0f));
                    bloomPyramid[i] = low = level;
                    if (width == 1 && height == 1) { levels = i + 1; break; }
                }
                for (int i = levels - 2; i >= 0; i--)
                {
                    desc = bloomPyramid[i].GetDescriptor(graph);
                    desc.name = "Scene bloom upsample";
                    var level = graph.CreateTexture(desc);
                    Draw(graph, "Scene bloom upsample", low, level, 7, new Vector4(spread, 0, 0, 0), bloomPyramid[i]);
                    low = level;
                }
                float gain = Mathf.Pow(2f, settings.bloomIntensity.value / 10f) - 1f;
                Color tint = settings.bloomTint.value.linear * gain;
                Draw(graph, "Scene bloom composite", low, output, 8, new Vector4(spread, tint.r, tint.g, tint.b), source);
            }

            void Draw(RenderGraph graph, string label, TextureHandle source, TextureHandle destination, int shaderPass,
                      Vector4 parameters, TextureHandle original = default, TextureHandle depth = default,
                      WardrobeEnvironmentPost fog = null)
            {
                using var builder = graph.AddRasterRenderPass<PassData>(label, out var data);
                data.material = material;
                data.source = source;
                data.original = original;
                data.depth = depth;
                if (fog != null)
                {
                    var center = fog.sphereFogCenter.value;
                    bool linear = QualitySettings.activeColorSpace == ColorSpace.Linear;
                    data.fogColor = linear ? fog.depthFogColor.value.linear : fog.depthFogColor.value;
                    data.sphereFogBounds = new Vector4(center.x, center.y, center.z, fog.sphereFogRadius.value);
                    data.sphereFogSettings = new Vector4(FogExtinction(fog.sphereFogDensity.value), fog.sphereFogMaxAmount.value, 0f, 0f);
                    data.sphereFogColor = linear ? fog.sphereFogColor.value.linear : fog.sphereFogColor.value;
                }
                data.shaderPass = shaderPass;
                data.parameters = parameters;
                builder.UseTexture(source, AccessFlags.Read);
                if (original.IsValid()) builder.UseTexture(original, AccessFlags.Read);
                if (depth.IsValid()) builder.UseTexture(depth, AccessFlags.Read);
                builder.SetRenderAttachment(destination, 0, AccessFlags.WriteAll);
                builder.SetRenderFunc(static (PassData pass, RasterGraphContext context) =>
                {
                    var properties = context.renderGraphPool.GetTempMaterialPropertyBlock();
                    Texture sourceTexture = pass.source;
                    properties.SetTexture(BlitSource, sourceTexture);
                    properties.SetVector(TexelSize, new Vector4(1f / sourceTexture.width, 1f / sourceTexture.height,
                        sourceTexture.width, sourceTexture.height));
                    if (pass.original.IsValid()) properties.SetTexture(OriginalColor, pass.original);
                    if (pass.depth.IsValid())
                    {
                        properties.SetTexture(FogDepth, pass.depth);
                        properties.SetVector(FogColor, pass.fogColor);
                        properties.SetVector(SphereFogBounds, pass.sphereFogBounds);
                        properties.SetVector(SphereFogSettings, pass.sphereFogSettings);
                        properties.SetVector(SphereFogColor, pass.sphereFogColor);
                    }
                    properties.SetVector(ScaleBias, new Vector4(1, 1, 0, 0));
                    properties.SetVector(Params, pass.parameters);
                    context.cmd.DrawProcedural(Matrix4x4.identity, pass.material, pass.shaderPass,
                        MeshTopology.Triangles, 3, 1, properties);
                });
            }

            static float FogExtinction(float density)
            {
                // VL.Rendering.FogUtility packs both blended volume densities to the fourth power.
                float squared = density * density;
                return squared * squared;
            }

            sealed class PassData
            {
                internal Material material;
                internal TextureHandle source, original, depth;
                internal int shaderPass;
                internal Vector4 parameters;
                internal Vector4 sphereFogBounds, sphereFogSettings;
                internal Color fogColor, sphereFogColor;
            }
        }
    }
}
