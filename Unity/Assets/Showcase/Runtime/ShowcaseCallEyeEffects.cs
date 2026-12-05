using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    [DefaultExecutionOrder(230)]
    public sealed class ShowcaseCallEyeEffects : MonoBehaviour
    {
        public const string Starry = "starry";
        public const string HeartEyes = "heart_eyes";
        public const string Gleaming = "gleaming";
        public const string Watery = "watery";
        public const string WateryLive = "watery_live";

        static readonly int ShaderType = Shader.PropertyToID("_ShaderType");
        static readonly int BaseMap = Shader.PropertyToID("_BaseMap");
        static readonly int ShadeMap = Shader.PropertyToID("_ShadeMap");
        static readonly int DefMap = Shader.PropertyToID("_DefMap");

        [Serializable] sealed class Catalog { public Character[] characters; }
        [Serializable] sealed class Character { public string characterId; public Variant[] variants; }
        [Serializable] sealed class Variant
        {
            public string id, path, highlightPath;
            public int columns, rows, highlightColumns, highlightRows;
            public float fps, highlightFps;

            [NonSerialized] public Texture2D color, shade, data, highlight;

            public bool Load()
            {
                if (color == null)
                {
                    color = Resources.Load<Texture2D>(path + "-color");
                    shade = Resources.Load<Texture2D>(path + "-shade");
                    data = Resources.Load<Texture2D>(path + "-data");
                    if (!string.IsNullOrEmpty(highlightPath)) highlight = Resources.Load<Texture2D>(highlightPath);
                }
                return color != null && shade != null && data != null &&
                    (string.IsNullOrEmpty(highlightPath) || highlight != null);
            }
        }

        static Character[] characters;
        Variant[] variants;
        Variant active;
        Material iris, highlight;
        CampusActorEyeHighlight highlightDriver;
        Texture originalColor, originalShade, originalData, originalHighlight;
        Vector2 irisScale, irisOffset, highlightScale, highlightOffset;
        float started;
        int previousIrisFrame;

        static Variant[] VariantsFor(string characterId)
        {
            if (characters == null)
            {
                var source = Resources.Load<TextAsset>("Showcase/CallEffects/eyes");
                characters = source != null ? JsonUtility.FromJson<Catalog>(source.text).characters : Array.Empty<Character>();
            }
            return Array.Find(characters, character => character.characterId == characterId)?.variants ?? Array.Empty<Variant>();
        }

        static Material FindLayer(SkinnedMeshRenderer face, int layer) => face.sharedMaterials.FirstOrDefault(material =>
            material != null && material.HasProperty(ShaderType) && Mathf.RoundToInt(material.GetFloat(ShaderType)) == layer);

        public static IEnumerable<string> GetPlayableVariants(string characterId, GameObject model)
        {
            var face = model.GetComponentsInChildren<SkinnedMeshRenderer>(true).FirstOrDefault(renderer =>
                renderer.sharedMesh != null && renderer.sharedMesh.blendShapeCount >= 108 &&
                !renderer.name.StartsWith("Outline_", StringComparison.Ordinal));
            if (face == null || FindLayer(face, 4) == null) yield break;
            bool hasHighlight = FindLayer(face, 5) != null;
            foreach (var variant in VariantsFor(characterId))
                if ((hasHighlight || string.IsNullOrEmpty(variant.highlightPath)) && variant.Load())
                    yield return variant.id;
        }

        internal void Initialize(string characterId, SkinnedMeshRenderer surface)
        {
            variants = VariantsFor(characterId);
            iris = FindLayer(surface, 4);
            highlight = FindLayer(surface, 5);
            highlightDriver = GetComponent<CampusActorEyeHighlight>();
        }

        internal bool CanApply(string expression) => FindPlayableVariant(expression) != null;

        Variant FindPlayableVariant(string expression)
        {
            if (iris == null) return null;
            var variant = Array.Find(variants, entry => entry.id == expression);
            return variant != null && (highlight != null || string.IsNullOrEmpty(variant.highlightPath)) && variant.Load()
                ? variant : null;
        }

        internal void Apply(string expression)
        {
            if (active != null && expression == active.id) return;
            Clear();
            var variant = FindPlayableVariant(expression);
            if (variant == null) return;

            originalColor = iris.GetTexture(BaseMap);
            originalShade = iris.GetTexture(ShadeMap);
            originalData = iris.GetTexture(DefMap);
            irisScale = iris.GetTextureScale(BaseMap);
            irisOffset = iris.GetTextureOffset(BaseMap);
            iris.SetTexture(BaseMap, variant.color);
            iris.SetTexture(ShadeMap, variant.shade);
            iris.SetTexture(DefMap, variant.data);
            if (variant.highlight != null)
            {
                originalHighlight = highlight.GetTexture(BaseMap);
                highlightScale = highlight.GetTextureScale(BaseMap);
                highlightOffset = highlight.GetTextureOffset(BaseMap) - EyelidOffset;
                highlight.SetTexture(BaseMap, variant.highlight);
            }
            active = variant;
            started = Time.unscaledTime;
            previousIrisFrame = -1;
            LateUpdate();
        }

        Vector2 EyelidOffset => new Vector2(0, highlightDriver != null ? highlightDriver.Displacement : 0);

        void LateUpdate()
        {
            if (active == null || iris == null) return;
            float elapsed = Time.unscaledTime - started;
            int frame = AtlasFrame(elapsed, active.columns, active.rows, active.fps);
            if (frame != previousIrisFrame)
            {
                previousIrisFrame = frame;
                // CampusActor uses the BaseMap UV for the color, shade, and data maps.
                SetTile(iris, irisScale, irisOffset, frame, active.columns, active.rows);
            }
            if (active.highlight != null && highlight != null)
            {
                int columns = active.highlightColumns, rows = active.highlightRows;
                frame = AtlasFrame(elapsed, columns, rows, active.highlightFps);
                SetTile(highlight, highlightScale, highlightOffset + EyelidOffset, frame, columns, rows);
            }
        }

        static int AtlasFrame(float elapsed, int columns, int rows, float fps) =>
            Mathf.FloorToInt(elapsed * fps) % (columns * rows);

        static void SetTile(Material material, Vector2 scale, Vector2 offset, int frame, int columns, int rows)
        {
            var tileScale = new Vector2(1f / columns, 1f / rows);
            var tile = new Vector2(frame % columns, rows - 1 - frame / columns);
            material.SetTextureScale(BaseMap, Vector2.Scale(scale, tileScale));
            material.SetTextureOffset(BaseMap, Vector2.Scale(offset + tile, tileScale));
        }

        internal void Clear()
        {
            if (active == null) return;
            if (iris != null)
            {
                iris.SetTexture(BaseMap, originalColor);
                iris.SetTexture(ShadeMap, originalShade);
                iris.SetTexture(DefMap, originalData);
                iris.SetTextureScale(BaseMap, irisScale);
                iris.SetTextureOffset(BaseMap, irisOffset);
            }
            if (active.highlight != null && highlight != null)
            {
                highlight.SetTexture(BaseMap, originalHighlight);
                highlight.SetTextureScale(BaseMap, highlightScale);
                highlight.SetTextureOffset(BaseMap, highlightOffset + EyelidOffset);
            }
            active = null;
        }

        void OnDisable() => Clear();
    }
}
