using System;
using System.IO;
using UnityEditor;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase.Editor
{
    public static class WardrobeEnvironmentImporter
    {
        const string Source = "Assets/ShowcaseWardrobeSource/";
        const string Room = "Assets/Resources/Showcase/Wardrobe/Room.prefab";
        const string Generated = "Assets/ShowcaseGenerated/Wardrobe/";
        const string Environment = "Noon Environment";

        [MenuItem("Campus/Import Dressing Room Environment")]
        public static void Import()
        {
            var model = AssetDatabase.LoadAssetAtPath<GameObject>(Source + "NoonRoom.wardrobescene");
            if (model == null) throw new InvalidDataException("NoonRoom.wardrobescene did not import.");

            var room = PrefabUtility.LoadPrefabContents(Room);
            try
            {
                var old = room.transform.Find(Environment);
                if (old != null) UnityEngine.Object.DestroyImmediate(old.gameObject);
                var environment = new GameObject(Environment);
                environment.transform.SetParent(room.transform, false);
                PrefabUtility.InstantiatePrefab(model, environment.transform);
                var roomEnvironment = room.GetComponent<WardrobeEnvironment>() ?? room.AddComponent<WardrobeEnvironment>();
                if (!room.TryGetComponent<WardrobePlanarReflections>(out _)) room.AddComponent<WardrobePlanarReflections>();
                var parameters = new SerializedObject(roomEnvironment);
                parameters.FindProperty("actorReflection").objectReferenceValue = ImportReflection("Actor", 64, TextureFormat.RGB9e5Float);
                parameters.FindProperty("eyeReflection").objectReferenceValue = ImportReflection("Eye", 64, TextureFormat.RGB9e5Float);
                parameters.ApplyModifiedPropertiesWithoutUndo();

                var volume = room.GetComponent<Volume>() ?? room.AddComponent<Volume>();
                volume.isGlobal = true;
                volume.priority = 10f;
                volume.sharedProfile = CreatePostProfile();
                WardrobePostImporter.Configure(volume.sharedProfile);

                var lightFrame = Child(environment.transform, "Source light axes", Vector3.zero, Quaternion.Euler(0f, 180f, 0f));
                var fillPivot = Child(lightFrame, "Fill light rig", new Vector3(-3.79f, 0, 0),
                    new Quaternion(0, -.1169825f, 0, .993134f));
                var fillAim = Child(fillPivot, "Fill target", new Vector3(0, 1.157f, 0),
                    new Quaternion(0, 0, .3579226f, .9337513f));
                AddSpot(fillAim, "Character fill", new Vector3(2.137f, 0, 0),
                    new Quaternion(0, -.7071068f, 0, .7071068f), Color.white, 10f, 5f, 81.25847f, 61.02486f, 5);

                var keyRig = Child(lightFrame, "Key light rig", Vector3.zero,
                    new Quaternion(0, .9137052f, 0, .4063775f));
                AddSpot(keyRig, "Character key", new Vector3(.13f, 2.98f, -.04f),
                    new Quaternion(.5f, .5f, -.5f, .5f), Color.white, 30f, 4f, 65f, 50f, 1);

                var shadow = AddSpot(lightFrame, "Character shadow", new Vector3(.78f, 9.34f, .59f),
                    new Quaternion(.5324045f, .4909443f, -.5211839f, .4515379f),
                    new Color(.75f, .7132353f, .6911765f), 1f, 11f, 25f, 24f, 4);
                shadow.shadows = LightShadows.Soft;

                AddProbe(environment.transform, 128, new Vector3(0, 1.3f, .19f),
                    new Vector3(-.1f, .39f, -.15f), new Vector3(10.75f, 4f, 12f), 0f, true);
                AddProbe(environment.transform, 16, new Vector3(-8.152f, 1.3f, .19f),
                    new Vector3(0, .46f, -.15f), new Vector3(5.5f, 3.6f, 12f), .25f, false);

                PrefabUtility.SaveAsPrefabAsset(room, Room);
                AssetDatabase.SaveAssets();
                Debug.Log($"WARDROBE_ENVIRONMENT_READY {model.GetComponentsInChildren<MeshRenderer>().Length} room surfaces, 3 spot lights, 2 probes and a URP Volume.");
            }
            finally
            {
                PrefabUtility.UnloadPrefabContents(room);
            }
        }

        static VolumeProfile CreatePostProfile()
        {
            string path = Generated + "NoonPost.asset";
            var profile = AssetDatabase.LoadAssetAtPath<VolumeProfile>(path);
            if (profile == null)
            {
                profile = ScriptableObject.CreateInstance<VolumeProfile>();
                AssetDatabase.CreateAsset(profile, path);
            }

            var grading = Override<ColorAdjustments>();
            grading.postExposure.Override(-.1f);
            grading.contrast.Override(5.5f);
            grading.saturation.Override(8f);
            grading.hueShift.Override(0f);
            grading.colorFilter.Override(Color.white);
            var bloom = Override<Bloom>();
            bloom.intensity.Override(0f);
            var chromaticAberration = Override<ChromaticAberration>();
            chromaticAberration.intensity.Override(.05f);
            var tonemapping = Override<Tonemapping>();
            tonemapping.mode.Override(TonemappingMode.None);

            EditorUtility.SetDirty(profile);
            return profile;

            T Override<T>() where T : VolumeComponent
            {
                if (!profile.TryGet<T>(out var component))
                {
                    component = profile.Add<T>();
                    AssetDatabase.AddObjectToAsset(component, profile);
                }
                EditorUtility.SetDirty(component);
                return component;
            }
        }

        static Light AddSpot(Transform parent, string name, Vector3 position, Quaternion rotation,
                             Color color, float intensity, float range, float angle, float innerAngle, int renderingLayers)
        {
            var spot = Child(parent, name, position, rotation).gameObject.AddComponent<Light>();
            spot.type = LightType.Spot;
            spot.color = color;
            spot.intensity = intensity;
            spot.renderingLayerMask = renderingLayers;
            spot.range = range;
            spot.spotAngle = angle;
            spot.innerSpotAngle = innerAngle;
            spot.shadowBias = .02f;
            spot.shadowNormalBias = .1f;
            spot.shadowNearPlane = .1f;
            return spot;
        }

        static void AddProbe(Transform parent, int size, Vector3 position, Vector3 center, Vector3 bounds,
                             float blendDistance, bool boxProjection)
        {
            var probe = Child(parent, $"Reflection Probe {size}", new Vector3(-position.x, position.y, -position.z), Quaternion.identity)
                .gameObject.AddComponent<ReflectionProbe>();
            probe.mode = ReflectionProbeMode.Custom;
            probe.customBakedTexture = AssetDatabase.LoadAssetAtPath<Cubemap>(Source + $"RoomProbe{size}.classroomtexture");
            if (probe.customBakedTexture == null) throw new InvalidDataException($"Missing wardrobe reflection probe {size}.");
            probe.size = bounds;
            probe.center = new Vector3(-center.x, center.y, -center.z);
            probe.resolution = size;
            probe.blendDistance = blendDistance;
            probe.boxProjection = boxProjection;
        }

        static Cubemap ImportReflection(string suffix, int size, TextureFormat format)
        {
            string path = Generated + $"NoonReflection{suffix}.cubemap";
            var cube = AssetDatabase.LoadAssetAtPath<Cubemap>(path);
            if (cube != null) return cube;
            byte[] source = File.ReadAllBytes(Source + $"Reflection{suffix}.bytes");
            cube = new Cubemap(size, format, true);
            int offset = 0;
            for (int face = 0; face < 6; face++)
                for (int level = 0, width = size; width >= 1; level++, width /= 2)
                {
                    cube.SetPixelData(source, level, (CubemapFace)face, offset);
                    offset += width * width * 4;
                }
            cube.Apply(false, true);
            AssetDatabase.CreateAsset(cube, path);
            return cube;
        }

        static Transform Child(Transform parent, string name, Vector3 position, Quaternion rotation)
        {
            var child = new GameObject(name).transform;
            child.SetParent(parent, false);
            child.SetLocalPositionAndRotation(position, rotation);
            return child;
        }
    }
}
