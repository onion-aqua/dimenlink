using UnityEngine;
using UnityEngine.Experimental.Rendering;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class WardrobePlanarReflections : MonoBehaviour
    {
        [System.Serializable]
        public struct PlaneDefinition
        {
            public int Receiver, ResolutionDivisor;
            public bool ActorOnly, EnvironmentOnly;
            public Vector3 Center, Normal, Size;
        }

        const int ActorLayer = 13;
        const int ActorMask = 1 << ActorLayer;
        const float ClipOffset = .005f;
        static readonly int Receiver = Shader.PropertyToID("_WardrobePlanarReceiver");
        static readonly int Ready = Shader.PropertyToID("_WardrobePlanarReady");
        static readonly int RoomToLocal = Shader.PropertyToID("_WardrobePlanarRoomToLocal");
        static readonly int Centers = Shader.PropertyToID("_WardrobePlanarCenters");
        static readonly int Extents = Shader.PropertyToID("_WardrobePlanarExtents");
        static readonly int[] Textures = {
            Shader.PropertyToID("_WardrobePlanarFloor"),
            Shader.PropertyToID("_WardrobePlanarMirror"),
            Shader.PropertyToID("_WardrobePlanarSide")
        };
        static readonly int[] ViewProjections = {
            Shader.PropertyToID("_WardrobePlanarFloorVP"),
            Shader.PropertyToID("_WardrobePlanarMirrorVP"),
            Shader.PropertyToID("_WardrobePlanarSideVP")
        };

        // Source planes 2341, 2343 and 2338, rotated into the room's imported coordinates.
        static readonly PlaneDefinition[] WardrobePlanes = {
            new() { Receiver = 1, ResolutionDivisor = 2, ActorOnly = true,
                Center = Vector3.zero, Normal = Vector3.up, Size = new Vector3(10.7f, .08f, 12.03f) },
            new() { Receiver = 2, ResolutionDivisor = 2,
                Center = new Vector3(.008f, 1.105f, 5.92f), Normal = Vector3.back, Size = new Vector3(4.81f, 2.2f, .08f) },
            new() { Receiver = 3, ResolutionDivisor = 2,
                Center = new Vector3(5.197f, 1.09f, -.421f), Normal = Vector3.left, Size = new Vector3(.08f, 1.2f, 3.35f) }
        };

        [SerializeField] PlaneDefinition[] scenePlanes;

        readonly RenderTexture[] targets = new RenderTexture[Textures.Length];
        readonly Vector4[] centers = new Vector4[Textures.Length];
        readonly Vector4[] extents = new Vector4[Textures.Length];
        readonly Plane[] frustum = new Plane[6];
        PlaneDefinition[] planes;
        MeshRenderer[] mirrorSurfaces;
        Camera viewer, reflection;

        public void Configure(PlaneDefinition[] planeDefinitions) => scenePlanes = planeDefinitions;

        public static int ReceiverForNode(string name)
        {
            if (name is "Geo_dressroom_floor0" or "Geo_dressroom_floor1" or "Geo_dressroom_floor2") return 1;
            if (name == "Geo_mirror") return 2;
            if (name is "Geo_dressroom_wall0" or "Geo_dressroom_wall1" ||
                (name != null && name.StartsWith("Geo_dressingroom0", System.StringComparison.Ordinal))) return 3;
            return 0;
        }

        internal static void SetActorLayer(GameObject actor, bool bystander = false)
        {
            foreach (var renderer in actor.GetComponentsInChildren<Renderer>(true))
            {
                renderer.gameObject.layer = ActorLayer;
                string part = renderer.name;
                if (part.StartsWith("Outline_", System.StringComparison.Ordinal)) part = part.Substring(8);
                renderer.renderingLayerMask = bystander ? 129u :
                    part.StartsWith("body_", System.StringComparison.Ordinal) ? 4356u :
                    part.StartsWith("face_", System.StringComparison.Ordinal) ? 8708u :
                    part.StartsWith("hair_", System.StringComparison.Ordinal) ? 17412u : 4u;
            }
        }

        internal void Initialize(Camera camera)
        {
            viewer = camera;
            if (reflection != null) return;
            bool imported = scenePlanes is { Length: > 0 };
            planes = imported ? scenePlanes : WardrobePlanes;
            foreach (var plane in planes)
            {
                int index = plane.Receiver - 1;
                centers[index] = plane.Center;
                extents[index] = plane.Size * .5f;
            }
            if (!imported)
            {
                // Keep the wardrobe's authored shading bounds for the floor and mirror.
                extents[0].y = .01f;
                extents[1].z = .05f;
            }
            mirrorSurfaces = System.Array.FindAll(GetComponentsInChildren<MeshRenderer>(), renderer =>
                renderer.sharedMaterial != null && renderer.sharedMaterial.HasProperty(Receiver) &&
                Mathf.Approximately(renderer.sharedMaterial.GetFloat(Receiver), 2f));
            reflection = new GameObject("Planar Reflection", typeof(Camera)).GetComponent<Camera>();
            reflection.transform.SetParent(transform, false);
            reflection.enabled = false;
            var cameraData = reflection.GetUniversalAdditionalCameraData();
            cameraData.renderPostProcessing = false;
            cameraData.renderShadows = false;
            cameraData.requiresColorOption = CameraOverrideOption.Off;
            cameraData.requiresDepthOption = CameraOverrideOption.Off;
            RenderPipelineManager.beginCameraRendering += DrawVisiblePlanes;
            if (imported)
                Debug.Log($"CAMPUS_PLANAR_REFLECTIONS scene={name} planes={planes.Length} mirrors={mirrorSurfaces.Length}");
        }

        void DrawVisiblePlanes(ScriptableRenderContext context, Camera camera)
        {
            if (camera != viewer || !isActiveAndEnabled) return;
            Shader.SetGlobalVector(Ready, Vector4.zero);
            Shader.SetGlobalMatrix(RoomToLocal, transform.worldToLocalMatrix);
            Shader.SetGlobalVectorArray(Centers, centers);
            Shader.SetGlobalVectorArray(Extents, extents);
            GeometryUtility.CalculateFrustumPlanes(camera, frustum);
            var active = Vector4.zero;
            bool invert = GL.invertCulling;
            try
            {
                foreach (var source in planes)
                {
                    int index = source.Receiver - 1;
                    var point = transform.TransformPoint(source.Center);
                    var normal = transform.TransformDirection(source.Normal);
                    if (Vector3.Dot(normal, camera.transform.position - point) <= ClipOffset ||
                        !GeometryUtility.TestPlanesAABB(frustum, WorldBounds(source.Center, source.Size))) continue;

                    var renderTarget = Target(index, camera, source.ResolutionDivisor);
                    reflection.CopyFrom(camera);
                    reflection.enabled = false;
                    reflection.targetTexture = renderTarget;
                    reflection.rect = new Rect(0, 0, 1, 1);
                    int visibleLayers = source.ActorOnly ? ActorMask : source.EnvironmentOnly ? ~ActorMask : ~0;
                    reflection.cullingMask = camera.cullingMask & visibleLayers;
                    reflection.useOcclusionCulling = false;
                    reflection.allowMSAA = false;
                    reflection.clearFlags = CameraClearFlags.SolidColor;
                    reflection.backgroundColor = Color.clear;

                    var mirror = ReflectionMatrix(point, normal);
                    reflection.transform.SetPositionAndRotation(mirror.MultiplyPoint(camera.transform.position),
                        Quaternion.LookRotation(mirror.MultiplyVector(camera.transform.forward),
                            mirror.MultiplyVector(camera.transform.up)));
                    var view = camera.worldToCameraMatrix * mirror;
                    reflection.worldToCameraMatrix = view;
                    reflection.projectionMatrix = camera.projectionMatrix;
                    var clipPoint = view.MultiplyPoint(point + normal * ClipOffset);
                    var clipNormal = view.MultiplyVector(normal);
                    var plane = new Vector4(clipNormal.x, clipNormal.y, clipNormal.z, -Vector3.Dot(clipPoint, clipNormal));
                    reflection.projectionMatrix = reflection.CalculateObliqueMatrix(plane);
                    reflection.ResetCullingMatrix();

                    GL.invertCulling = !invert;
                    if (index == 1)
                        foreach (var surface in mirrorSurfaces) surface.forceRenderingOff = true;
                    try
                    {
                        // The viewer callback runs before URP initializes the main camera data.
                        #pragma warning disable CS0618
                        UniversalRenderPipeline.RenderSingleCamera(context, reflection);
                        #pragma warning restore CS0618
                    }
                    finally
                    {
                        if (index == 1)
                            foreach (var surface in mirrorSurfaces) surface.forceRenderingOff = false;
                        GL.invertCulling = invert;
                    }

                    Shader.SetGlobalTexture(Textures[index], renderTarget);
                    Shader.SetGlobalMatrix(ViewProjections[index],
                        GL.GetGPUProjectionMatrix(reflection.projectionMatrix, true) * view);
                    active[index] = 1;
                }
            }
            finally
            {
                GL.invertCulling = invert;
                Shader.SetGlobalVector(Ready, active);
            }
        }

        Bounds WorldBounds(Vector3 center, Vector3 size)
        {
            var axisX = transform.TransformVector(Vector3.right * size.x);
            var axisY = transform.TransformVector(Vector3.up * size.y);
            var axisZ = transform.TransformVector(Vector3.forward * size.z);
            return new Bounds(transform.TransformPoint(center), Abs(axisX) + Abs(axisY) + Abs(axisZ));
            static Vector3 Abs(Vector3 value) => new(Mathf.Abs(value.x), Mathf.Abs(value.y), Mathf.Abs(value.z));
        }

        RenderTexture Target(int index, Camera camera, int resolutionDivisor)
        {
            int width = Mathf.Max(1, camera.pixelWidth / resolutionDivisor);
            int height = Mathf.Max(1, camera.pixelHeight / resolutionDivisor);
            var target = targets[index];
            if (target != null && target.width == width && target.height == height) return target;
            if (target != null) Destroy(target);
            var format = SystemInfo.GetGraphicsFormat(DefaultFormat.HDR);
            target = new RenderTexture(width, height, 24, format) {
                name = "Planar Reflection " + index,
                wrapMode = TextureWrapMode.Clamp,
                filterMode = FilterMode.Bilinear
            };
            targets[index] = target;
            return target;
        }

        static Matrix4x4 ReflectionMatrix(Vector3 point, Vector3 normal)
        {
            var result = Matrix4x4.identity;
            float offset = Vector3.Dot(point, normal);
            for (int row = 0; row < 3; row++)
            {
                for (int column = 0; column < 3; column++)
                    result[row, column] -= 2 * normal[row] * normal[column];
                result[row, 3] = 2 * offset * normal[row];
            }
            return result;
        }

        void OnDestroy()
        {
            RenderPipelineManager.beginCameraRendering -= DrawVisiblePlanes;
            Shader.SetGlobalVector(Ready, Vector4.zero);
            foreach (var target in targets)
                if (target != null) Destroy(target);
        }
    }
}
