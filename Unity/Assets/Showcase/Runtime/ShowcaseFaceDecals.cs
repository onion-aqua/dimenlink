using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    // The projector volumes follow the final pose, including the video's head turn.
    [DefaultExecutionOrder(260)]
    public sealed class ShowcaseFaceDecals : MonoBehaviour
    {
        const int SlotCount = 8;
        const string CheekSweatPath = "Showcase/FaceDetails/KotonePanic/";
        static readonly int AtlasId = Shader.PropertyToID("_FaceDecalAtlas");
        static readonly int HeadId = Shader.PropertyToID("_FaceDecalHead");
        static readonly int ProjectorsId = Shader.PropertyToID("_FaceDecalProjectors");
        static readonly int UvId = Shader.PropertyToID("_FaceDecalUV");
        static readonly int StrengthId = Shader.PropertyToID("_FaceDecalStrength");
        static readonly int CountId = Shader.PropertyToID("_FaceDecalCount");
        static readonly int BaseColorId = Shader.PropertyToID("_BaseColor");
        static Catalog catalog;
        static Dictionary<string, Motion> motions;
        static Mesh sweatMesh;
        static Material sweatMaterial;

        static readonly (ShowcaseCallEffects.Cue cue, string projector)[] CallOverlays =
        {
            (new ShowcaseCallEffects.Cue("blush", "脸颊泛红", "适合害羞、被夸奖或显得亲昵时。"), "CheekWhole"),
            (new ShowcaseCallEffects.Cue("blush_lines", "脸颊红晕斜线", "适合明显不好意思或被说中心事时。"), "CheekLineWhole"),
            (new ShowcaseCallEffects.Cue("pale", "脸色发白", "适合受到惊吓、失落或脸色忽然发白。"), "Pale"),
            (new ShowcaseCallEffects.Cue("forehead_shadow", "额头阴影", "适合沉下脸、无语或察觉情况不妙时。"), "Shadow"),
            (new ShowcaseCallEffects.Cue("sweat", "脸颊汗滴", "适合尴尬、紧张、无奈或慌忙解释时。"), null)
        };

        [Serializable] sealed class Catalog { public Outfit[] characters; public Motion[] motions; }
        [Serializable] sealed class Outfit
        {
            public string outfit;
            public Projector[] projectors;
            public CheekAnchor rightCheek;

            public int ShadowIndex => Array.FindIndex(projectors, projector => projector.name == "Shadow");
        }
        [Serializable] sealed class CheekAnchor { public Vector3 position, normal; }
        [Serializable] sealed class Motion { public string id; public float[] times; public Track[] tracks; }
        [Serializable] sealed class Track { public string name; public float[] values; }
        [Serializable] sealed class Projector
        {
            public string name;
            public Vector3 position, scale, size, offset;
            public Quaternion rotation;
            public Vector2 uvScale, uvBias;
            public bool inheritScale;

            public Matrix4x4 HeadToProjector => (Matrix4x4.TRS(position, rotation, inheritScale ? scale : Vector3.one)
                * Matrix4x4.TRS(offset, Quaternion.identity, size)).inverse;
        }

        Transform head;
        SkinnedMeshRenderer surface;
        Texture2D atlas;
        MaterialPropertyBlock properties;
        MaterialPropertyBlock sweatProperties;
        MeshRenderer sweat;
        Projector[] projectors;
        Matrix4x4[] projectorVolumes;
        readonly float[] fade = new float[SlotCount];
        readonly float[] strength = new float[SlotCount];
        readonly Matrix4x4[] volumes = new Matrix4x4[SlotCount];
        readonly Vector4[] uv = new Vector4[SlotCount];
        bool shown;
        bool[] callBlushProjectors;
        CheekAnchor rightCheek;
        int panicShadow = -1;
        float callPanic, callBlush;
        string callOverlay;
        int callOverlayProjector = -1;
        bool callOverlayVisible;
        float callOverlayWeight;

        static Outfit FindOutfit(string outfitId)
        {
            if (outfitId == ShowcaseCallEffects.Robin) outfitId = ShowcaseCallEffects.ReferenceFace;
            if (catalog == null)
            {
                var source = Resources.Load<TextAsset>("Showcase/FaceDetails/face-decals");
                if (source == null) return null;
                catalog = JsonUtility.FromJson<Catalog>(source.text);
                motions = catalog.motions.ToDictionary(motion => motion.id);
            }
            return Array.Find(catalog.characters, entry => entry.outfit == outfitId);
        }

        static bool LoadCheekSweat()
        {
            if (sweatMesh == null)
                sweatMesh = Resources.LoadAll<Mesh>(CheekSweatPath + "eff_ps_live_mdl_sweat_01").FirstOrDefault();
            if (sweatMaterial == null)
                sweatMaterial = Resources.Load<Material>(CheekSweatPath + "CheekSweat");
            return sweatMesh != null && sweatMaterial != null;
        }

        public static bool SupportsCallPanic(string outfitId)
        {
            var outfit = FindOutfit(outfitId);
            return outfit?.rightCheek != null && outfit.ShadowIndex >= 0 && LoadCheekSweat();
        }

        internal bool CanShowCallPanic => panicShadow >= 0 && rightCheek != null && LoadCheekSweat();

        internal static IEnumerable<ShowcaseCallEffects.Cue> GetPlayableCallOverlays(string outfitId)
        {
            var outfit = FindOutfit(outfitId);
            if (outfit == null) yield break;
            foreach (var (cue, projector) in CallOverlays)
                if (projector == null ? outfit.rightCheek != null && LoadCheekSweat() :
                    Array.Exists(outfit.projectors, entry => entry.name == projector))
                    yield return cue;
        }

        public bool Initialize(string outfitId)
        {
            var outfit = FindOutfit(outfitId);
            if (outfit == null) return false;
            head = ShowcaseCallEffects.FindFaceAnchor(gameObject, outfitId);
            surface = GetComponentsInChildren<SkinnedMeshRenderer>().FirstOrDefault(renderer =>
                !renderer.name.StartsWith("Outline_", StringComparison.Ordinal) &&
                renderer.sharedMaterials.Any(material => material != null && material.HasProperty("_ShaderType") &&
                    Mathf.RoundToInt(material.GetFloat("_ShaderType")) == 9));
            atlas = Resources.Load<Texture2D>("Showcase/FaceDetails/face-decal-atlas");
            if (surface == null || head == null || atlas == null) return false;
            projectors = outfit.projectors;
            projectorVolumes = projectors.Select(projector => projector.HeadToProjector).ToArray();
            properties = new MaterialPropertyBlock();
            panicShadow = outfit.ShadowIndex;
            rightCheek = outfit.rightCheek;
            callBlushProjectors = projectors.Select(projector => projector.name is
                "LeftCheek" or "RightCheek" or "LeftCheekLine" or "RightCheekLine").ToArray();
            return true;
        }

        internal void SetCallBlush(float weight) => callBlush = Mathf.Clamp01(weight);

        internal void SetCallPanic(float weight) => callPanic = Mathf.Clamp01(weight);

        internal bool TrySetCallOverlay(string id)
        {
            var (cue, projector) = Array.Find(CallOverlays, entry => entry.cue.id == id);
            if (cue == null) return false;
            int index = Array.FindIndex(projectors, entry => entry.name == projector);
            if (projector == null ? rightCheek == null || !LoadCheekSweat() : index < 0) return false;
            callOverlay = id;
            callOverlayProjector = index;
            callOverlayVisible = true;
            return true;
        }

        internal void ClearCallOverlay(bool letFade)
        {
            callOverlayVisible = false;
            if (!letFade)
            {
                callOverlay = null;
                callOverlayProjector = -1;
                callOverlayWeight = 0;
            }
        }

        void CreateCheekSweat()
        {
            sweatProperties = new MaterialPropertyBlock();
            var drop = new GameObject("Right Cheek Sweat");
            drop.layer = surface.gameObject.layer;
            drop.transform.SetParent(head, false);
            drop.transform.localPosition = rightCheek.position + rightCheek.normal * .0018f;
            drop.transform.localRotation = Quaternion.FromToRotation(Vector3.up, rightCheek.normal);
            drop.transform.localScale = Vector3.one * .65f;
            drop.AddComponent<MeshFilter>().sharedMesh = sweatMesh;
            sweat = drop.AddComponent<MeshRenderer>();
            sweat.sharedMaterial = sweatMaterial;
            sweat.shadowCastingMode = UnityEngine.Rendering.ShadowCastingMode.Off;
            sweat.receiveShadows = false;
            sweat.enabled = false;
        }

        internal void Evaluate(string action, float time, float weight, string fading, float fadingTime, float fadingWeight)
        {
            Array.Clear(fade, 0, fade.Length);
            Accumulate(action, time, weight);
            Accumulate(fading, fadingTime, fadingWeight);
        }

        void Accumulate(string id, float time, float weight)
        {
            if (weight <= 0 || string.IsNullOrEmpty(id) || !motions.TryGetValue(id, out var motion)) return;
            int right = Array.BinarySearch(motion.times, time);
            if (right < 0) right = ~right;
            right = Mathf.Clamp(right, 1, motion.times.Length - 1);
            var blend = Mathf.InverseLerp(motion.times[right - 1], motion.times[right], time);
            foreach (var track in motion.tracks)
            {
                int index = Array.FindIndex(projectors, projector => projector.name == track.name);
                if (index >= 0)
                    fade[index] += Mathf.Clamp01(Mathf.Lerp(track.values[right - 1], track.values[right], blend)) * weight;
            }
        }

        void LateUpdate()
        {
            if (properties == null) return;
            if (callOverlay != null)
            {
                callOverlayWeight = ShowcaseFaceMath.Smooth(callOverlayWeight, callOverlayVisible ? .9f : 0,
                    Time.unscaledDeltaTime, .10f, .17f);
                if (!callOverlayVisible && callOverlayWeight < .001f) ClearCallOverlay(false);
            }
            float sweatWeight = callOverlay == "sweat" ? Mathf.Max(callPanic, callOverlayWeight) : callPanic;
            if (sweatWeight > 0 && sweat == null) CreateCheekSweat();
            if (sweat != null)
            {
                sweat.enabled = sweatWeight > 0;
                if (sweat.enabled)
                {
                    sweatProperties.SetColor(BaseColorId, new Color(1, 1, 1, sweatWeight));
                    sweat.SetPropertyBlock(sweatProperties);
                }
            }
            int count = 0;
            for (int i = 0; i < projectors.Length; i++)
            {
                float amount = i == panicShadow ? Mathf.Max(fade[i], callPanic) : fade[i];
                if (callBlushProjectors[i])
                    amount = Mathf.Max(amount, callBlush);
                if (i == callOverlayProjector)
                    amount = Mathf.Max(amount, callOverlayWeight);
                if (amount <= 0) continue;
                var projector = projectors[i];
                volumes[count] = projectorVolumes[i];
                uv[count] = new Vector4(projector.uvScale.x, projector.uvScale.y, projector.uvBias.x, projector.uvBias.y);
                strength[count++] = Mathf.Clamp01(amount);
            }
            if (count == 0 && !shown) return;
            surface.GetPropertyBlock(properties);
            properties.SetFloat(CountId, count);
            if (count > 0)
            {
                properties.SetTexture(AtlasId, atlas);
                properties.SetMatrix(HeadId, head.worldToLocalMatrix);
                properties.SetMatrixArray(ProjectorsId, volumes);
                properties.SetVectorArray(UvId, uv);
                properties.SetFloatArray(StrengthId, strength);
            }
            surface.SetPropertyBlock(properties);
            shown = count > 0;
        }

        void OnDisable()
        {
            callPanic = 0;
            callBlush = 0;
            ClearCallOverlay(false);
            Array.Clear(fade, 0, fade.Length);
            LateUpdate();
        }
    }
}
