using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class WardrobeEnvironment : MonoBehaviour
    {
        [SerializeField] Vector4 toonLightColor = Vector4.one;
        [SerializeField] Vector2 toonMainAngle = new(25f, 24f);
        [SerializeField] Vector4 toonShadeColor = new(.78867924f, .6300723f, .61755073f, 1f);
        [SerializeField] Vector2 toonRimAngle = new(0f, 20f);
        [SerializeField] Vector4 toonRimColor = new(1.2431241f, 1.2431241f, 1.2431241f, .55f);
        [SerializeField] Cubemap actorReflection;
        [SerializeField] Cubemap eyeReflection;
        [SerializeField] Color sky = new(.8f, .787328f, .7208f);
        [SerializeField] Color equator = new(.8f, .7909804f, .7764706f);
        [SerializeField] Color ground = new(.498f, .4769697f, .452184f);
        [SerializeField] Color shadow = new(.9339623f, .7969625f, .7092827f);

        AmbientMode formerAmbientMode;
        Color formerSky, formerEquator, formerGround, formerShadow;
        float formerAmbientIntensity, formerReflectionIntensity;
        bool formerFog, formerStageLight, formerShowcaseVolume;
        bool formerHdr, formerPostProcessing, initialized;
        Camera cameraView;
        UniversalAdditionalCameraData cameraData;
        LayerMask formerVolumeLayerMask;
        Volume showcaseVolume;
        Light stageLight;
        WardrobeEnvironment source;
        ShowcaseActorMaterials.Lighting? sceneActorLighting;

        internal void Initialize(Camera viewerCamera, Light showcaseLight, Volume defaultVolume)
        {
            if (initialized) return;
            var preset = source != null ? source : this;
            initialized = true;
            stageLight = showcaseLight;
            if (stageLight != null)
            {
                formerStageLight = stageLight.enabled;
                stageLight.enabled = false;
            }
            showcaseVolume = defaultVolume;
            if (showcaseVolume != null)
            {
                formerShowcaseVolume = showcaseVolume.enabled;
                showcaseVolume.enabled = false;
            }

            formerAmbientMode = RenderSettings.ambientMode;
            formerSky = RenderSettings.ambientSkyColor;
            formerEquator = RenderSettings.ambientEquatorColor;
            formerGround = RenderSettings.ambientGroundColor;
            formerShadow = RenderSettings.subtractiveShadowColor;
            formerAmbientIntensity = RenderSettings.ambientIntensity;
            formerReflectionIntensity = RenderSettings.reflectionIntensity;
            formerFog = RenderSettings.fog;
            RenderSettings.ambientMode = AmbientMode.Trilight;
            RenderSettings.ambientSkyColor = preset.sky;
            RenderSettings.ambientEquatorColor = preset.equator;
            RenderSettings.ambientGroundColor = preset.ground;
            RenderSettings.subtractiveShadowColor = preset.shadow;
            RenderSettings.ambientIntensity = 1f;
            RenderSettings.reflectionIntensity = 1f;
            RenderSettings.fog = false;

            cameraView = viewerCamera;
            cameraData = cameraView.GetUniversalAdditionalCameraData();
            formerHdr = cameraView.allowHDR;
            formerPostProcessing = cameraData.renderPostProcessing;
            formerVolumeLayerMask = cameraData.volumeLayerMask;
            cameraView.allowHDR = true;
            cameraData.renderPostProcessing = true;
            cameraData.volumeLayerMask |= 1 << gameObject.layer;
            GetComponent<WardrobePlanarReflections>()?.Initialize(viewerCamera);
        }

        internal WardrobeEnvironment CreateForCall(Transform actor, Camera viewerCamera, Light showcaseLight,
                                                   Volume defaultVolume)
        {
            var room = GetComponent<ShowcaseDressingRoom>();
            var roomVolume = GetComponent<Volume>();
            var root = new GameObject("Call Lighting") { layer = gameObject.layer };
            root.transform.SetParent(actor, false);

            var volume = root.AddComponent<Volume>();
            volume.isGlobal = roomVolume.isGlobal;
            volume.priority = roomVolume.priority;
            volume.weight = roomVolume.weight;
            volume.sharedProfile = roomVolume.sharedProfile;
            volume.enabled = roomVolume.enabled;

            // Place the wardrobe lights relative to the actor's feet and facing direction.
            var standPosition = room.StandPosition;
            var inverseFacing = Quaternion.Inverse(room.FacingCamera);
            foreach (var roomLight in GetComponentsInChildren<Light>())
            {
                var light = Instantiate(roomLight, root.transform, false);
                light.name = roomLight.name;
                light.transform.localPosition = inverseFacing * (roomLight.transform.position - standPosition);
                light.transform.localRotation = inverseFacing * roomLight.transform.rotation;
                light.transform.localScale = roomLight.transform.lossyScale;
            }

            var environment = root.AddComponent<WardrobeEnvironment>();
            environment.source = this;
            environment.Initialize(viewerCamera, showcaseLight, defaultVolume);
            return environment;
        }

        internal static WardrobeEnvironment CreateForScene(GameObject sceneRoot, ShowcaseActorMaterials.Lighting lighting)
        {
            var environment = sceneRoot.AddComponent<WardrobeEnvironment>();
            environment.SetSceneActorLighting(lighting);
            return environment;
        }

        internal void SetSceneActorLighting(ShowcaseActorMaterials.Lighting lighting) =>
            sceneActorLighting = lighting;

        internal void ApplyActorLighting(Material material) =>
            ShowcaseActorMaterials.ApplyLighting(material, sceneActorLighting ?? GetActorLighting());

        internal ShowcaseActorMaterials.Lighting GetActorLighting(bool includeReflections = true)
        {
            var preset = source != null ? source : this;
            return new ShowcaseActorMaterials.Lighting
            {
                MainColor = preset.toonLightColor,
                MainDirection = ShowcaseApp.Direction(preset.toonMainAngle.x, preset.toonMainAngle.y, 0f),
                MatCap = new Vector4(.3f, 1f, 1f, 0f),
                ShadeMultiply = preset.toonShadeColor,
                RimDirection = ShowcaseApp.Direction(preset.toonRimAngle.x, preset.toonRimAngle.y, 32f),
                RimColor = preset.toonRimColor,
                EyeHighlight = Vector4.one,
                ActorReflection = includeReflections ? preset.actorReflection : null,
                ActorReflectionColor = new Vector4(2.1185472f, 2.1185472f, 2.1185472f, 1f),
                EyeReflection = includeReflections ? preset.eyeReflection : null,
                EyeReflectionColor = Vector4.one
            };
        }

        static readonly int HeadRight = Shader.PropertyToID("_HeadRightWS");
        static readonly int HeadDirection = Shader.PropertyToID("_HeadDirection");
        static readonly int HeadUp = Shader.PropertyToID("_HeadUpDirection");

        internal static void ApplyHeadDirections(Material material, Transform face)
        {
            if (material == null || !material.HasProperty(HeadDirection)) return;
            material.SetVector(HeadRight, face.right);
            material.SetVector(HeadDirection, face.forward);
            material.SetVector(HeadUp, face.up);
        }

        void OnDestroy()
        {
            if (!initialized) return;
            if (stageLight != null) stageLight.enabled = formerStageLight;
            if (showcaseVolume != null) showcaseVolume.enabled = formerShowcaseVolume;
            RenderSettings.ambientMode = formerAmbientMode;
            RenderSettings.ambientSkyColor = formerSky;
            RenderSettings.ambientEquatorColor = formerEquator;
            RenderSettings.ambientGroundColor = formerGround;
            RenderSettings.subtractiveShadowColor = formerShadow;
            RenderSettings.ambientIntensity = formerAmbientIntensity;
            RenderSettings.reflectionIntensity = formerReflectionIntensity;
            RenderSettings.fog = formerFog;
            if (cameraView != null) cameraView.allowHDR = formerHdr;
            if (cameraData != null)
            {
                cameraData.renderPostProcessing = formerPostProcessing;
                cameraData.volumeLayerMask = formerVolumeLayerMask;
            }
        }
    }
}
