using UnityEngine;
using UnityEngine.Experimental.Rendering;
using UnityEngine.Rendering;
using UnityEngine.Rendering.RenderGraphModule;
using UnityEngine.Rendering.RenderGraphModule.Util;
using UnityEngine.Rendering.Universal;

namespace Campus.Story
{
    public sealed class StoryCaptionBackdropFeature : ScriptableRendererFeature
    {
        [SerializeField] Shader blurShader;
        Material blurMaterial;
        CapturePass capture;

        public override void Create()
        {
            CoreUtils.Destroy(blurMaterial);
            capture = null;
            if (blurShader == null || !blurShader.isSupported) return;
            blurMaterial = CoreUtils.CreateEngineMaterial(blurShader);
            capture = new CapturePass(blurMaterial);
        }

        public override void AddRenderPasses(ScriptableRenderer renderer, ref RenderingData renderingData)
        {
            if (capture != null && renderingData.cameraData.camera == StoryCaptionGlass.Camera)
                renderer.EnqueuePass(capture);
        }

        protected override void Dispose(bool disposing) => CoreUtils.Destroy(blurMaterial);

        sealed class CapturePass : ScriptableRenderPass
        {
            readonly Material material;

            internal CapturePass(Material material)
            {
                this.material = material;
                renderPassEvent = RenderPassEvent.AfterRenderingPostProcessing;
                requiresIntermediateTexture = true;
            }

            public override void RecordRenderGraph(RenderGraph graph, ContextContainer frameData)
            {
                var resources = frameData.Get<UniversalResourceData>();
                if (resources.isActiveTargetBackBuffer) return;

                var source = resources.activeColorTexture;
                var descriptor = source.GetDescriptor(graph);
                descriptor.name = "Story caption backdrop downsampled";
                descriptor.sizeMode = TextureSizeMode.Scale;
                descriptor.scale = new Vector2(.25f, .25f);
                descriptor.colorFormat = GraphicsFormat.R8G8B8A8_UNorm;
                descriptor.depthBufferBits = DepthBits.None;
                descriptor.msaaSamples = MSAASamples.None;
                descriptor.bindTextureMS = false;
                descriptor.useMipMap = false;
                descriptor.autoGenerateMips = false;
                descriptor.clearBuffer = false;
                descriptor.filterMode = FilterMode.Bilinear;
                descriptor.wrapMode = TextureWrapMode.Clamp;

                var downsampled = graph.CreateTexture(descriptor);
                descriptor.name = "Story caption backdrop horizontal";
                var horizontal = graph.CreateTexture(descriptor);
                descriptor.name = "Story caption backdrop";
                var backdrop = graph.CreateTexture(descriptor);
                graph.AddBlitPass(source, downsampled, Vector2.one, Vector2.zero, passName: "Downsample story backdrop");
                graph.AddBlitPass(new RenderGraphUtils.BlitMaterialParameters(downsampled, horizontal, material, 0),
                    "Blur story backdrop horizontally");
                using var builder = graph.AddBlitPass(
                    new RenderGraphUtils.BlitMaterialParameters(horizontal, backdrop, material, 1),
                    "Blur story backdrop vertically", returnBuilder: true);
                builder.SetGlobalTextureAfterPass(backdrop, StoryCaptionGlass.BackdropId);
            }
        }
    }
}
