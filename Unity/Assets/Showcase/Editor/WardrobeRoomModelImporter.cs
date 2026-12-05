using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEditor.AssetImporters;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Showcase.Editor
{
    [ScriptedImporter(3, "wardrobescene", 100)]
    public sealed class WardrobeRoomModelImporter : ScriptedImporter
    {
        const string ShaderPath = "Assets/Showcase/Shaders/WardrobeBakedRoom.shader";
        const string SourceMaterials = "Assets/ShowcaseWardrobeSource/NoonMaterials/";

        sealed class DrawBatch
        {
            public Material Material;
            public bool Curtain;
            public readonly List<Vector3> Positions = new();
            public readonly List<Vector3> Normals = new();
            public readonly List<Vector2> BakedUv = new();
            public readonly List<Vector2> OpacityUv = new();
            public readonly List<int> Indices = new();
        }

        public override void OnImportAsset(AssetImportContext context)
        {
            context.DependsOnSourceAsset(ShaderPath);
            var shader = AssetDatabase.LoadAssetAtPath<Shader>(ShaderPath);
            byte[] source = File.ReadAllBytes(context.assetPath);
            int jsonSize = BitConverter.ToInt32(source, 12);
            var document = JObject.Parse(Encoding.UTF8.GetString(source, 20, jsonSize));
            const string materialsPath = SourceMaterials + "NoonMaterials.json";
            context.DependsOnSourceAsset(materialsPath);
            var authored = JObject.Parse(File.ReadAllText(materialsPath));
            int binary = 28 + jsonSize;
            var root = new GameObject("Noon Dressing Room");
            var nodes = document["nodes"];
            var textures = new Dictionary<int, Texture2D>();
            var materials = new Dictionary<(int, int), Material>();
            var batches = new Dictionary<(Material, int), DrawBatch>();

            foreach (int node in document["scenes"][(int)document["scene"]]["nodes"].Values<int>())
                Visit(node, Matrix4x4.identity);

            int batchIndex = 0;
            foreach (var batch in batches.Values)
            {
                string name = $"Room surface {++batchIndex:00}";
                var mesh = new Mesh { name = name, indexFormat = batch.Positions.Count > 65535 ? IndexFormat.UInt32 : IndexFormat.UInt16 };
                mesh.SetVertices(batch.Positions);
                mesh.SetNormals(batch.Normals);
                mesh.SetUVs(0, batch.BakedUv);
                mesh.SetUVs(1, batch.OpacityUv);
                mesh.SetTriangles(batch.Indices, 0);
                mesh.UploadMeshData(true);
                context.AddObjectToAsset(name, mesh);
                var surface = new GameObject(name, typeof(MeshFilter), typeof(MeshRenderer));
                if (batch.Curtain)
                {
                    var curtain = new GameObject("Dressing booth curtain").transform;
                    curtain.SetParent(root.transform, false);
                    curtain.localPosition = Vector3.forward * mesh.bounds.max.z;
                    surface.transform.SetParent(curtain, false);
                    surface.transform.localPosition = -curtain.localPosition;
                }
                else
                {
                    surface.transform.SetParent(root.transform, false);
                }
                surface.GetComponent<MeshFilter>().sharedMesh = mesh;
                var renderer = surface.GetComponent<MeshRenderer>();
                renderer.sharedMaterial = batch.Material;
                renderer.shadowCastingMode = ShadowCastingMode.Off;
                renderer.lightProbeUsage = LightProbeUsage.Off;
                renderer.reflectionProbeUsage = ReflectionProbeUsage.BlendProbes;
            }
            context.AddObjectToAsset("Room", root);
            context.SetMainObject(root);

            void Visit(int nodeId, Matrix4x4 parent)
            {
                var node = nodes[nodeId];
                var rotation = node["rotation"]?.Values<float>();
                var transform = parent * Matrix4x4.TRS(ReadVector(node["translation"], Vector3.zero),
                    rotation == null ? Quaternion.identity : ReadRotation(rotation),
                    ReadVector(node["scale"], Vector3.one));
                if (node["mesh"] != null)
                    foreach (var primitive in document["meshes"][(int)node["mesh"]]["primitives"])
                        Append(primitive, transform, nodeId);
                if (node["children"] != null)
                    foreach (int child in node["children"].Values<int>()) Visit(child, transform);
            }

            void Append(JToken primitive, Matrix4x4 transform, int nodeId)
            {
                int sourceMaterialIndex = (int)primitive["material"];
                var surface = document["materials"][sourceMaterialIndex];
                string sourceName = ((string)surface["name"]).Split(" / ")[0];
                var original = authored["materials"][sourceName];
                var emissive = surface["emissiveTexture"];
                int baked = Image((int)emissive["index"]);
                bool lightmapped = ((string)surface["name"]).Contains(" / Baked ");
                int receiver = WardrobePlanarReflections.ReceiverForNode((string)nodes[nodeId]["name"]);
                string mode = (string)surface["alphaMode"] ?? "OPAQUE";
                float cutoff = (float?)surface["alphaCutoff"] ?? 0f;
                var materialKey = (sourceMaterialIndex, receiver);
                if (!materials.TryGetValue(materialKey, out var material))
                {
                    string materialName = $"{sourceName} ({(lightmapped ? "Lightmap" : "Probes")}) {materials.Count + 1:00}";
                    material = new Material(shader) { name = materialName };
                    if (lightmapped)
                    {
                        material.EnableKeyword("_WARDROBE_LIGHTMAPPED");
                        material.SetTexture("_RoomLightmap", GetSourceTexture((string)authored["lightmap"]));
                    }
                    else
                    {
                        material.SetTexture("_BaseMap", GetTexture(baked));
                    }
                    material.SetFloat("_IrradianceScale", (float)surface["extensions"]["KHR_materials_emissive_strength"]["emissiveStrength"]);
                    material.SetFloat("_WardrobePlanarReceiver", receiver);
                    ApplyTexture("_BaseMap", "_RoomAlbedo");
                    ApplyTexture("_BumpMap", "_RoomNormal");
                    ApplyTexture("_DefMap", "_RoomDefinition");
                    material.SetColor("_RoomBaseColor", ReadColor(original["colors"]["_BaseColor"]));
                    material.SetColor("_RoomEmissionColor", ReadColor(original["colors"]["_EmissionColor"]));
                    material.SetVector("_RoomSurface", new Vector4((float)original["floats"]["_Metallic"],
                        (float)original["floats"]["_Smoothness"], (float)original["floats"]["_BumpScale"],
                        (float)original["floats"]["_EnvironmentReflections"]));
                    if (mode == "MASK")
                    {
                        material.SetOverrideTag("RenderType", "TransparentCutout");
                        material.SetFloat("_Cutoff", cutoff);
                        material.renderQueue = (int)RenderQueue.AlphaTest;
                    }
                    if (mode == "BLEND")
                    {
                        material.SetOverrideTag("RenderType", "Transparent");
                        material.SetFloat("_SrcBlend", (float)BlendMode.SrcAlpha);
                        material.SetFloat("_DstBlend", (float)BlendMode.OneMinusSrcAlpha);
                        material.SetFloat("_ZWrite", 0);
                        material.renderQueue = (int)RenderQueue.Transparent;
                    }
                    materials.Add(materialKey, material);
                    context.AddObjectToAsset(materialName, material);

                    void ApplyTexture(string sourceName, string shaderName)
                    {
                        var texture = original["textures"][sourceName];
                        material.SetTexture(shaderName, GetSourceTexture((string)texture["file"]));
                        material.SetTextureScale(shaderName, ReadVector2(texture["scale"]));
                        material.SetTextureOffset(shaderName, ReadVector2(texture["offset"]));
                    }
                }

                // Transparent props have separate bounds so URP can sort them with the actor's face and hair.
                bool curtain = (string)nodes[nodeId]["name"] == "Geo_curtain";
                var key = (material, mode == "BLEND" || curtain ? nodeId : -1);
                if (!batches.TryGetValue(key, out var batch))
                    batches.Add(key, batch = new DrawBatch { Material = material, Curtain = curtain });
                var attributes = primitive["attributes"];
                int position = Offset((int)attributes["POSITION"], out int vertexCount);
                int normal = Offset((int)attributes["NORMAL"], out _);
                var normalTransform = transform.inverse.transpose;
                int bakedUv = Offset((int)attributes[lightmapped ? "TEXCOORD_2" : $"TEXCOORD_{(int)emissive["texCoord"]}"], out _);
                int opacityUv = Offset((int)attributes["TEXCOORD_0"], out _);
                int vertexStart = batch.Positions.Count;
                for (int vertex = 0; vertex < vertexCount; vertex++)
                {
                    int offset = position + 3 * sizeof(float) * vertex;
                    Vector3 coordinates = transform.MultiplyPoint3x4(new Vector3(Float(offset), Float(offset + 4), Float(offset + 8)));
                    batch.Positions.Add(new Vector3(-coordinates.x, coordinates.y, coordinates.z));
                    int normalOffset = normal + 3 * sizeof(float) * vertex;
                    var direction = normalTransform.MultiplyVector(new Vector3(Float(normalOffset), Float(normalOffset + 4), Float(normalOffset + 8)));
                    batch.Normals.Add(new Vector3(-direction.x, direction.y, direction.z).normalized);
                    batch.BakedUv.Add(ReadUv(bakedUv + 8 * vertex));
                    batch.OpacityUv.Add(ReadUv(opacityUv + 8 * vertex));
                }
                int indexStart = Offset((int)primitive["indices"], out int count);
                bool reverse = transform.determinant >= 0f;
                for (int index = 0; index < count; index += 3)
                {
                    batch.Indices.Add(vertexStart + BitConverter.ToUInt16(source, indexStart + index * 2));
                    batch.Indices.Add(vertexStart + BitConverter.ToUInt16(source, indexStart + (index + (reverse ? 2 : 1)) * 2));
                    batch.Indices.Add(vertexStart + BitConverter.ToUInt16(source, indexStart + (index + (reverse ? 1 : 2)) * 2));
                }
            }

            Texture2D GetSourceTexture(string name)
            {
                string path = SourceMaterials + name;
                context.DependsOnArtifact(path);
                var result = AssetDatabase.LoadAssetAtPath<Texture2D>(path);
                if (result == null) throw new InvalidDataException($"Could not load authored room texture {path}.");
                return result;
            }

            Texture2D GetTexture(int index)
            {
                if (textures.TryGetValue(index, out var result)) return result;
                var image = document["images"][index];
                var view = document["bufferViews"][(int)image["bufferView"]];
                var pixels = new byte[(int)view["byteLength"]];
                Buffer.BlockCopy(source, binary + ((int?)view["byteOffset"] ?? 0), pixels, 0, pixels.Length);
                string name = $"Room texture {index + 1:00}";
                result = new Texture2D(2, 2, TextureFormat.RGBA32, true) { name = name };
                if (!result.LoadImage(pixels)) throw new InvalidDataException($"Could not load {name}.");
                result.wrapMode = index == 0 || index == 2 ? TextureWrapMode.Clamp : TextureWrapMode.Repeat;
                result.filterMode = FilterMode.Trilinear;
                var compression = context.selectedBuildTarget == BuildTarget.Android ? TextureFormat.ASTC_6x6 : TextureFormat.DXT5;
                EditorUtility.CompressTexture(result, compression, TextureCompressionQuality.Normal);
                result.Apply(false, true);
                context.AddObjectToAsset(name, result);
                textures.Add(index, result);
                return result;
            }

            int Image(int index) => (int)document["textures"][index]["source"];
            float Float(int offset) => BitConverter.ToSingle(source, offset);
            Vector2 ReadUv(int offset) => new(Float(offset), 1f - Float(offset + 4));

            int Offset(int index, out int count)
            {
                var accessor = document["accessors"][index];
                var view = document["bufferViews"][(int)accessor["bufferView"]];
                count = (int)accessor["count"];
                return binary + ((int?)view["byteOffset"] ?? 0) + ((int?)accessor["byteOffset"] ?? 0);
            }
        }

        static Vector3 ReadVector(JToken token, Vector3 fallback) => token == null ? fallback :
            new Vector3((float)token[0], (float)token[1], (float)token[2]);

        static Vector2 ReadVector2(JToken token) => new((float)token["x"], (float)token["y"]);

        static Color ReadColor(JToken token) => new((float)token["r"], (float)token["g"], (float)token["b"], (float)token["a"]);

        static Quaternion ReadRotation(IEnumerable<float> values)
        {
            var rotation = new List<float>(values);
            return new Quaternion(rotation[0], rotation[1], rotation[2], rotation[3]);
        }
    }

    sealed class WardrobeRoomTextureImporter : AssetPostprocessor
    {
        void OnPreprocessTexture()
        {
            const string folder = "Assets/ShowcaseWardrobeSource/NoonMaterials/";
            if (!assetPath.StartsWith(folder, StringComparison.Ordinal)) return;
            var texture = (TextureImporter)assetImporter;
            texture.sRGBTexture = !Path.GetFileName(assetPath).StartsWith("Linear-", StringComparison.Ordinal);
            texture.alphaIsTransparency = false;
            texture.mipmapEnabled = true;
            texture.anisoLevel = 3;
            if (Path.GetFileName(assetPath).StartsWith("Color-Lightmap-", StringComparison.Ordinal))
            {
                texture.wrapMode = TextureWrapMode.Clamp;
                texture.textureCompression = TextureImporterCompression.Uncompressed;
                return;
            }
            var settings = texture.GetPlatformTextureSettings("Android");
            settings.overridden = true;
            settings.format = TextureImporterFormat.ASTC_6x6;
            texture.SetPlatformTextureSettings(settings);
        }
    }
}
