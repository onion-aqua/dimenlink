using System.Collections.Generic;
using Newtonsoft.Json.Linq;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase
{
    [DisallowMultipleComponent]
    public sealed class ClassroomEnvironment : MonoBehaviour
    {
        [SerializeField] TextAsset settings;
        [SerializeField] Cubemap roomReflection, actorReflection, eyeReflection, skyReflection;
        [SerializeField] Material skybox;

        Camera viewer;
        UniversalAdditionalCameraData cameraData;
        Volume stageVolume;
        Light stageLight;
        readonly List<VolumeProfile> ownedPost = new();
        readonly List<(BoxCollider bounds, float priority, ShowcaseActorMaterials.Lighting lighting)> localActorLighting = new();
        readonly List<(BoxCollider bounds, float priority, Vector4 multiplier)> localLightmaps = new();
        readonly List<MeshRenderer> lightmappedSurfaces = new();
        MaterialPropertyBlock lightmapProperties;
        int activeLightmap = -1;
        ShowcaseActorMaterials.Lighting sceneLighting;
        WardrobeEnvironment actorEnvironment;
        int activeActorVolume = -1;
        bool freeCamera;
        bool formerStageLight, formerStageVolume, formerHdr, formerPost;
        CameraClearFlags formerClearFlags;
        float formerFarClip;
        LayerMask formerVolumeMask;
        RenderState previous;
        Light sceneSun;

        internal bool HasActorShadows => sceneSun != null && sceneSun.shadows != LightShadows.None;

        public void Configure(TextAsset source, Cubemap reflection, Cubemap actor, Cubemap eyes, Cubemap sky,
                              Material sceneSkybox)
        {
            settings = source;
            roomReflection = reflection;
            actorReflection = actor;
            eyeReflection = eyes;
            skyReflection = sky;
            skybox = sceneSkybox;
        }

        internal WardrobeEnvironment Initialize(Camera camera, Light light, Volume defaultVolume,
                                                  WardrobeEnvironment wardrobePreset, bool freeCamera = false)
        {
            this.freeCamera = freeCamera;
            var source = settings != null ? JObject.Parse(settings.text) : new JObject();
            viewer = camera;
            cameraData = camera.GetUniversalAdditionalCameraData();
            stageLight = light;
            stageVolume = defaultVolume;
            if (stageLight != null)
            {
                formerStageLight = stageLight.enabled;
                stageLight.enabled = false;
            }
            if (stageVolume != null)
            {
                formerStageVolume = stageVolume.enabled;
                stageVolume.enabled = false;
            }
            formerHdr = viewer.allowHDR;
            formerPost = cameraData.renderPostProcessing;
            formerClearFlags = viewer.clearFlags;
            formerFarClip = viewer.farClipPlane;
            formerVolumeMask = cameraData.volumeLayerMask;
            var post = (JObject)source["post"];
            var localVolumes = (JArray)source["localVolumes"];
            viewer.allowHDR = true;
            var bounds = new Bounds(transform.position, Vector3.zero);
            var clouds = transform.Find("Scene Clouds");
            foreach (var surface in GetComponentsInChildren<MeshRenderer>())
                if (clouds == null || !surface.transform.IsChildOf(clouds)) bounds.Encapsulate(surface.bounds);
            viewer.farClipPlane = Mathf.Max(formerFarClip, bounds.size.magnitude);
            cameraData.renderPostProcessing = post?.HasValues == true || localVolumes?.Count > 0;
            cameraData.volumeLayerMask |= 1 << gameObject.layer;

            previous = new RenderState();
            if (skybox != null)
            {
                RenderSettings.skybox = skybox;
                viewer.clearFlags = CameraClearFlags.Skybox;
            }
            int ambientCoefficients = ApplyRenderSettings((JObject)source["renderSettings"]);
            if (cameraData.renderPostProcessing)
            {
                var volume = gameObject.AddComponent<Volume>();
                volume.isGlobal = true;
                volume.priority = 10f;
                volume.sharedProfile = CreatePost(post ?? new JObject(), global: true);
                ownedPost.Add(volume.sharedProfile);
            }
            CreateProbe((JObject)source["probe"]);
            int lights = AddSceneLights((JArray)source["lights"]);
            RenderSettings.sun = sceneSun;
            GetComponent<WardrobePlanarReflections>()?.Initialize(viewer);
            sceneLighting = wardrobePreset.GetActorLighting(includeReflections: false);
            ApplyActorSettings((JObject)source["toon"], ref sceneLighting);
            actorEnvironment = WardrobeEnvironment.CreateForScene(gameObject, sceneLighting);
            AddLocalVolumes(localVolumes, post?["VLLightmapVolume"]);
            if (localLightmaps.Count > 0)
            {
                lightmapProperties = new MaterialPropertyBlock();
                foreach (var surface in GetComponentsInChildren<MeshRenderer>())
                    if (surface.sharedMaterial != null && surface.sharedMaterial.HasProperty("_CampusBakedAtlas") &&
                        surface.sharedMaterial.GetFloat("_CampusBakedAtlas") > 0f) lightmappedSurfaces.Add(surface);
                RefreshLocalLightmap();
            }
            string tag = name.StartsWith("Classroom", System.StringComparison.Ordinal)
                ? "CLASSROOM_RENDER_PROFILE" : "CAMPUS_RENDER_PROFILE";
            Debug.Log($"{tag} {name} post={cameraData.renderPostProcessing} " +
                      $"roomProbe={roomReflection != null} skyProbe={skyReflection != null} skybox={skybox != null} " +
                      $"actorProbe={actorReflection != null} eyeProbe={eyeReflection != null} " +
                      $"lights={lights} sunShadows={HasActorShadows} ambientSH={ambientCoefficients} " +
                      $"sphereFog={(float?)post?["SphereFog"]?["density"] > 0f} " +
                      $"localPost={ownedPost.Count - (cameraData.renderPostProcessing ? 1 : 0)}");
            return actorEnvironment;
        }

        void AddLocalVolumes(JArray sources, JToken globalLightmap)
        {
            if (sources == null) return;
            foreach (var source in sources)
            {
                if ((bool?)source["enabled"] != true || source["collider"] is not JObject shape ||
                    source["components"] is not JObject components) continue;

                var child = Place(source, "Local lighting");
                child.layer = gameObject.layer;
                var box = child.AddComponent<BoxCollider>();
                box.isTrigger = true;
                box.center = ReadVector(shape["center"]);
                box.size = ReadVector(shape["size"]);
                float priority = (float)source["priority"];
                if (components["VLLightmapVolume"] is JObject lightmap)
                {
                    Color globalColor = ReadColor(globalLightmap?["color"], Color.white);
                    float globalIntensity = (float?)globalLightmap?["intensity"] ?? 1f;
                    Color local = ReadColor(lightmap["color"], globalColor) * ((float?)lightmap["intensity"] ?? globalIntensity);
                    Color baseline = globalColor * globalIntensity;
                    localLightmaps.Add((box, priority, new Vector4(local.r / baseline.r, local.g / baseline.g,
                        local.b / baseline.b, 1f)));
                }

                if (components["VLActorParameter"] is JObject actor)
                {
                    var lighting = sceneLighting;
                    ApplyActorSettings(actor, ref lighting);
                    localActorLighting.Add((box, priority, lighting));
                }

                var profile = CreatePost(components, global: false);
                if (profile.components.Count == 0)
                {
                    Destroy(profile);
                    continue;
                }
                var volume = child.AddComponent<Volume>();
                volume.isGlobal = false;
                volume.priority = 10f + priority;
                volume.weight = (float)source["weight"];
                volume.blendDistance = (float)source["blendDistance"];
                volume.sharedProfile = profile;
                ownedPost.Add(profile);
            }
        }

        internal bool RefreshActorLighting()
        {
            var trigger = cameraData.volumeTrigger != null ? cameraData.volumeTrigger : viewer.transform;
            int selected = FindActorLightingVolume(trigger.position);
            if (selected == activeActorVolume) return false;
            activeActorVolume = selected;
            actorEnvironment.SetSceneActorLighting(ActorLightingForVolume(selected));
            return true;
        }

        void LateUpdate()
        {
            if (localLightmaps.Count > 0 && previous != null) RefreshLocalLightmap();
        }

        void RefreshLocalLightmap()
        {
            var trigger = cameraData.volumeTrigger != null ? cameraData.volumeTrigger : viewer.transform;
            int selected = -1;
            float priority = float.NegativeInfinity;
            for (int i = 0; i < localLightmaps.Count; i++)
            {
                var (bounds, zonePriority, _) = localLightmaps[i];
                if (zonePriority < priority || !new Bounds(bounds.center, bounds.size).Contains(
                    bounds.transform.InverseTransformPoint(trigger.position))) continue;
                selected = i;
                priority = zonePriority;
            }
            if (activeLightmap == selected) return;
            activeLightmap = selected;
            var multiplier = selected >= 0 ? localLightmaps[selected].multiplier : Vector4.one;
            foreach (var surface in lightmappedSurfaces)
            {
                surface.GetPropertyBlock(lightmapProperties);
                lightmapProperties.SetVector("_CampusLocalLightmap", multiplier);
                surface.SetPropertyBlock(lightmapProperties);
            }
        }

        internal int FindActorLightingVolume(Vector3 position)
        {
            int selected = -1;
            float priority = float.NegativeInfinity;
            for (int index = 0; index < localActorLighting.Count; index++)
            {
                var local = localActorLighting[index];
                if (local.priority < priority) continue;
                var point = local.bounds.transform.InverseTransformPoint(position);
                if (!new Bounds(local.bounds.center, local.bounds.size).Contains(point)) continue;
                selected = index;
                priority = local.priority;
            }
            return selected;
        }

        internal ShowcaseActorMaterials.Lighting ActorLightingForVolume(int index) =>
            index >= 0 ? localActorLighting[index].lighting : sceneLighting;

        int ApplyRenderSettings(JObject source)
        {
            RenderSettings.ambientMode = (AmbientMode)((int?)source?["m_AmbientMode"] ?? (int)RenderSettings.ambientMode);
            RenderSettings.ambientSkyColor = ReadColor(source?["m_AmbientSkyColor"], RenderSettings.ambientSkyColor);
            RenderSettings.ambientEquatorColor = ReadColor(source?["m_AmbientEquatorColor"], RenderSettings.ambientEquatorColor);
            RenderSettings.ambientGroundColor = ReadColor(source?["m_AmbientGroundColor"], RenderSettings.ambientGroundColor);
            RenderSettings.ambientIntensity = (float?)source?["m_AmbientIntensity"] ?? RenderSettings.ambientIntensity;
            RenderSettings.subtractiveShadowColor = ReadColor(source?["m_SubtractiveShadowColor"], RenderSettings.subtractiveShadowColor);
            RenderSettings.reflectionIntensity = (float?)source?["m_ReflectionIntensity"] ?? RenderSettings.reflectionIntensity;
            RenderSettings.reflectionBounces = (int?)source?["m_ReflectionBounces"] ?? RenderSettings.reflectionBounces;
            RenderSettings.defaultReflectionResolution = (int?)source?["m_DefaultReflectionResolution"] ?? RenderSettings.defaultReflectionResolution;
            if (skyReflection != null)
            {
                RenderSettings.defaultReflectionMode = DefaultReflectionMode.Custom;
                RenderSettings.customReflectionTexture = skyReflection;
            }
            RenderSettings.fog = (bool?)source?["m_Fog"] ?? RenderSettings.fog;
            RenderSettings.fogColor = ReadColor(source?["m_FogColor"], RenderSettings.fogColor);
            RenderSettings.fogMode = (FogMode)((int?)source?["m_FogMode"] ?? (int)RenderSettings.fogMode);
            RenderSettings.fogDensity = (float?)source?["m_FogDensity"] ?? RenderSettings.fogDensity;
            RenderSettings.fogStartDistance = (float?)source?["m_LinearFogStart"] ?? RenderSettings.fogStartDistance;
            RenderSettings.fogEndDistance = (float?)source?["m_LinearFogEnd"] ?? RenderSettings.fogEndDistance;
            int coefficients = 0;
            if (source?["m_AmbientProbe"] is JObject probe)
            {
                var harmonics = RenderSettings.ambientProbe;
                for (int channel = 0; channel < 3; channel++)
                    for (int coefficient = 0; coefficient < 9; coefficient++)
                    {
                        int index = channel * 9 + coefficient;
                        if ((float?)probe[$"sh[{index,2}]"] is not float value) continue;
                        // The imported scene faces 180 degrees around Y. Rotate the odd X/Z terms with it.
                        harmonics[channel, coefficient] = coefficient is 2 or 3 or 4 or 5 ? -value : value;
                        coefficients++;
                    }
                RenderSettings.ambientProbe = harmonics;
            }
            return coefficients;
        }

        void CreateProbe(JObject source)
        {
            if (roomReflection == null) return;
            var probe = Place(source, "Room reflection").AddComponent<ReflectionProbe>();
            probe.mode = ReflectionProbeMode.Custom;
            probe.customBakedTexture = roomReflection;
            probe.center = ReadVector(source?["m_BoxOffset"], probe.center);
            probe.size = ReadVector(source?["m_BoxSize"], probe.size);
            probe.boxProjection = (bool?)source?["m_BoxProjection"] ?? probe.boxProjection;
            probe.intensity = (float?)source?["m_IntensityMultiplier"] ?? probe.intensity;
            probe.blendDistance = (float?)source?["m_BlendDistance"] ?? probe.blendDistance;
            probe.importance = (int?)source?["m_Importance"] ?? probe.importance;
            probe.resolution = (int?)source?["m_Resolution"] ?? probe.resolution;
            probe.hdr = (bool?)source?["m_HDR"] ?? probe.hdr;
            probe.nearClipPlane = (float?)source?["m_NearClip"] ?? probe.nearClipPlane;
            probe.farClipPlane = (float?)source?["m_FarClip"] ?? probe.farClipPlane;
            probe.shadowDistance = (float?)source?["m_ShadowDistance"] ?? probe.shadowDistance;
            probe.enabled = (bool?)source?["enabled"] ?? probe.enabled;
        }

        int AddSceneLights(JArray lights)
        {
            if (lights == null) return 0;
            int count = 0;
            foreach (var source in lights)
            {
                // The surface textures carry the baked lighting. Mixed lights still cast on moving actors.
                if ((bool?)source["enabled"] == false ||
                    (LightmapBakeType)((int?)source["lightmapping"] ?? (int)LightmapBakeType.Realtime) == LightmapBakeType.Baked)
                    continue;
                var light = Place(source, "Scene light").AddComponent<Light>();
                light.type = (LightType)((int?)source["type"] ?? (int)light.type);
                light.color = ReadColor(source["color"], light.color);
                light.intensity = (float?)source["intensity"] ?? light.intensity;
                light.range = (float?)source["range"] ?? light.range;
                light.spotAngle = (float?)source["spotAngle"] ?? light.spotAngle;
                light.innerSpotAngle = (float?)source["innerSpotAngle"] ?? light.innerSpotAngle;
                light.useColorTemperature = (bool?)source["useColorTemperature"] ?? light.useColorTemperature;
                light.colorTemperature = (float?)source["colorTemperature"] ?? light.colorTemperature;
                light.renderingLayerMask = (int?)source["renderingLayerMask"] ?? light.renderingLayerMask;
                light.shadows = (LightShadows)((int?)source["shadows"] ?? (int)light.shadows);
                light.shadowStrength = (float?)source["shadowStrength"] ?? light.shadowStrength;
                if ((bool?)source["sun"] == true && light.type == LightType.Directional) sceneSun = light;
                count++;
            }
            return count;
        }

        GameObject Place(JToken source, string defaultName)
        {
            var child = new GameObject((string)source?["name"] ?? defaultName);
            var rotation = source?["rotation"];
            child.transform.SetParent(transform, false);
            child.transform.SetLocalPositionAndRotation(ReadVector(source?["position"]),
                rotation != null ? new Quaternion((float)rotation["x"], (float)rotation["y"],
                    (float)rotation["z"], (float)rotation["w"]) : Quaternion.identity);
            return child;
        }

        void ApplyActorSettings(JObject source, ref ShowcaseActorMaterials.Lighting lighting)
        {
            lighting.MainColor = ReadColor(source?["lightColor"], lighting.MainColor);
            lighting.ShadeMultiply = ReadColor(source?["shadeColorMultiply"], lighting.ShadeMultiply);
            lighting.ShadeAdditive = ReadColor(source?["shadeColorAdditive"], lighting.ShadeAdditive);
            lighting.MainDirection = Direction(source?["mainLightAngle"], lighting.MainDirection,
                (float?)source?["mainLightSpace"]);
            lighting.MatCap.x = (float?)source?["matCapOffset"] ?? lighting.MatCap.x;
            lighting.MatCap.y = (float?)source?["matCapSmoothScale"] ?? lighting.MatCap.y;
            lighting.MatCap.z = (float?)source?["shadeApplyRatio"] ?? lighting.MatCap.z;
            lighting.RimDirection = Direction(source?["rimAngle"], lighting.RimDirection, (float?)source?["rimPower"]);
            float rimRatio = (float?)source?["rimBaseColorRatio"] ?? lighting.RimColor.w;
            lighting.RimColor = ReadColor(source?["rimColor"], lighting.RimColor);
            lighting.RimColor.w = rimRatio;
            lighting.EyeHighlight = ReadColor(source?["eyeHighlightColor"], lighting.EyeHighlight);
            lighting.IndirectScale = (float?)source?["giScale"] ?? lighting.IndirectScale;
            if ((float?)source?["skinSaturation"] is float saturation) lighting.SkinSaturation = 1f + saturation;
            lighting.ActorReflection = actorReflection;
            lighting.ActorReflectionColor = ReadColor(source?["reflectionColor"], lighting.ActorReflectionColor);
            lighting.EyeReflection = eyeReflection;
            lighting.EyeReflectionColor = ReadColor(source?["eyeReflectionColor"], lighting.EyeReflectionColor);
        }

        VolumeProfile CreatePost(JObject source, bool global)
        {
            var profile = ScriptableObject.CreateInstance<VolumeProfile>();
            if (source["ColorAdjustments"] is JObject colors)
            {
                var grading = profile.Add<ColorAdjustments>();
                if ((float?)colors["postExposure"] is float exposure) grading.postExposure.Override(exposure);
                if ((float?)colors["contrast"] is float contrast) grading.contrast.Override(contrast);
                if ((float?)colors["hueShift"] is float hueShift) grading.hueShift.Override(hueShift);
                if ((float?)colors["saturation"] is float saturation) grading.saturation.Override(saturation);
                if (colors["colorFilter"] is JObject colorFilter) grading.colorFilter.Override(ReadColor(colorFilter, Color.white));
            }
            if ((float?)source["ChromaticAberration"]?["intensity"] is float aberration)
                profile.Add<ChromaticAberration>().intensity.Override(aberration);
            if (source["ShadowsMidtonesHighlights"] is JObject tonalRange)
            {
                var grading = profile.Add<ShadowsMidtonesHighlights>();
                OverrideVector(grading.shadows, tonalRange["shadows"]);
                OverrideVector(grading.midtones, tonalRange["midtones"]);
                OverrideVector(grading.highlights, tonalRange["highlights"]);
                OverrideFloat(grading.shadowsStart, tonalRange["shadowsStart"]);
                OverrideFloat(grading.shadowsEnd, tonalRange["shadowsEnd"]);
                OverrideFloat(grading.highlightsStart, tonalRange["highlightsStart"]);
                OverrideFloat(grading.highlightsEnd, tonalRange["highlightsEnd"]);
            }
            if (source["LiftGammaGain"] is JObject liftGammaGain)
            {
                var grading = profile.Add<LiftGammaGain>();
                OverrideVector(grading.lift, liftGammaGain["lift"]);
                OverrideVector(grading.gamma, liftGammaGain["gamma"]);
                OverrideVector(grading.gain, liftGammaGain["gain"]);
            }
            if (source["WhiteBalance"] is JObject whiteBalance)
            {
                var grading = profile.Add<WhiteBalance>();
                OverrideFloat(grading.temperature, whiteBalance["temperature"]);
                OverrideFloat(grading.tint, whiteBalance["tint"]);
            }
            if (source["Vignette"] is JObject vignetteSource)
            {
                var vignette = profile.Add<Vignette>();
                vignette.color.Override(ReadColor(vignetteSource["color"], vignette.color.value));
                if (vignetteSource["center"] is JObject center)
                    vignette.center.Override((Vector2)ReadVector(center));
                OverrideFloat(vignette.intensity, vignetteSource["intensity"]);
                OverrideFloat(vignette.smoothness, vignetteSource["smoothness"]);
                if ((bool?)vignetteSource["rounded"] is bool rounded) vignette.rounded.Override(rounded);
            }
            if ((float?)source["VLMotionBlur"]?["shutterAngle"] is float shutterAngle && shutterAngle > 0f)
                profile.Add<MotionBlur>().intensity.Override(shutterAngle / 360f);
            // The extracted focal distance belongs to the original fixed camera.
            if (!freeCamera && source["VLDOF"] is JObject focus && (bool?)focus["useFNumber"] == true)
            {
                var depthOfField = profile.Add<DepthOfField>();
                depthOfField.mode.Override(DepthOfFieldMode.Bokeh);
                OverrideFloat(depthOfField.focusDistance, focus["focalPoint"]);
                OverrideFloat(depthOfField.aperture, focus["fNumber"]);
                if ((int?)focus["bladeCount"] is int blades) depthOfField.bladeCount.Override(blades);
                OverrideFloat(depthOfField.bladeCurvature, focus["bladeCurvature"]);
                OverrideFloat(depthOfField.bladeRotation, focus["bladeRotation"]);
            }
            if (global) profile.Add<Tonemapping>().mode.Override(TonemappingMode.None);

            var diffusion = source["VLDiffusion"];
            var gt = source["VLTonemapping"];
            var bloom = source["VLBloom"];
            var fog = source["DepthFog"] as JObject;
            var sphereFog = source["SphereFog"] as JObject;
            if (diffusion != null || gt != null || fog != null || sphereFog != null || bloom != null)
            {
                var effects = profile.Add<WardrobeEnvironmentPost>();
                if (bloom != null)
                {
                    OverrideFloat(effects.bloomIntensity, bloom["intensity"]);
                    OverrideFloat(effects.bloomThreshold, bloom["threshold"]);
                    if ((int?)bloom["diffusion"] is int iterations) effects.bloomDiffusion.Override(iterations);
                    if (bloom["color"] != null) effects.bloomTint.Override(ReadColor(bloom["color"], Color.white));
                }
                if (fog != null)
                {
                    effects.depthFogDensity.Override((float?)fog["density"] ?? 0f);
                    effects.depthFogMaxAmount.Override((float?)fog["maxAmount"] ?? 0f);
                    effects.depthFogColor.Override(ReadColor(fog["color"], effects.depthFogColor.value));
                    effects.depthFogApplySkybox.Override((bool?)fog["applySkybox"] ?? false);
                }
                if (sphereFog != null)
                {
                    var sourceCenter = ReadVector(sphereFog["position"]);
                    // Volume parameter coordinates are exported in the original scene's axes.
                    effects.sphereFogCenter.Override(transform.TransformPoint(new Vector3(-sourceCenter.x,
                        sourceCenter.y, -sourceCenter.z)));
                    OverrideFloat(effects.sphereFogRadius, sphereFog["radius"]);
                    OverrideFloat(effects.sphereFogDensity, sphereFog["density"]);
                    OverrideFloat(effects.sphereFogMaxAmount, sphereFog["maxAmount"]);
                    effects.sphereFogColor.Override(ReadColor(sphereFog["color"], effects.sphereFogColor.value));
                }
                if (diffusion != null)
                {
                    effects.diffusion.Override((float?)diffusion["diffusion"] ?? effects.diffusion.value);
                    effects.contrastThreshold.Override((float?)diffusion["contrastThreshold"] ?? effects.contrastThreshold.value);
                    effects.contrastPower.Override((float?)diffusion["contrastPower"] ?? effects.contrastPower.value);
                    OverrideFloat(effects.diffusionBlend, diffusion["blend"]);
                }
                if ((int?)gt?["mode"] == 5)
                {
                    var fallback = effects.gt.value;
                    effects.gt.Override(new Vector4(
                        (float?)gt["gtLinearSectionStart"] ?? fallback.x, (float?)gt["gtContrast"] ?? fallback.y,
                        (float?)gt["gtBlackBrightness"] ?? fallback.z, (float?)gt["gtLinearSelectionLength"] ?? fallback.w));
                }
            }
            return profile;
        }

        static void OverrideFloat(VolumeParameter<float> parameter, JToken value)
        {
            if ((float?)value is float number) parameter.Override(number);
        }

        static void OverrideVector(Vector4Parameter parameter, JToken value)
        {
            if (value != null)
                parameter.Override(new Vector4((float)value["x"], (float)value["y"], (float)value["z"], (float)value["w"]));
        }

        static Color ReadColor(JToken value, Color fallback) =>
            new((float?)value?["r"] ?? fallback.r, (float?)value?["g"] ?? fallback.g,
                (float?)value?["b"] ?? fallback.b, (float?)value?["a"] ?? fallback.a);

        static Vector3 ReadVector(JToken value, Vector3 fallback = default) =>
            new((float?)value?["x"] ?? fallback.x, (float?)value?["y"] ?? fallback.y, (float?)value?["z"] ?? fallback.z);

        static Vector4 Direction(JToken angles, Vector4 fallback, float? w)
        {
            fallback.w = w ?? fallback.w;
            return angles != null
                ? ShowcaseApp.Direction((float)angles["x"], (float)angles["y"], fallback.w) : fallback;
        }

        void OnDestroy() => Restore();

        internal void Restore()
        {
            if (previous == null) return;
            previous.Restore();
            previous = null;
            if (stageLight != null) stageLight.enabled = formerStageLight;
            if (stageVolume != null) stageVolume.enabled = formerStageVolume;
            if (viewer != null)
            {
                viewer.allowHDR = formerHdr;
                viewer.clearFlags = formerClearFlags;
                viewer.farClipPlane = formerFarClip;
            }
            if (cameraData != null)
            {
                cameraData.renderPostProcessing = formerPost;
                cameraData.volumeLayerMask = formerVolumeMask;
            }
            foreach (var profile in ownedPost)
            {
                foreach (var component in profile.components) Destroy(component);
                Destroy(profile);
            }
            ownedPost.Clear();
        }

        sealed class RenderState
        {
            readonly AmbientMode mode = RenderSettings.ambientMode;
            readonly Color sky = RenderSettings.ambientSkyColor;
            readonly Color equator = RenderSettings.ambientEquatorColor;
            readonly Color ground = RenderSettings.ambientGroundColor;
            readonly Color shadow = RenderSettings.subtractiveShadowColor;
            readonly float ambient = RenderSettings.ambientIntensity;
            readonly float reflections = RenderSettings.reflectionIntensity;
            readonly int bounces = RenderSettings.reflectionBounces;
            readonly int resolution = RenderSettings.defaultReflectionResolution;
            readonly DefaultReflectionMode defaultReflectionMode = RenderSettings.defaultReflectionMode;
            readonly Texture customReflection = RenderSettings.customReflectionTexture;
            readonly Material skybox = RenderSettings.skybox;
            readonly Light sun = RenderSettings.sun;
            readonly bool fog = RenderSettings.fog;
            readonly Color fogColor = RenderSettings.fogColor;
            readonly FogMode fogMode = RenderSettings.fogMode;
            readonly float fogDensity = RenderSettings.fogDensity;
            readonly float fogStart = RenderSettings.fogStartDistance;
            readonly float fogEnd = RenderSettings.fogEndDistance;
            readonly SphericalHarmonicsL2 probe = RenderSettings.ambientProbe;

            internal void Restore()
            {
                RenderSettings.ambientMode = mode;
                RenderSettings.ambientSkyColor = sky;
                RenderSettings.ambientEquatorColor = equator;
                RenderSettings.ambientGroundColor = ground;
                RenderSettings.subtractiveShadowColor = shadow;
                RenderSettings.ambientIntensity = ambient;
                RenderSettings.reflectionIntensity = reflections;
                RenderSettings.reflectionBounces = bounces;
                RenderSettings.defaultReflectionResolution = resolution;
                RenderSettings.defaultReflectionMode = defaultReflectionMode;
                RenderSettings.customReflectionTexture = customReflection;
                RenderSettings.skybox = skybox;
                RenderSettings.sun = sun;
                RenderSettings.fog = fog;
                RenderSettings.fogColor = fogColor;
                RenderSettings.fogMode = fogMode;
                RenderSettings.fogDensity = fogDensity;
                RenderSettings.fogStartDistance = fogStart;
                RenderSettings.fogEndDistance = fogEnd;
                RenderSettings.ambientProbe = probe;
            }
        }
    }
}
