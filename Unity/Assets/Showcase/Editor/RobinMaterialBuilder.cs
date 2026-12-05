using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Showcase.Editor
{
    /// <summary>Maps this external avatar's documented diffuse slots to the current Campus display style.</summary>
    public static class RobinMaterialBuilder
    {
        const string SourceFolder = "Assets/ExternalAvatars/Robin/Source";
        const string ReferenceFolder = "Assets/ShowcaseGenerated/fktn-casl-0000";
        const string ActorShader = "Campus/ShowcaseActor";
        const string OutlineShader = "Campus/ShowcaseOutline";

        sealed class TextureInfo
        {
            public string path, sha256;
            public Texture2D texture;
            public int width, height, alphaMinimum = 255, alphaMaximum;
            public long transparentPixels, opaquePixels, intermediatePixels;
        }

        sealed class AdaptedMaterial
        {
            public string sourceName, sourcePath, sourceSha256;
            public JObject source;
            public TextureInfo diffuse;
            public Material material, outline;
            public bool isFace, isEye, isEyebrows;
        }

        /// <summary>
        /// Clones generated assets only. Source FBX meshes, source PNG pixels, and original Campus shaders stay intact.
        /// The caller saves the assembled root as its own prefab after motion and physics setup.
        /// </summary>
        public static void Build(GameObject root, string outputFolder)
        {
            if (root == null) throw new ArgumentNullException(nameof(root));
            if (string.IsNullOrEmpty(outputFolder) || !outputFolder.StartsWith("Assets/", StringComparison.Ordinal))
                throw new ArgumentException("The generated Robin folder must be inside Assets.", nameof(outputFolder));
            var actor = Shader.Find(ActorShader);
            var outlineShader = Shader.Find(OutlineShader);
            if (actor == null || outlineShader == null) throw new InvalidOperationException("Campus display shaders are unavailable.");
            Directory.CreateDirectory(outputFolder + "/Materials");
            Directory.CreateDirectory(outputFolder + "/Meshes");
            AssetDatabase.Refresh();

            var sources = Directory.GetFiles(SourceFolder + "/Materials", "*.json")
                .ToDictionary(p => Path.GetFileNameWithoutExtension(p), p => JObject.Parse(File.ReadAllText(p)), StringComparer.Ordinal);
            var textures = new Dictionary<string, TextureInfo>(StringComparer.Ordinal);
            var materials = new Dictionary<string, AdaptedMaterial>(StringComparer.Ordinal);
            var renderers = root.GetComponentsInChildren<SkinnedMeshRenderer>(true)
                .Where(r => !r.name.StartsWith("Outline_", StringComparison.Ordinal)).ToArray();
            var meshRows = new List<object>();
            var hidden = new List<object>();
            var separatedEffects = new List<object>();
            var referenceRamp = FindReferenceRamp();

            foreach (var renderer in renderers)
            {
                if (renderer.name.IndexOf("HairShadow", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    renderer.gameObject.SetActive(false);
                    hidden.Add(new { renderer = renderer.name, reason = "Source shadow-only helper; its original shadow shader/receiver system is absent from this archive." });
                    continue;
                }
                var sourceMesh = renderer.sharedMesh;
                if (sourceMesh == null) throw new InvalidDataException("Robin renderer has no mesh: " + renderer.name);
                if (renderer.sharedMaterials.Length != sourceMesh.subMeshCount)
                    throw new InvalidDataException("Robin material/submesh count differs: " + renderer.name);
                var mapped = new AdaptedMaterial[sourceMesh.subMeshCount];
                for (int slot = 0; slot < mapped.Length; ++slot)
                {
                    var sourceMaterial = renderer.sharedMaterials[slot];
                    if (sourceMaterial == null) throw new InvalidDataException("Robin material slot is empty: " + renderer.name + "/" + slot);
                    string name = sourceMaterial.name.Replace(" (Instance)", "");
                    if (!materials.TryGetValue(name, out mapped[slot]))
                    {
                        if (!sources.TryGetValue(name, out var data)) throw new InvalidDataException("Unmapped Robin material: " + name);
                        mapped[slot] = MakeMaterial(name, data, actor, outlineShader, referenceRamp, outputFolder, textures);
                        materials.Add(name, mapped[slot]);
                    }
                }

                string sourceAsset = AssetDatabase.GetAssetPath(sourceMesh);
                var sourceColors = sourceMesh.colors32;
                var clone = UnityEngine.Object.Instantiate(sourceMesh);
                clone.name = sourceMesh.name + "_CampusPacked";
                var eyeShadow = SeparateUnsupportedEyeShadow(renderer.name, sourceMesh, clone, mapped, outputFolder);
                if (eyeShadow != null) separatedEffects.Add(eyeShadow);
                var colors = GeneratePackedColors(sourceMesh, mapped);
                clone.colors32 = colors;
                clone = Save(clone, outputFolder + "/Meshes/" + Safe(renderer.name) + "_Campus.asset");
                if (clone.vertexCount != sourceMesh.vertexCount || clone.blendShapeCount != sourceMesh.blendShapeCount ||
                    clone.bindposes.Length != sourceMesh.bindposes.Length)
                    throw new InvalidDataException("Robin mesh clone changed its skinning or blendshape counts: " + renderer.name);
                renderer.sharedMesh = clone;
                renderer.sharedMaterials = mapped.Select(m => m.material).ToArray();
                renderer.shadowCastingMode = ShadowCastingMode.Off;
                renderer.receiveShadows = false;
                renderer.updateWhenOffscreen = true;

                var outlinedSlots = Enumerable.Range(0, mapped.Length)
                    .Where(slot => !mapped[slot].isEye && !mapped[slot].isEyebrows).ToArray();
                string outlinePath = null;
                if (outlinedSlots.Length > 0)
                {
                    var outlineMesh = UnityEngine.Object.Instantiate(clone);
                    outlineMesh.name = sourceMesh.name + "_CampusOutline";
                    var triangles = outlinedSlots.Select(slot => clone.GetTriangles(slot)).ToArray();
                    outlineMesh.subMeshCount = triangles.Length;
                    for (int i = 0; i < triangles.Length; ++i) outlineMesh.SetTriangles(triangles[i], i, false);
                    outlineMesh.bounds = clone.bounds;
                    outlinePath = outputFolder + "/Meshes/" + Safe(renderer.name) + "_Outline.asset";
                    outlineMesh = Save(outlineMesh, outlinePath);
                    var existing = renderer.transform.Find("Outline_" + renderer.name);
                    if (existing != null) UnityEngine.Object.DestroyImmediate(existing.gameObject);
                    var outline = new GameObject("Outline_" + renderer.name).AddComponent<SkinnedMeshRenderer>();
                    outline.transform.SetParent(renderer.transform, false);
                    outline.sharedMesh = outlineMesh;
                    outline.sharedMaterials = outlinedSlots.Select(slot => mapped[slot].outline).ToArray();
                    outline.bones = renderer.bones;
                    outline.rootBone = renderer.rootBone;
                    outline.quality = renderer.quality;
                    outline.localBounds = renderer.localBounds;
                    outline.updateWhenOffscreen = true;
                    outline.shadowCastingMode = ShadowCastingMode.Off;
                    outline.receiveShadows = false;
                    for (int shape = 0; shape < sourceMesh.blendShapeCount; ++shape)
                        outline.SetBlendShapeWeight(shape, renderer.GetBlendShapeWeight(shape));
                }
                meshRows.Add(new
                {
                    renderer = renderer.name, sourceAsset, sourceMesh = sourceMesh.name,
                    sourceAssetSha256 = File.Exists(sourceAsset) ? HashFile(sourceAsset) : null,
                    vertices = sourceMesh.vertexCount, submeshes = sourceMesh.subMeshCount,
                    sourceTriangles = Enumerable.Range(0, sourceMesh.subMeshCount).Sum(i => sourceMesh.GetTriangles(i).Length / 3),
                    visibleTriangles = Enumerable.Range(0, clone.subMeshCount).Sum(i => clone.GetTriangles(i).Length / 3),
                    blendShapes = sourceMesh.blendShapeCount, bonePalette = renderer.bones.Length,
                    sourceColorCount = sourceColors.Length, sourceColorSha256 = HashColors(sourceColors),
                    generatedColorSha256 = HashColors(colors), generatedMesh = AssetDatabase.GetAssetPath(clone),
                    outlinedSlots, outlineMesh = outlinePath,
                    normalsRecalculated = false, weightsChanged = false, uvChanged = false,
                    blendShapeFramesRetainedByMeshClone = true
                });
            }

            var report = new
            {
                schema = 1, shader = ActorShader, outlineShader = OutlineShader,
                approach = "External diffuse textures use the current Campus lighting/ramp style. This is a style adapter, not reconstruction of the source game's packed texture shader.",
                sourceFbx = SourceFolder + "/Robin.fbx", sourceFbxSha256 = HashFile(SourceFolder + "/Robin.fbx"),
                originalCampusShadersModified = false,
                sourceVertexColorsPreservedInFbx = true,
                packedColorEncoding = new
                {
                    rgb = "R high/low nibbles and G high nibble store outline RGB; B low nibble stores width; B high nibble is zero clip bias.",
                    alpha = "High nibble 6 is the explicit rim mask; low nibble 0 is the unused RampAdd row.",
                    outlineColor = "Quantized clamp(0.08 + 0.16 * sampled diffuse RGB), an explicit external-style adaptation.",
                    bodyWidthNibble = 12, faceWidthNibble = 6
                },
                referenceRamp = referenceRamp != null ? AssetDatabase.GetAssetPath(referenceRamp) : null,
                materials = materials.Values.Select(m => new
                {
                    m.sourceName, m.sourcePath, m.sourceSha256,
                    diffuse = m.diffuse.path, material = AssetDatabase.GetAssetPath(m.material),
                    shaderType = m.material.GetFloat("_ShaderType"), cull = m.material.GetFloat("_Cull"),
                    srcBlend = m.material.GetFloat("_SrcBlend"), dstBlend = m.material.GetFloat("_DstBlend"),
                    zWrite = m.material.GetFloat("_ZWrite"), queue = m.material.renderQueue,
                    alphaClip = m.material.GetFloat("_AlphaClip"),
                    useDef = m.material.GetFloat("_UseDefMap"), useShade = m.material.GetFloat("_UseShadeMap"),
                    useRamp = m.material.GetFloat("_UseRampMap"),
                    unusedSourceTextureReferences = ((JObject)m.source["m_SavedProperties"]["m_TexEnvs"])
                        .Properties().Where(p => p.Name != "_MainTex" && !(bool)p.Value["m_Texture"]["IsNull"])
                        .Select(p => new { field = p.Name, name = (string)p.Value["m_Texture"]["Name"], reason = "Source-specific packed/MatCap semantics are not verified by this external Campus style adapter." })
                }),
                textures = textures.Values.Select(t => new
                {
                    t.path, t.sha256, t.width, t.height, t.alphaMinimum, t.alphaMaximum,
                    t.transparentPixels, t.opaquePixels, t.intermediatePixels,
                    alphaPreserved = true, srgb = true
                }),
                meshes = meshRows, hiddenHelpers = hidden, separatedSourceEffects = separatedEffects,
                alphaPolicy = "Body and weapon maps have alpha 254..255 and stay opaque, including Body_2_T. Eye/eyebrow surfaces retain premultiplied source-alpha blending. No transparency is inferred from the _T suffix.",
                expressionRequirement = "External facial animation must drive the cloned Outline_ face renderer's blendshapes as well as the source face renderer."
            };
            AssetDatabase.SaveAssets();
            Directory.CreateDirectory("BuildReports/RobinTrial");
            File.WriteAllText("BuildReports/RobinTrial/materials.json", JsonConvert.SerializeObject(report, Formatting.Indented));
            Debug.Log("ROBIN_MATERIALS_READY slots=" + materials.Count + " meshes=" + meshRows.Count + " hiddenHelpers=" + hidden.Count);
        }

        static AdaptedMaterial MakeMaterial(string name, JObject data, Shader shader, Shader outlineShader,
            Texture2D referenceRamp, string folder, Dictionary<string, TextureInfo> textures)
        {
            var properties = data["m_SavedProperties"];
            var diffuseRef = properties["m_TexEnvs"]["_MainTex"]["m_Texture"];
            string textureName = (string)diffuseRef["Name"];
            if ((bool)diffuseRef["IsNull"] || string.IsNullOrEmpty(textureName))
                throw new InvalidDataException("Robin material has no resolved diffuse texture: " + name);
            string texturePath = SourceFolder + "/" + textureName + ".png";
            if (!textures.TryGetValue(texturePath, out var texture))
            {
                texture = ReadTexture(texturePath); textures.Add(texturePath, texture);
            }
            bool face = name.IndexOf("_Face_", StringComparison.OrdinalIgnoreCase) >= 0;
            bool eye = name.IndexOf("_Eye_", StringComparison.OrdinalIgnoreCase) >= 0;
            bool eyebrows = name.IndexOf("_Eyebrows_", StringComparison.OrdinalIgnoreCase) >= 0;
            var material = new Material(shader) { name = name + "_Campus" };
            material.SetTexture("_BaseMap", texture.texture);
            material.SetColor("_BaseColor", ReadColor(properties["m_Colors"]["_Color"], Color.white));
            material.SetVector("_MultiplyColor", Vector4.one);
            material.SetFloat("_ShaderType", face ? 9 : eye ? 4 : 0);
            material.SetFloat("_UseShadeMap", 0); material.SetFloat("_UseDefMap", 0);
            material.SetFloat("_UseRampAdd", 0); material.SetFloat("_UseHighlight", 0); material.SetFloat("_HairFade", 0);
            // This external face has no compatible DefMap. Enable the existing type-9 bilateral
            // light treatment explicitly, so the body's normal ramp does not paint a dark nose island.
            material.SetVector("_DefValue", new Vector4(.5f, 0, face ? 1 : 0, 0));
            material.SetFloat("_UseRampMap", referenceRamp != null && !eye && !eyebrows ? 1 : 0);
            material.SetTexture("_RampMap", referenceRamp);
            material.SetFloat("_Cull", Number(properties["m_Floats"]["_Cull"], 2));
            material.SetFloat("_AlphaClip", 0);
            material.SetFloat("_SrcBlend", 1);
            material.SetFloat("_DstBlend", eye || eyebrows ? 10 : 0);
            material.SetFloat("_ZWrite", 1);
            material.renderQueue = eye ? 2501 : eyebrows ? 2502 : 2000;
            material.SetOverrideTag("RenderType", eye || eyebrows ? "Transparent" : "Opaque");
            material = Save(material, folder + "/Materials/" + Safe(name) + ".mat");
            var outline = new Material(outlineShader) { name = name + "_CampusOutline", renderQueue = 1999 };
            outline.SetFloat("_OutlineDepthBias", 0);
            outline.SetVector("_OutlineParam", new Vector4(.1f, .2f, 1, 1));
            outline = Save(outline, folder + "/Materials/" + Safe(name) + "_Outline.mat");
            string sourcePath = SourceFolder + "/Materials/" + name + ".json";
            return new AdaptedMaterial
            {
                sourceName = name, sourcePath = sourcePath, sourceSha256 = HashFile(sourcePath),
                source = data, diffuse = texture, material = material, outline = outline,
                isFace = face, isEye = eye, isEyebrows = eyebrows
            };
        }

        static TextureInfo ReadTexture(string path)
        {
            if (!File.Exists(path)) throw new FileNotFoundException("Robin diffuse texture is missing.", path);
            var importer = AssetImporter.GetAtPath(path) as TextureImporter;
            if (importer == null) throw new InvalidDataException("Robin diffuse texture importer is missing: " + path);
            importer.textureType = TextureImporterType.Default;
            importer.sRGBTexture = true;
            importer.alphaSource = TextureImporterAlphaSource.FromInput;
            importer.alphaIsTransparency = false;
            importer.isReadable = true;
            importer.mipmapEnabled = true;
            importer.wrapMode = TextureWrapMode.Repeat;
            importer.filterMode = FilterMode.Bilinear;
            importer.maxTextureSize = 2048;
            importer.npotScale = TextureImporterNPOTScale.None;
            importer.textureCompression = TextureImporterCompression.Uncompressed;
            importer.SaveAndReimport();
            var image = AssetDatabase.LoadAssetAtPath<Texture2D>(path);
            if (image == null) throw new InvalidDataException("Robin diffuse texture failed to load: " + path);
            var result = new TextureInfo { path = path, sha256 = HashFile(path), texture = image, width = image.width, height = image.height };
            foreach (var pixel in image.GetPixels32())
            {
                result.alphaMinimum = Math.Min(result.alphaMinimum, pixel.a); result.alphaMaximum = Math.Max(result.alphaMaximum, pixel.a);
                if (pixel.a == 0) result.transparentPixels++; else if (pixel.a == 255) result.opaquePixels++; else result.intermediatePixels++;
            }
            return result;
        }

        static object SeparateUnsupportedEyeShadow(string renderer, Mesh source, Mesh visible,
            AdaptedMaterial[] materials, string folder)
        {
            if (renderer != "Robin_Face") return null;
            var eyeSlots = Enumerable.Range(0, materials.Length).Where(i => materials[i].isEye).ToArray();
            if (eyeSlots.Length != 1) throw new InvalidDataException("Robin face must have one identified source Eye slot.");
            int slot = eyeSlots[0];
            var colors = source.colors32;
            var uv = source.uv;
            if (colors.Length != source.vertexCount || uv.Length != source.vertexCount)
                throw new InvalidDataException("Robin eye-shadow classification needs the original vertex colors and UV0.");

            // This source effect uses byte-sized category tags, unlike Campus's packed outline colors.
            // The two broad blue caps are G=3 with upper/lower R=1/2. Normal iris vertices are R=255,G=0.
            // Their original shader is absent, so retain the effect separately instead of drawing it as opaque diffuse.
            var effectVertices = new HashSet<int>(source.GetTriangles(slot).Distinct().Where(i =>
                colors[i].g == 3 && (colors[i].r == 1 || colors[i].r == 2) && colors[i].b == 0 && colors[i].a == 255));
            if (effectVertices.Count != 34 || effectVertices.Any(i => uv[i].x < .46f || uv[i].x > .49f ||
                uv[i].y < .148f || uv[i].y > .156f))
                throw new InvalidDataException("Robin eye-shadow source tags/UVs differ from the inspected 34-vertex helper; review this source revision.");
            var original = source.GetTriangles(slot);
            var retained = new List<int>();
            var isolated = new List<int>();
            for (int t = 0; t < original.Length; t += 3)
            {
                int count = (effectVertices.Contains(original[t]) ? 1 : 0) +
                    (effectVertices.Contains(original[t + 1]) ? 1 : 0) + (effectVertices.Contains(original[t + 2]) ? 1 : 0);
                if (count != 0 && count != 3) throw new InvalidDataException("Robin eye-shadow classification crossed an iris triangle.");
                var destination = count == 3 ? isolated : retained;
                destination.Add(original[t]); destination.Add(original[t + 1]); destination.Add(original[t + 2]);
            }
            if (isolated.Count != 90 || isolated.Distinct().Count() != 34)
                throw new InvalidDataException("Robin eye-shadow helper must contain exactly 30 triangles and 34 vertices.");
            visible.SetTriangles(retained, slot, false);
            var helper = UnityEngine.Object.Instantiate(source);
            helper.name = "Robin_Face_SourceEyeShadowHelper";
            helper.subMeshCount = 1;
            helper.SetTriangles(isolated, 0, false);
            string path = folder + "/Meshes/Robin_Face_SourceEyeShadowHelper.asset";
            Save(helper, path);
            return new
            {
                renderer, sourceSlot = slot, sourceMaterial = materials[slot].sourceName,
                sourceVertexCategory = "G=3; R=1 or 2; B=0; A=255 (UNorm8 bytes)",
                uvGuard = "U=.46..49; V=.148..156",
                vertices = effectVertices.Count, triangles = isolated.Count / 3, helperMesh = path,
                sourceChannelsRetainedInHelper = true, instantiatedInDisplay = false,
                reason = "Source eye-shadow effect shader is not supplied. Its two tagged caps otherwise render as opaque blue blocks. Iris, eye highlights, eyelids and source FBX stay intact."
            };
        }

        static Color32[] GeneratePackedColors(Mesh mesh, AdaptedMaterial[] materials)
        {
            var uv = mesh.uv;
            if (uv.Length != mesh.vertexCount) throw new InvalidDataException("Robin mesh has no complete UV0 array: " + mesh.name);
            var colors = Enumerable.Repeat(new Color32(0x21, 0x20, 12, 0x60), mesh.vertexCount).ToArray();
            for (int sub = 0; sub < mesh.subMeshCount; ++sub)
            {
                var material = materials[sub];
                foreach (int index in mesh.GetIndices(sub))
                {
                    var diffuse = material.diffuse.texture.GetPixelBilinear(uv[index].x, uv[index].y);
                    int r = Nibble(.08f + diffuse.r * .16f), g = Nibble(.08f + diffuse.g * .16f), b = Nibble(.08f + diffuse.b * .16f);
                    colors[index] = new Color32((byte)((r << 4) | g), (byte)(b << 4), (byte)(material.isFace ? 6 : 12), 0x60);
                }
            }
            return colors;
        }

        static Texture2D FindReferenceRamp()
        {
            foreach (string guid in AssetDatabase.FindAssets("t:Material", new[] { ReferenceFolder }).OrderBy(g => AssetDatabase.GUIDToAssetPath(g), StringComparer.Ordinal))
            {
                var material = AssetDatabase.LoadAssetAtPath<Material>(AssetDatabase.GUIDToAssetPath(guid));
                if (material != null && material.shader != null && material.shader.name == ActorShader &&
                    material.HasProperty("_UseRampMap") && material.GetFloat("_UseRampMap") > .5f &&
                    material.HasProperty("_ShaderType") && Mathf.Abs(material.GetFloat("_ShaderType")) < .1f)
                {
                    var ramp = material.GetTexture("_RampMap") as Texture2D;
                    if (ramp != null) return ramp;
                }
            }
            return null;
        }

        static Color ReadColor(JToken token, Color fallback) => token == null ? fallback : new Color((float)token["r"], (float)token["g"], (float)token["b"], (float)token["a"]);
        static float Number(JToken token, float fallback) => token == null ? fallback : (float)token;
        static int Nibble(float value) => Mathf.Clamp(Mathf.RoundToInt(Mathf.Clamp01(value) * 15), 0, 15);
        static string Safe(string name) => string.Concat(name.Select(c => char.IsLetterOrDigit(c) || c == '_' || c == '-' ? c : '_'));
        static T Save<T>(T value, string path) where T : UnityEngine.Object
        {
            var existing = AssetDatabase.LoadAssetAtPath<T>(path);
            if (existing == null) { AssetDatabase.CreateAsset(value, path); return value; }
            EditorUtility.CopySerialized(value, existing); UnityEngine.Object.DestroyImmediate(value); return existing;
        }
        static string HashFile(string path)
        {
            using (var sha = SHA256.Create()) using (var stream = File.OpenRead(path)) return Hex(sha.ComputeHash(stream));
        }
        static string HashColors(Color32[] colors)
        {
            var bytes = new byte[colors.Length * 4];
            for (int i = 0; i < colors.Length; ++i) { bytes[i * 4] = colors[i].r; bytes[i * 4 + 1] = colors[i].g; bytes[i * 4 + 2] = colors[i].b; bytes[i * 4 + 3] = colors[i].a; }
            using (var sha = SHA256.Create()) return Hex(sha.ComputeHash(bytes));
        }
        static string Hex(byte[] bytes) => BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant();
    }
}
