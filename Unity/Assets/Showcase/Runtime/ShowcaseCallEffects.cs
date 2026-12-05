using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed class ShowcaseCallEffects
    {
        public const string Flowers = "flowers";
        public const string Exclamation = "exclamation";
        public const string Robin = "robin-trial-0000";
        internal const string ReferenceFace = "fktn-casl-0000";

        [Serializable] public sealed class Cue
        {
            public string id, label, guide, path, anchor;

            public Cue(string id, string label, string guide, string path = null)
            {
                this.id = id;
                this.label = label;
                this.guide = guide;
                this.path = path;
            }
        }

        [Serializable] sealed class Catalog { public Cue[] effects; }
        [Serializable] sealed class AnchorCatalog { public FaceAnchors[] characters; }
        [Serializable] sealed class FaceAnchors { public string outfit; public Anchor[] anchors; }
        [Serializable] sealed class Anchor { public string name; public Vector3 position; public Quaternion rotation; }

        static readonly Cue FlowerCue = new Cue(Flowers, "庆祝小花", "适合分享好消息、庆祝、开心地夸奖对方。",
            "Showcase/CallEffects/KotoneFlower/Flower");
        static readonly Cue ExclamationCue = new(Exclamation, "感叹号", "突然察觉、意外或恍然大悟时，头旁短暂出现感叹号。",
            "Showcase/CallEffects/EmotionParticles/Exclamation");

        readonly Transform anchor;
        readonly ShowcaseFaceDecals decals;
        readonly Cue[] particles;
        readonly Dictionary<string, Anchor> anchors;
        readonly Vector3 exclamationPosition;
        GameObject instance;
        ParticleSystem[] systems;
        static Sprite exclamation;

        internal string Active { get; private set; } = "none";

        internal ShowcaseCallEffects(Transform faceAnchor, ShowcaseFaceDecals faceDecals, string outfitId)
        {
            anchor = faceAnchor;
            decals = faceDecals;
            particles = faceAnchor != null ? ReadParticles() : Array.Empty<Cue>();
            anchors = ReadAnchors(outfitId);
            exclamationPosition = outfitId == Robin ? new Vector3(.17f, .19f, .15f) : new Vector3(.109f, .155f, .08f);
        }

        static Cue[] ReadParticles()
        {
            var file = Resources.Load<TextAsset>("Showcase/CallEffects/EmotionParticles/particles");
            var cues = file != null ? JsonUtility.FromJson<Catalog>(file.text).effects : Array.Empty<Cue>();
            return cues.Any(cue => cue.id == Flowers) ? cues : cues.Append(FlowerCue).ToArray();
        }

        static Dictionary<string, Anchor> ReadAnchors(string outfitId)
        {
            if (outfitId == Robin) outfitId = ReferenceFace;
            var file = Resources.Load<TextAsset>("Showcase/CallEffects/EmotionParticles/Anchors");
            if (file == null) return new Dictionary<string, Anchor>();
            var sets = JsonUtility.FromJson<AnchorCatalog>(file.text).characters;
            return Array.Find(sets, set => set.outfit == outfitId)?.anchors.ToDictionary(point => point.name)
                ?? new Dictionary<string, Anchor>();
        }

        static IEnumerable<Transform> AnchoredChildren(GameObject prefab) =>
            prefab.GetComponentsInChildren<Transform>().Where(node => node.name.StartsWith("Loc_", StringComparison.Ordinal));

        internal static Transform FindFaceAnchor(GameObject model, string outfitId)
        {
            var bones = model.GetComponentsInChildren<Transform>(true);
            var face = Array.Find(bones, bone => bone.name == "Head_Face");
            if (face != null || outfitId != Robin) return face;
            var head = Array.Find(bones, bone => bone.name == "Bip001 Head");
            var left = Array.Find(bones, bone => bone.name == "Skn_L_Eye");
            var right = Array.Find(bones, bone => bone.name == "Skn_R_Eye");
            var reference = ReadAnchors(ReferenceFace);
            if (head == null || left == null || right == null || reference.Count == 0) return null;

            Vector3 refLeft = reference["Loc_LeftEyeCenter"].position;
            Vector3 refRight = reference["Loc_RightEyeCenter"].position;
            Vector3 eyeAxis = right.position - left.position;
            float scale = eyeAxis.magnitude / Vector3.Distance(refLeft, refRight);
            // Fit the Campus effect coordinates to Robin's own eye spacing and head orientation.
            var forward = Vector3.Cross(eyeAxis, model.transform.up);
            var rotation = Quaternion.LookRotation(forward, model.transform.up);
            var anchor = new GameObject("Head_Face").transform;
            anchor.SetParent(head, false);
            anchor.SetPositionAndRotation((left.position + right.position) / 2 -
                rotation * ((refLeft + refRight) / 2 * scale), rotation);
            anchor.localScale = Vector3.one * head.InverseTransformVector(model.transform.up * scale).magnitude;
            return anchor;
        }

        public static IEnumerable<Cue> GetPlayableEffects(GameObject model, string outfitId)
        {
            var bones = model.GetComponentsInChildren<Transform>(true);
            if (!bones.Any(node => node.name == "Head_Face") &&
                !(outfitId == Robin && new[] { "Bip001 Head", "Skn_L_Eye", "Skn_R_Eye" }
                    .All(name => bones.Any(node => node.name == name)))) yield break;
            foreach (var cue in ShowcaseFaceDecals.GetPlayableCallOverlays(outfitId)) yield return cue;
            if (Resources.Load<Texture2D>(ExclamationCue.path) != null) yield return ExclamationCue;
            var anchors = ReadAnchors(outfitId);
            foreach (var cue in ReadParticles())
            {
                var prefab = Resources.Load<GameObject>(cue.path);
                if (prefab != null && prefab.GetComponentInChildren<ParticleSystem>(true) != null &&
                    (string.IsNullOrEmpty(cue.anchor) || anchors.ContainsKey(cue.anchor)) &&
                    AnchoredChildren(prefab).All(node => anchors.ContainsKey(node.name))) yield return cue;
            }
        }

        internal bool TryPlay(string id, float elapsed = 0)
        {
            if (id == "none")
            {
                Clear();
                return true;
            }
            if (id == Active) return true;
            if (id == Exclamation)
            {
                var texture = Resources.Load<Texture2D>(ExclamationCue.path);
                if (anchor == null || texture == null) return false;
                Clear();
                exclamation ??= Sprite.Create(texture, new Rect(0, 0, texture.width, texture.height),
                    new Vector2(.5f, .5f), texture.height / .066f);
                instance = new GameObject("Exclamation");
                instance.transform.SetParent(anchor, false);
                instance.transform.localPosition = exclamationPosition;
                instance.AddComponent<SpriteRenderer>().sprite = exclamation;
                Active = id;
                return true;
            }

            var cue = Array.Find(particles, option => option.id == id);
            if (cue != null)
            {
                var prefab = Resources.Load<GameObject>(cue.path);
                if (prefab == null) return false;
                Anchor point = null;
                if (!string.IsNullOrEmpty(cue.anchor) && !anchors.TryGetValue(cue.anchor, out point)) return false;
                Clear();
                var parent = anchor;
                if (point != null)
                {
                    var locator = new GameObject(point.name);
                    locator.transform.SetParent(anchor, false);
                    locator.transform.SetLocalPositionAndRotation(point.position, point.rotation);
                    parent = locator.transform;
                    instance = locator;
                }

                var playback = UnityEngine.Object.Instantiate(prefab, parent, false);
                if (instance == null) instance = playback;
                foreach (var node in AnchoredChildren(playback))
                    if (anchors.TryGetValue(node.name, out var childPoint))
                        node.SetLocalPositionAndRotation(childPoint.position, childPoint.rotation);
                systems = playback.GetComponentsInChildren<ParticleSystem>();
                if (elapsed > 0)
                    foreach (var system in systems) system.Simulate(elapsed, false, true, false);
                foreach (var system in systems) system.Play(false);
            }
            else
            {
                if (decals == null || !decals.TrySetCallOverlay(id)) return false;
                StopParticle(false);
            }

            Active = id;
            return true;
        }

        internal void Clear(bool letFade = false)
        {
            bool finishFlowers = letFade && Active == Flowers;
            Active = "none";
            if (decals != null) decals.ClearCallOverlay(letFade);
            StopParticle(finishFlowers);
        }

        internal void SetPaused(bool paused)
        {
            if (systems == null) return;
            foreach (var system in systems)
                if (paused) system.Pause(false);
                else if (system.isPaused) system.Play(false);
        }

        void StopParticle(bool letFade)
        {
            if (instance == null) return;
            var behavior = letFade ? ParticleSystemStopBehavior.StopEmitting : ParticleSystemStopBehavior.StopEmittingAndClear;
            if (systems != null)
                foreach (var system in systems) system.Stop(false, behavior);
            if (letFade) return;
            instance.SetActive(false);
            UnityEngine.Object.Destroy(instance);
            instance = null;
            systems = null;
        }
    }
}
