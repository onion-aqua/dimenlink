using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    internal sealed class WardrobePart
    {
        readonly bool headPart;
        AssetBundle bundle;
        GameObject prefab;
        GameObject instance;
        OriginalPhysicsConfiguration.Component[] profile;
        ShowcaseOriginalPhysicsPlayer physics;
        SkinnedMeshRenderer[] originalRenderers = Array.Empty<SkinnedMeshRenderer>();
        readonly List<GameObject> addedBoneRoots = new List<GameObject>();
        readonly List<Material> materials = new List<Material>();
        readonly List<SkinnedMeshRenderer> outlines = new List<SkinnedMeshRenderer>();
        string role;
        internal string Id { get; private set; } = "";
        internal string OutfitId => Id.Length == 0 ? null : Id["mdl_chr_".Length..^(Part.Length + 1)];
        internal IReadOnlyList<Material> Materials => materials;

        internal WardrobePart(bool headPart) => this.headPart = headPart;

        string Part => headPart ? "hair" : "body";

        internal bool Replaces(Renderer renderer) => Array.IndexOf<Renderer>(originalRenderers, renderer) >= 0;

        internal void SetOutline(bool enabled)
        {
            foreach (var outline in outlines) outline.enabled = enabled;
        }

        internal IEnumerator Equip(GameObject model, string character, string id, Action<bool> complete)
        {
            if (string.IsNullOrEmpty(id))
            {
                Clear();
                complete(true);
                yield break;
            }
            string part = "_" + Part;
            if (!System.Text.RegularExpressions.Regex.IsMatch(id, "^mdl_chr_" + character + "-[a-z0-9]+-[0-9]+" + part + "$"))
            {
                complete(false);
                yield break;
            }
            if (Id == id && instance != null)
            {
                complete(true);
                yield break;
            }
            var nextProfile = OriginalPhysicsConfiguration.LoadWardrobePart(character, id);
            if (nextProfile == null)
            {
                complete(false);
                yield break;
            }

            string path = Path.Combine(Application.persistentDataPath, "wardrobe-sources", id + ".unity3d");
            if (!File.Exists(path))
            {
                complete(false);
                yield break;
            }
            var load = AssetBundle.LoadFromFileAsync(path);
            yield return load;
            var downloaded = load.assetBundle;
            if (downloaded == null)
            {
                complete(false);
                yield break;
            }
            var read = downloaded.LoadAssetAsync<GameObject>(id);
            yield return read;
            var nextPrefab = read.asset as GameObject;
            if (!Attach(model, nextPrefab, nextProfile))
            {
                downloaded.Unload(true);
                complete(false);
                yield break;
            }

            if (bundle != null) bundle.Unload(true);
            bundle = downloaded;
            prefab = nextPrefab;
            profile = nextProfile;
            role = character;
            Id = id;
            complete(true);
        }

        internal static IEnumerator EquipSavedLook(GameObject model, ShowcaseCharacter appearance,
            SavedWardrobeLook look, WardrobePart body, WardrobePart head)
        {
            string role = appearance.CharacterId;
            if (look.outfitId != appearance.id)
                yield return body.Equip(model, role, "mdl_chr_" + look.outfitId + "_body", _ => { });

            bool headEquipped = false;
            if (!string.IsNullOrEmpty(look.headId))
                yield return head.Equip(model, role, look.headId, success => headEquipped = success);
            if (!headEquipped && body.OutfitId != null)
                yield return head.EquipDefaultHead(model, role, body.OutfitId);
        }

        internal IEnumerator EquipDefaultHead(GameObject model, string character, string bodyOutfitId)
        {
            if (bodyOutfitId != null)
            {
                foreach (string id in new[] { bodyOutfitId, character + "-base-0000" })
                {
                    bool equipped = false;
                    yield return Equip(model, character, "mdl_chr_" + id + "_hair", success => equipped = success);
                    if (equipped) yield break;
                }
            }
            Clear();
        }

        internal void Restore(GameObject model, string character)
        {
            if (prefab != null && (role != character || !Attach(model, prefab, profile))) Clear();
        }

        internal bool Attach(GameObject model, GameObject source, OriginalPhysicsConfiguration.Component[] configuration)
        {
            if (model == null || source == null) return false;
            var skeleton = model.transform.Find("Skeleton");
            var mount = headPart
                ? skeleton?.GetComponentsInChildren<Transform>(true).FirstOrDefault(bone => bone.name == "Head")
                : model.transform;
            string prefix = headPart ? "hair_" : "body_";
            Transform wornPart = instance != null ? instance.transform : null;
            var originals = model.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Where(renderer => wornPart == null || !renderer.transform.IsChildOf(wornPart))
                .Where(renderer => renderer.name.StartsWith(prefix, StringComparison.Ordinal) ||
                    renderer.name.StartsWith("Outline_" + prefix, StringComparison.Ordinal)).ToArray();
            var actorShader = Shader.Find("Campus/ShowcaseActor");
            var outlineShader = Shader.Find("Campus/ShowcaseOutline");
            var skins = source.GetComponentsInChildren<SkinnedMeshRenderer>(true);
            if (mount == null || (!headPart && skeleton == null) || originals.Length == 0 ||
                actorShader == null || outlineShader == null || skins.Length == 0 ||
                skins.Any(skin => skin.sharedMesh == null || skin.rootBone == null || skin.bones.Any(bone => bone == null)))
                return false;

            var replacement = UnityEngine.Object.Instantiate(source, mount, false);
            replacement.name = source.name;
            replacement.transform.SetLocalPositionAndRotation(Vector3.zero, Quaternion.identity);
            var surfaces = new Dictionary<Material, Material>();
            var outlineMaterials = new Dictionary<Material, Material>();
            var replacementOutlines = new List<SkinnedMeshRenderer>();
            var replacementBones = new List<GameObject>();
            var replacementSkins = replacement.GetComponentsInChildren<SkinnedMeshRenderer>(true);
            var bodyRoot = headPart ? null : replacement.transform.Find("Reference");
            var partTransforms = (bodyRoot != null ? bodyRoot : replacement.transform)
                .GetComponentsInChildren<Transform>(true);
            var bones = new Dictionary<string, Transform>();
            if (headPart)
            {
                foreach (var bone in partTransforms) bones.TryAdd(bone.name, bone);
            }
            else BindBodyBones(replacement, replacementSkins, skeleton, replacementBones, partTransforms, bones);
            Material skipOutline = null;
            foreach (var skin in replacementSkins)
            {
                skin.gameObject.layer = originals[0].gameObject.layer;
                skin.renderingLayerMask = originals[0].renderingLayerMask;
                var slots = skin.sharedMaterials;
                if (slots.Any(material => material != null && ShowcaseActorMaterials.UsesOutline(material.name)))
                {
                    var outlineSlots = new Material[slots.Length];
                    for (int index = 0; index < slots.Length; index++)
                    {
                        var sourceMaterial = slots[index];
                        if (sourceMaterial != null && ShowcaseActorMaterials.UsesOutline(sourceMaterial.name))
                        {
                            if (!outlineMaterials.TryGetValue(sourceMaterial, out var outline))
                            {
                                outline = new Material(sourceMaterial) { shader = outlineShader, renderQueue = 1999 };
                                outline.SetFloat("_EnableOutline", 1);
                                outlineMaterials.Add(sourceMaterial, outline);
                            }
                            outlineSlots[index] = outline;
                        }
                        else
                        {
                            if (skipOutline == null)
                            {
                                skipOutline = new Material(outlineShader) { renderQueue = 1999 };
                                skipOutline.SetFloat("_EnableOutline", 0);
                            }
                            outlineSlots[index] = skipOutline;
                        }
                    }
                    replacementOutlines.Add(CreateOutline(skin, outlineSlots, originals[0].forceRenderingOff));
                }

                for (int index = 0; index < slots.Length; index++)
                {
                    var original = slots[index];
                    if (original == null) continue;
                    if (!surfaces.TryGetValue(original, out var material))
                    {
                        material = new Material(original) { shader = actorShader, name = original.name };
                        ShowcaseActorMaterials.ConfigureSurface(material, name => material.GetTexture(name) != null);
                        surfaces.Add(original, material);
                    }
                    slots[index] = material;
                }
                skin.sharedMaterials = slots;
                skin.quality = SkinQuality.Bone4;
                skin.updateWhenOffscreen = true;
                skin.forceRenderingOff = originals[0].forceRenderingOff;
                skin.shadowCastingMode = originals[0].shadowCastingMode;
                skin.receiveShadows = originals[0].receiveShadows;
            }
            var player = model.GetComponent<ShowcaseOriginalPhysicsPlayer>();
            if (surfaces.Count == 0 || surfaces.Values.Any(material => material.GetTexture("_BaseMap") == null) ||
                player == null || !player.BindWardrobePart(Part, configuration, bones))
            {
                replacement.SetActive(false);
                UnityEngine.Object.Destroy(replacement);
                foreach (var material in surfaces.Values) UnityEngine.Object.Destroy(material);
                foreach (var material in outlineMaterials.Values) UnityEngine.Object.Destroy(material);
                if (skipOutline != null) UnityEngine.Object.Destroy(skipOutline);
                foreach (var root in replacementBones) DestroyBoneRoot(root);
                return false;
            }

            Detach(restorePhysics: false);
            physics = player;
            instance = replacement;
            originalRenderers = originals;
            addedBoneRoots.AddRange(replacementBones);
            materials.AddRange(surfaces.Values);
            materials.AddRange(outlineMaterials.Values);
            if (skipOutline != null) materials.Add(skipOutline);
            outlines.AddRange(replacementOutlines);
            foreach (var renderer in originalRenderers) renderer.enabled = false;
            Debug.Log($"WARDROBE_PART_BOUND {source.name} bones={physics.ActiveBoneCount} " +
                $"colliders={physics.ColliderCount} hair={physics.HairDriverCount} skirt={physics.SkirtDriverCount}");
            return true;
        }

        void BindBodyBones(GameObject replacement, SkinnedMeshRenderer[] skins, Transform skeleton,
                           List<GameObject> addedRoots, Transform[] partTransforms,
                           Dictionary<string, Transform> bones)
        {
            var actorBones = new Dictionary<string, Transform>();
            foreach (var bone in skeleton.GetComponentsInChildren<Transform>(true))
            {
                // The worn part's private bones are destroyed when the replacement is committed.
                if (!addedBoneRoots.Any(root => bone.IsChildOf(root.transform)))
                    actorBones.TryAdd(bone.name, bone);
            }
            var mapped = new Dictionary<Transform, Transform> { [replacement.transform] = skeleton };
            foreach (var source in partTransforms) bones.TryAdd(source.name, Bind(source));
            foreach (var skin in skins)
            {
                skin.bones = Array.ConvertAll(skin.bones, Bind);
                skin.rootBone = Bind(skin.rootBone);
            }

            Transform Bind(Transform source)
            {
                if (mapped.TryGetValue(source, out var bone)) return bone;
                var parent = Bind(source.parent);
                if (actorBones.TryGetValue(source.name, out var existing) && existing.parent == parent &&
                    !source.name.EndsWith("_S", StringComparison.Ordinal) &&
                    !source.name.EndsWith("_S_End", StringComparison.Ordinal))
                {
                    bone = existing;
                }
                else
                {
                    bone = new GameObject(source.name).transform;
                    bone.SetParent(parent, false);
                    bone.SetLocalPositionAndRotation(source.localPosition, source.localRotation);
                    bone.localScale = source.localScale;
                    if (actorBones.ContainsValue(parent)) addedRoots.Add(bone.gameObject);
                }
                mapped.Add(source, bone);
                return bone;
            }
        }

        static SkinnedMeshRenderer CreateOutline(SkinnedMeshRenderer skin, Material[] slots, bool hidden)
        {
            var outline = new GameObject("Outline_" + skin.name).AddComponent<SkinnedMeshRenderer>();
            outline.gameObject.layer = skin.gameObject.layer;
            outline.renderingLayerMask = skin.renderingLayerMask;
            outline.transform.SetParent(skin.transform, false);
            outline.sharedMesh = skin.sharedMesh;
            outline.bones = skin.bones;
            outline.rootBone = skin.rootBone;
            outline.localBounds = skin.localBounds;
            outline.sharedMaterials = slots;
            outline.quality = SkinQuality.Bone4;
            outline.updateWhenOffscreen = true;
            outline.forceRenderingOff = hidden;
            outline.shadowCastingMode = UnityEngine.Rendering.ShadowCastingMode.Off;
            return outline;
        }

        internal void Detach(bool restorePhysics = true)
        {
            if (restorePhysics && physics != null) physics.BindWardrobePart(Part, null, null);
            physics = null;
            foreach (var renderer in originalRenderers) if (renderer != null) renderer.enabled = true;
            originalRenderers = Array.Empty<SkinnedMeshRenderer>();
            if (instance != null)
            {
                instance.SetActive(false);
                UnityEngine.Object.Destroy(instance);
                instance = null;
            }
            foreach (var root in addedBoneRoots) DestroyBoneRoot(root);
            addedBoneRoots.Clear();
            foreach (var material in materials) UnityEngine.Object.Destroy(material);
            materials.Clear();
            outlines.Clear();
        }

        static void DestroyBoneRoot(GameObject root)
        {
            root.transform.SetParent(null, false);
            root.SetActive(false);
            UnityEngine.Object.Destroy(root);
        }

        internal void Clear()
        {
            Detach();
            if (bundle != null) bundle.Unload(true);
            bundle = null;
            prefab = null;
            profile = null;
            role = null;
            Id = "";
        }
    }
}
