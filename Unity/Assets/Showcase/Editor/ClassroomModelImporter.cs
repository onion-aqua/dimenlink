using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEditor.AssetImporters;
using UnityEngine;
using UnityEngine.Rendering;
using PlaneDefinition = Campus.Showcase.WardrobePlanarReflections.PlaneDefinition;

namespace Campus.Showcase.Editor
{
    [ScriptedImporter(12, "classroomscene", 100)]
    public sealed class ClassroomModelImporter : ScriptedImporter
    {
        const string ShaderPath = "Assets/Showcase/Shaders/ClassroomSurface.shader";
        const string SkyboxShaderPath = "Assets/Showcase/Shaders/ClassroomSkybox.shader";
        const string CloudShaderPath = "Assets/Showcase/Shaders/ClassroomCloud.shader";
        const string Source = "Assets/ShowcaseClassroomSource/";
        const string CharacterProbes = "Assets/ShowcaseGenerated/Wardrobe/NoonReflection";
        const float SurfaceTolerance = .0005f;
        static readonly Vector3 FloorMin = new(-4.4f, -.1f, -4.55f);
        static readonly Vector3 FloorMax = new(6.3f, 0f, 4.725f);

        sealed class Surface
        {
            public Material Material;
            public int ColorUv;
            public bool ReflectsEnvironment;
            public bool MovesInWind;
        }

        sealed class Batch
        {
            public readonly List<Vector3> Positions = new();
            public readonly List<Vector3> Normals = new();
            public readonly List<Vector2> Colors = new();
            public readonly List<Vector2> Opacities = new();
            public readonly List<Vector2> WindWeights = new();
            public readonly List<int> Indices = new();
        }

        public override void OnImportAsset(AssetImportContext context)
        {
            context.DependsOnSourceAsset(ShaderPath);
            var shader = AssetDatabase.LoadAssetAtPath<Shader>(ShaderPath);
            byte[] source = File.ReadAllBytes(context.assetPath);
            int jsonLength = BitConverter.ToInt32(source, 12);
            var document = JObject.Parse(Encoding.UTF8.GetString(source, 20, jsonLength));
            int binary = 28 + jsonLength;
            string scene = Path.GetFileNameWithoutExtension(context.assetPath);
            string classroomPeriod = scene switch
            {
                "ClassroomNoon" => "Noon",
                "ClassroomEvening" => "Evening",
                "ClassroomNight" => "Night",
                _ => null
            };
            bool classroom = classroomPeriod != null;
            string sceneSource = Source + (classroomPeriod ?? scene) + "/";
            var renderSettings = ReadAsset<TextAsset>(sceneSource + "Render.json");
            var render = renderSettings != null ? JObject.Parse(renderSettings.text) : null;
            var wind = render?["wind"];
            var windMaterials = wind?["materials"]?.ToObject<HashSet<string>>();
            var materialSettings = ReadAsset<TextAsset>(sceneSource + "SurfaceMaterials.json");
            var authoredMaterials = materialSettings != null ? JObject.Parse(materialSettings.text)["materials"] : null;
            var layout = classroom ? null : ReadAsset<TextAsset>(sceneSource + "Navigation.json");
            if (!classroom && layout == null)
                throw new FileNotFoundException("Exploration layout is missing.", sceneSource + "Navigation.json");

            var root = new GameObject(scene);
            var obstacles = Child("Obstacles", root.transform);
            var textures = new Dictionary<int, Texture2D>();
            var materials = new Dictionary<(int material, int receiver), Surface>();
            var batches = new Dictionary<(int material, int receiver, int region), Batch>();
            var probeBounds = new List<Bounds>();
            if (render?["additionalProbes"] is JArray additional && additional.Count > 0)
            {
                AddProbeBounds(render["probe"]);
                foreach (var probe in additional) AddProbeBounds(probe);
            }
            var reflectionSurfaces = new Dictionary<string, (PlaneDefinition plane, float[] offsets)>(StringComparer.Ordinal);
            var lightmapVolume = render?["post"]?["VLLightmapVolume"];
            Color lightmapTint = lightmapVolume?["color"] is JObject lightmapColor ? ReadColor(lightmapColor) : Color.white;
            float lightmapIntensity = (float?)lightmapVolume?["intensity"] ?? 1f;
            float surfaceReflectionScale = (float?)lightmapVolume?["reflectionScale"] ?? 1f;

            if (render?["planarReflections"] is JArray reflections)
            {
                var planes = new PlaneDefinition[reflections.Count];
                for (int index = 0; index < planes.Length; index++)
                {
                    var item = reflections[index];
                    const int environmentLayer = 1, actorLayer = 4;
                    int renderingLayers = (int?)item["renderingLayerMask"] ??
                        ((bool?)item["actorOnly"] == true ? actorLayer : environmentLayer | actorLayer);
                    int reflectedLayers = renderingLayers & (environmentLayer | actorLayer);
                    var plane = new PlaneDefinition
                    {
                        Receiver = (int)item["receiver"],
                        ResolutionDivisor = (int)item["resolutionDivisor"],
                        ActorOnly = reflectedLayers == actorLayer,
                        EnvironmentOnly = reflectedLayers == environmentLayer,
                        Center = ReadVector(item["center"]),
                        Normal = ReadVector(item["normal"]),
                        Size = ReadVector(item["size"])
                    };
                    planes[index] = plane;
                    if (item["surfaces"] is JArray surfaces)
                    {
                        foreach (var surface in surfaces)
                            reflectionSurfaces.Add((string)surface["node"], (plane, surface["offsets"].ToObject<float[]>()));
                    }
                    else
                        reflectionSurfaces.Add((string)item["node"], (plane, new[] { (float)item["surfaceOffset"] }));
                }
                root.AddComponent<WardrobePlanarReflections>().Configure(planes);
            }

            if (classroom) AddClassroomLayout(root.transform, obstacles);
            else AddLayout(root.transform, obstacles, JObject.Parse(layout.text));

            foreach (int node in document["scenes"][(int)document["scene"]]["nodes"].Values<int>())
                Visit(node, Matrix4x4.identity, null);

            var floor = root.transform.Find("Floor").GetComponent<BoxCollider>();
            var collisionArea = new Bounds(floor.center, floor.size);
            collisionArea.Expand(new Vector3(1f, 0, 1f));
            var collisionVertices = new List<Vector3>();
            var collisionTriangles = new List<int>();
            foreach (var entry in batches)
            {
                string name = $"Surface {entry.Key.material:00} {entry.Key.region}";
                if (entry.Key.receiver != 0) name += $" reflection {entry.Key.receiver}";
                var batch = entry.Value;
                var material = GetSurface(entry.Key.material, entry.Key.receiver);
                if (!material.MovesInWind && material.Material.renderQueue <= (int)RenderQueue.Geometry)
                    AddCameraTriangles(batch, material.Material.GetFloat("_Cull") == (float)CullMode.Off);
                var mesh = new Mesh { name = name, indexFormat = batch.Positions.Count > 65535 ? IndexFormat.UInt32 : IndexFormat.UInt16 };
                mesh.SetVertices(batch.Positions);
                if (material.ReflectsEnvironment) mesh.SetNormals(batch.Normals);
                mesh.SetUVs(0, batch.Colors);
                mesh.SetUVs(1, batch.Opacities);
                if (material.MovesInWind) mesh.SetUVs(2, batch.WindWeights);
                mesh.SetTriangles(batch.Indices, 0);
                if (material.MovesInWind)
                {
                    var bounds = mesh.bounds;
                    bounds.Expand(1f);
                    mesh.bounds = bounds;
                }
                mesh.UploadMeshData(true);
                context.AddObjectToAsset(name, mesh);
                var surface = new GameObject(name, typeof(MeshFilter), typeof(MeshRenderer));
                surface.transform.SetParent(root.transform, false);
                surface.GetComponent<MeshFilter>().sharedMesh = mesh;
                var renderer = surface.GetComponent<MeshRenderer>();
                renderer.sharedMaterial = material.Material;
                renderer.shadowCastingMode = ShadowCastingMode.Off;
                renderer.lightProbeUsage = LightProbeUsage.Off;
                renderer.reflectionProbeUsage = material.ReflectsEnvironment ? ReflectionProbeUsage.BlendProbesAndSkybox : ReflectionProbeUsage.Off;
            }
            if (collisionTriangles.Count > 0)
            {
                const string name = "Camera Surfaces";
                var mesh = new Mesh { name = name, indexFormat = collisionVertices.Count > 65535 ? IndexFormat.UInt32 : IndexFormat.UInt16 };
                mesh.SetVertices(collisionVertices);
                mesh.SetTriangles(collisionTriangles, 0);
                context.AddObjectToAsset(name, mesh);
                Child(name, root.transform).gameObject.AddComponent<MeshCollider>().sharedMesh = mesh;
                mesh.UploadMeshData(true);
            }

            var reflection = ReadAsset<Cubemap>(sceneSource + "RoomCube.classroomtexture");
            var skyReflection = ReadAsset<Cubemap>(sceneSource + "SkyCube.classroomtexture");
            var actorReflection = ReadAsset<Cubemap>(CharacterProbes + "Actor.cubemap");
            var eyeReflection = ReadAsset<Cubemap>(CharacterProbes + "Eye.cubemap");
            var skybox = ReadSkybox(render?["sky"]);
            AddClouds();
            ClassroomClothImporter.Import(context, root.transform, sceneSource + "Cloth.json");
            root.AddComponent<ClassroomEnvironment>().Configure(renderSettings, reflection, actorReflection, eyeReflection, skyReflection, skybox);
            if (render?["additionalProbes"] is JArray probes)
                foreach (var probe in probes)
                {
                    var cube = ReadAsset<Cubemap>(sceneSource + (string)probe["texture"] + ".classroomtexture");
                    if (cube != null) AddProbe(root.transform, probe, cube);
                }
            context.AddObjectToAsset("Classroom", root);
            context.SetMainObject(root);

            void AddProbeBounds(JToken item)
            {
                if ((bool?)item?["enabled"] != true) return;
                probeBounds.Add(new Bounds(ProbeVector(item["position"]) + ProbeVector(item["m_BoxOffset"]),
                    ProbeVector(item["m_BoxSize"])));
            }

            int ProbeRegion(Matrix4x4 transform, JToken accessor)
            {
                Vector3 min = ReadVector(accessor["min"]), max = ReadVector(accessor["max"]);
                var center = transform.MultiplyPoint3x4((min + max) * .5f);
                center.x = -center.x;
                var half = (max - min) * .5f;
                var size = Abs(transform.MultiplyVector(Vector3.right * half.x)) +
                           Abs(transform.MultiplyVector(Vector3.up * half.y)) +
                           Abs(transform.MultiplyVector(Vector3.forward * half.z));
                var bounds = new Bounds(center, size * 2f);
                int mask = 0;
                for (int i = 0; i < probeBounds.Count; i++)
                    if (probeBounds[i].Intersects(bounds)) mask |= 1 << i;
                return -1 - mask;

                static Vector3 Abs(Vector3 v) => new(Mathf.Abs(v.x), Mathf.Abs(v.y), Mathf.Abs(v.z));
            }

            void AddClouds()
            {
                string name = (string)render?["cloud"];
                if (name == null || render["post"]?["VLCloud"] is not JObject settings) return;
                context.DependsOnSourceAsset(CloudShaderPath);
                var cloudShader = AssetDatabase.LoadAssetAtPath<Shader>(CloudShaderPath);
                var geometry = ReadAsset<TextAsset>(Source + "Clouds/" + name + ".json");
                var atlas = ReadAsset<Texture2D>(Source + "Clouds/" + name + ".classroomsky");
                if (cloudShader == null || geometry == null || atlas == null) return;
                var data = JObject.Parse(geometry.text);
                var parent = Child("Scene Clouds", root.transform);
                var layers = (JArray)data["layers"];
                for (int index = 0; index < layers.Count; index++)
                {
                    var layer = layers[index];
                    string layerName = (string)layer["name"];
                    var surface = Child($"Cloud {index} {layerName}", parent);
                    var mesh = new Mesh { name = surface.name };
                    var positions = new List<Vector3>();
                    foreach (var point in layer["positions"]) positions.Add(ReadVector(point));
                    mesh.SetVertices(positions);
                    var uv = new List<Vector2>();
                    foreach (var point in layer["uv"]) uv.Add(new Vector2((float)point[0], (float)point[1]));
                    mesh.SetUVs(0, uv);
                    mesh.SetTriangles(layer["triangles"].ToObject<int[]>(), 0);
                    mesh.UploadMeshData(true);
                    context.AddObjectToAsset($"Cloud mesh {index}", mesh);
                    surface.gameObject.AddComponent<MeshFilter>().sharedMesh = mesh;
                    var renderer = surface.gameObject.AddComponent<MeshRenderer>();
                    renderer.shadowCastingMode = ShadowCastingMode.Off;
                    renderer.receiveShadows = false;
                    renderer.lightProbeUsage = LightProbeUsage.Off;
                    renderer.reflectionProbeUsage = ReflectionProbeUsage.Off;
                    var material = new Material(cloudShader) { name = surface.name, renderQueue = 2850 - index };
                    material.SetTexture("_CloudMap", atlas);
                    material.SetColor("_CloudColor", ReadColor(data["tint"]) * ReadColor(settings["cloudEmissionColor"]));
                    material.SetVector("_CloudMotion", new Vector4((float)layer["speed"] * (float)settings["multiplySpeed"],
                        (float)settings["cloudOffsetY"], 0f, 0f));
                    renderer.sharedMaterial = material;
                    context.AddObjectToAsset($"Cloud material {index}", material);
                }
            }

            void AddCameraTriangles(Batch batch, bool doubleSided)
            {
                // Cameras stay within the floor footprint. Keep the actual solid surfaces above and below it.
                var minimum = collisionArea.min;
                var maximum = collisionArea.max;
                var remap = new int[batch.Positions.Count];
                for (int i = 0; i < batch.Indices.Count; i += 3)
                {
                    int a = batch.Indices[i], b = batch.Indices[i + 1], c = batch.Indices[i + 2];
                    var first = batch.Positions[a];
                    var second = batch.Positions[b];
                    var third = batch.Positions[c];
                    if ((first.y < minimum.y && second.y < minimum.y && third.y < minimum.y) ||
                        (first.x < minimum.x && second.x < minimum.x && third.x < minimum.x) ||
                        (first.x > maximum.x && second.x > maximum.x && third.x > maximum.x) ||
                        (first.z < minimum.z && second.z < minimum.z && third.z < minimum.z) ||
                        (first.z > maximum.z && second.z > maximum.z && third.z > maximum.z)) continue;
                    collisionTriangles.Add(UseVertex(a));
                    collisionTriangles.Add(UseVertex(b));
                    collisionTriangles.Add(UseVertex(c));
                    if (doubleSided)
                    {
                        collisionTriangles.Add(UseVertex(a));
                        collisionTriangles.Add(UseVertex(c));
                        collisionTriangles.Add(UseVertex(b));
                    }
                }

                int UseVertex(int index)
                {
                    if (remap[index] == 0)
                    {
                        collisionVertices.Add(batch.Positions[index]);
                        remap[index] = collisionVertices.Count;
                    }
                    return remap[index] - 1;
                }
            }

            T ReadAsset<T>(string path) where T : UnityEngine.Object
            {
                context.DependsOnArtifact(path);
                return AssetDatabase.LoadAssetAtPath<T>(path);
            }

            Material ReadSkybox(JToken sky)
            {
                if (sky == null) return null;
                Material material;
                string name = (string)sky["name"];
                if ((string)sky["texture"] is string textureName)
                {
                    var panorama = ReadAsset<Texture2D>(Source + "Panoramas/" + textureName + ".classroomsky");
                    if (panorama == null) return null;
                    context.DependsOnSourceAsset(SkyboxShaderPath);
                    material = new Material(AssetDatabase.LoadAssetAtPath<Shader>(SkyboxShaderPath)) { name = name };
                    material.SetTexture("_MainTex", panorama);
                    // Align the authored sky with the model's 180-degree orientation offset.
                    material.SetFloat("_Rotation", Mathf.Repeat((float)sky["rotation"] + 180f, 360f));
                    material.SetColor("_Tint", ReadColor(sky["tint"]));
                }
                else if ((string)sky["shader"] == "Skybox/Procedural")
                {
                    material = new Material(Shader.Find("Skybox/Procedural")) { name = name };
                    material.SetColor("_SkyTint", ReadColor(sky["tint"]));
                    if (sky["ground"] is JObject ground) material.SetColor("_GroundColor", ReadColor(ground));
                    material.SetFloat("_AtmosphereThickness", (float?)sky["atmosphere"] ?? 1f);
                    material.SetFloat("_SunSize", (float?)sky["sunSize"] ?? .04f);
                    material.SetFloat("_SunSizeConvergence", (float?)sky["sunConvergence"] ?? 5f);
                    int sunDisk = (int?)sky["sunDisk"] ?? 2;
                    material.SetFloat("_SunDisk", sunDisk);
                    material.EnableKeyword(sunDisk switch
                    {
                        0 => "_SUNDISK_NONE",
                        1 => "_SUNDISK_SIMPLE",
                        _ => "_SUNDISK_HIGH_QUALITY"
                    });
                }
                else return null;

                material.SetFloat("_Exposure", (float)sky["exposure"]);
                context.AddObjectToAsset("Skybox", material);
                return material;
            }

            void Visit(int nodeId, Matrix4x4 parent, Furniture furniture)
            {
                var node = document["nodes"][nodeId];
                string name = (string)node["name"] ?? "";
                Matrix4x4 transform = parent * LocalTransform(node);
                var blocker = classroom && furniture == null && IsFurniture(name) ? new Furniture(name) : null;
                var part = blocker ?? furniture;
                if (node["mesh"] != null)
                {
                    reflectionSurfaces.TryGetValue(name, out var receiver);
                    foreach (var primitive in document["meshes"][(int)node["mesh"]]["primitives"])
                        Append(nodeId, primitive, transform, part, receiver);
                }
                if (node["children"] != null)
                    foreach (int child in node["children"].Values<int>())
                        Visit(child, transform, part);
                if (blocker != null) blocker.Place(obstacles);
            }

            void Append(int nodeId, JToken primitive, Matrix4x4 transform, Furniture furniture,
                        (PlaneDefinition plane, float[] offsets) reflection)
            {
                int materialIndex = (int)primitive["material"];
                Surface surface = GetSurface(materialIndex, 0);
                var attributes = primitive["attributes"];
                int region = surface.Material.renderQueue == (int)RenderQueue.Transparent ? nodeId :
                    surface.ReflectsEnvironment && probeBounds.Count > 0
                        ? ProbeRegion(transform, document["accessors"][(int)attributes["POSITION"]]) : -1;
                int receiver = reflection.plane.Receiver;
                var batch = receiver == 0 ? GetBatch(materialIndex, 0, region) : new Batch();
                int position = Offset((int)attributes["POSITION"], out int vertexCount);
                int normal = surface.ReflectsEnvironment ? Offset((int)attributes["NORMAL"], out _) : 0;
                Matrix4x4 normalTransform = surface.ReflectsEnvironment ? transform.inverse.transpose : default;
                int colorUv = Offset((int)attributes[$"TEXCOORD_{surface.ColorUv}"], out _);
                int opacityUv = Offset((int)attributes["TEXCOORD_0"], out _);
                int first = batch.Positions.Count;
                for (int vertex = 0; vertex < vertexCount; vertex++)
                {
                    int offset = position + 12 * vertex;
                    Vector3 point = transform.MultiplyPoint3x4(new Vector3(Float(offset), Float(offset + 4), Float(offset + 8)));
                    point.x = -point.x;
                    batch.Positions.Add(point);
                    if (surface.ReflectsEnvironment)
                    {
                        int normalOffset = normal + 12 * vertex;
                        Vector3 direction = normalTransform.MultiplyVector(new Vector3(
                            Float(normalOffset), Float(normalOffset + 4), Float(normalOffset + 8)));
                        direction.x = -direction.x;
                        batch.Normals.Add(direction.normalized);
                    }
                    batch.Colors.Add(ReadUv(colorUv + 8 * vertex));
                    batch.Opacities.Add(ReadUv(opacityUv + 8 * vertex));
                    furniture?.Encapsulate(point);
                }

                if (surface.MovesInWind)
                {
                    float bottom = float.PositiveInfinity;
                    float top = float.NegativeInfinity;
                    for (int vertex = first; vertex < first + vertexCount; vertex++)
                    {
                        float height = batch.Positions[vertex].y;
                        bottom = Mathf.Min(bottom, height);
                        top = Mathf.Max(top, height);
                    }
                    // The baked GLB has no vertex colors. Keep the base of each plant anchored.
                    for (int vertex = first; vertex < first + vertexCount; vertex++)
                    {
                        float weight = Mathf.InverseLerp(bottom, top, batch.Positions[vertex].y);
                        batch.WindWeights.Add(new Vector2(weight * weight, 0f));
                    }
                }

                int indexAccessor = (int)primitive["indices"];
                int indexStart = Offset(indexAccessor, out int count);
                bool wideIndices = (int)document["accessors"][indexAccessor]["componentType"] == 5125;
                bool reverse = transform.determinant >= 0f;
                var reflected = receiver != 0 ? new List<int>() : null;
                for (int index = 0; index < count; index += 3)
                {
                    int a = first + Index(indexStart, index, wideIndices);
                    int b = first + Index(indexStart, index + (reverse ? 2 : 1), wideIndices);
                    int c = first + Index(indexStart, index + (reverse ? 1 : 2), wideIndices);
                    var indices = reflected != null && IsReflective(a) && IsReflective(b) && IsReflective(c)
                        ? reflected : batch.Indices;
                    indices.Add(a);
                    indices.Add(b);
                    indices.Add(c);
                }
                if (reflected != null)
                {
                    AddSubset(0, batch.Indices);
                    AddSubset(receiver, reflected);
                }

                bool IsReflective(int vertex)
                {
                    float distance = Vector3.Dot(batch.Positions[vertex] - reflection.plane.Center, reflection.plane.Normal);
                    foreach (float offset in reflection.offsets)
                        if (Mathf.Abs(distance - offset) < SurfaceTolerance) return true;
                    return false;
                }

                void AddSubset(int targetReceiver, List<int> indices)
                {
                    if (indices.Count == 0) return;
                    var destination = GetBatch(materialIndex, targetReceiver, region);
                    var remap = new Dictionary<int, int>();
                    foreach (int vertex in indices)
                    {
                        if (!remap.TryGetValue(vertex, out int mapped))
                        {
                            mapped = destination.Positions.Count;
                            remap.Add(vertex, mapped);
                            destination.Positions.Add(batch.Positions[vertex]);
                            if (targetReceiver == 0 && surface.ReflectsEnvironment)
                                destination.Normals.Add(batch.Normals[vertex]);
                            destination.Colors.Add(batch.Colors[vertex]);
                            destination.Opacities.Add(batch.Opacities[vertex]);
                            if (surface.MovesInWind) destination.WindWeights.Add(batch.WindWeights[vertex]);
                        }
                        destination.Indices.Add(mapped);
                    }
                }
            }

            Batch GetBatch(int material, int receiver, int region)
            {
                var key = (material, receiver, region);
                if (!batches.TryGetValue(key, out var batch)) batches.Add(key, batch = new Batch());
                return batch;
            }

            Surface GetSurface(int index, int receiver)
            {
                var key = (index, receiver);
                if (materials.TryGetValue(key, out var surface)) return surface;
                var sourceMaterial = document["materials"][index];
                var emissive = sourceMaterial["emissiveTexture"];
                var pigment = sourceMaterial["pbrMetallicRoughness"]?["baseColorTexture"];
                var factor = sourceMaterial["pbrMetallicRoughness"]?["baseColorFactor"];
                var mode = (string)sourceMaterial["alphaMode"];
                float opacity = (float?)factor?[3] ?? 1f;
                float strength = (float?)sourceMaterial["extensions"]?["KHR_materials_emissive_strength"]?["emissiveStrength"] ?? 1f;
                float bakedIntensity = strength * lightmapIntensity;
                Color scale = emissive != null
                    ? new Color(lightmapTint.r * bakedIntensity, lightmapTint.g * bakedIntensity,
                        lightmapTint.b * bakedIntensity, opacity)
                    : new Color((float?)factor?[0] ?? 1f, (float?)factor?[1] ?? 1f, (float?)factor?[2] ?? 1f, opacity);
                var material = new Material(shader) { name = (string)sourceMaterial["name"] };
                material.SetColor("_BaseColor", scale);
                material.SetFloat("_CampusBakedAtlas", emissive != null ? 1f : 0f);
                material.SetFloat("_WardrobePlanarReceiver", receiver);
                var color = emissive ?? pigment;
                string originalName = material.name.Split(" / ")[0];
                var authored = authoredMaterials?[originalName];
                bool movesInWind = windMaterials?.Contains(originalName) == true;
                if (movesInWind)
                {
                    var direction = ReadVector(wind["direction"]);
                    material.SetVector("_CampusWind", new Vector4(direction.x, direction.z,
                        (float)wind["constantPower"], (float)wind["wavePower"]));
                    material.SetVector("_CampusWindWave", new Vector4((float)wind["waveFrequency"],
                        (float)wind["windWaveAmplitude"], (float)wind["windWaveFrequency"], (float)wind["windWavePhase"]));
                    material.SetVector("_CampusWindGust", new Vector4((float)wind["randomPower"],
                        (float)wind["randomFrequency"], 0f, 0f));
                    material.EnableKeyword("_CAMPUS_VEGETATION_WIND");
                }
                if (color != null) material.SetTexture("_BaseMap", GetTexture((int)color["index"]));
                if (mode != null && pigment != null) material.SetTexture("_OpacityMap", GetTexture((int)pigment["index"]));
                if ((bool?)sourceMaterial["doubleSided"] == true) material.SetFloat("_Cull", (int)CullMode.Off);
                if (mode == "MASK")
                {
                    material.SetOverrideTag("RenderType", "TransparentCutout");
                    material.SetFloat("_Cutoff", (float?)authored?["alphaCutoff"] ??
                        (float?)sourceMaterial["alphaCutoff"] ?? .5f);
                    material.renderQueue = (int)RenderQueue.AlphaTest;
                }
                if (mode == "BLEND")
                {
                    material.SetOverrideTag("RenderType", "Transparent");
                    material.SetFloat("_SrcBlend", (int)BlendMode.SrcAlpha);
                    material.SetFloat("_DstBlend", (int)BlendMode.OneMinusSrcAlpha);
                    material.SetFloat("_ZWrite", 0);
                    material.renderQueue = (int)RenderQueue.Transparent;
                }
                surface = new Surface
                {
                    Material = material,
                    ColorUv = (int?)color?["texCoord"] ?? 0,
                    MovesInWind = movesInWind,
                    ReflectsEnvironment = receiver == 0 && ApplyEnvironmentMaterial(material, authored)
                };
                materials.Add(key, surface);
                string assetName = $"Material {index:00}";
                if (receiver != 0) assetName += $" reflection {receiver}";
                context.AddObjectToAsset(assetName, material);
                return surface;
            }

            bool ApplyEnvironmentMaterial(Material material, JToken authored)
            {
                var floats = authored?["floats"];
                float intensity = ((float?)floats?["_EnvironmentReflections"] ?? 0f) * surfaceReflectionScale;
                if (intensity <= 0f) return false;

                var maps = authored["textures"];
                var colors = authored["colors"];
                float smoothness = (float?)floats["_Smoothness"] ?? .5f;
                string shaderName = (string)authored["shader"];
                bool flowing = shaderName == "Environment/SimpleWaterFlow";
                if (flowing || shaderName == "Environment/SimpleWater")
                {
                    Texture2D normals = BindMap(flowing ? "_Normalmap" : "_SurfaceMap", "_CampusNormal");
                    if (normals == null) return false;
                    float mainStrength = (float?)floats[flowing ? "_MainBumpPower" : "_BumpPower"] ?? 1f;
                    material.SetVector("_CampusMaterial", new Vector4(0f, smoothness,
                        mainStrength, intensity));
                    material.SetFloat("_CampusWaterSurfaceSRGB", normals.isDataSRGB ? 1f : 0f);
                    if (flowing && BindMap("_SubNormalmap", "_CampusWaterSubNormal") != null)
                    {
                        material.SetFloat("_CampusWaterSubStrength", (float?)floats["_SubBumpPower"] ?? 1f);
                        material.SetVector("_CampusWaterMainFlow", Flow("_MainWaveUV", "_UVScrollDirection", "_MainScrollSpeed"));
                        material.SetVector("_CampusWaterSubFlow", Flow("_SubWaveUV", "_SubUVScrollDirection", "_SubScrollSpeed"));
                    }
                    else if (colors?["_UVScaleOffset"] is JObject scaleOffset)
                        material.SetVector("_CampusWaterMainFlow", new Vector4((float)scaleOffset["r"], (float)scaleOffset["g"], 0f, 0f));
                    material.EnableKeyword("_CAMPUS_WATER_REFLECTION");
                }
                else
                {
                    if (BindMap("_DefMap", "_CampusDefinition") == null || BindMap("_BaseMap", "_CampusAlbedo") == null)
                        return false;
                    float normalStrength = BindMap("_BumpMap", "_CampusNormal") != null ? (float?)floats["_BumpScale"] ?? 1f : 0f;
                    material.SetVector("_CampusMaterial", new Vector4((float?)floats["_Metallic"] ?? 1f,
                        smoothness, normalStrength, intensity));
                    material.SetFloat("_CampusOcclusionStrength", (float?)floats["_OcclusionStrength"] ?? 1f);
                    if (colors?["_BaseColor"] is JObject tint) material.SetColor("_CampusAlbedoTint", ReadColor(tint));
                    material.EnableKeyword("_CAMPUS_SURFACE_REFLECTION");
                }
                return true;

                Texture2D BindMap(string sourceName, string propertyName)
                {
                    var sourceMap = maps?[sourceName];
                    if ((string)sourceMap?["file"] is not string file) return null;
                    var texture = ReadAsset<Texture2D>(file);
                    if (texture == null) return null;
                    material.SetTexture(propertyName, texture);
                    material.SetTextureScale(propertyName, ReadVector2(sourceMap["scale"], Vector2.one));
                    material.SetTextureOffset(propertyName, ReadVector2(sourceMap["offset"], Vector2.zero));
                    return texture;
                }

                Vector4 Flow(string tiling, string direction, string speed)
                {
                    float scroll = (float?)floats[speed] ?? 0f;
                    return new Vector4((float?)colors?[tiling]?["r"] ?? 1f, (float?)colors?[tiling]?["g"] ?? 1f,
                        ((float?)colors?[direction]?["r"] ?? 0f) * scroll, ((float?)colors?[direction]?["g"] ?? 0f) * scroll);
                }
            }

            Texture2D GetTexture(int index)
            {
                var entry = document["textures"][index];
                int imageIndex = (int)entry["source"];
                if (textures.TryGetValue(imageIndex, out var texture)) return texture;
                var image = document["images"][imageIndex];
                var view = document["bufferViews"][(int)image["bufferView"]];
                byte[] png = new byte[(int)view["byteLength"]];
                Buffer.BlockCopy(source, binary + ((int?)view["byteOffset"] ?? 0), png, 0, png.Length);
                string name = $"Classroom texture {imageIndex:00}";
                texture = new Texture2D(2, 2, TextureFormat.RGBA32, true) { name = name };
                if (!texture.LoadImage(png)) throw new InvalidDataException($"Could not load {name}.");
                texture.wrapMode = (string)image["name"] is string imageName && imageName.Length == 2 && imageName[0] == 'a'
                    ? TextureWrapMode.Clamp : TextureWrapMode.Repeat;
                texture.filterMode = FilterMode.Trilinear;
                texture.anisoLevel = 3;
                var format = context.selectedBuildTarget == BuildTarget.Android ? TextureFormat.ASTC_6x6 : TextureFormat.DXT5;
                EditorUtility.CompressTexture(texture, format, TextureCompressionQuality.Normal);
                texture.Apply(false, true);
                context.AddObjectToAsset(name, texture);
                textures.Add(imageIndex, texture);
                return texture;
            }

            int Offset(int index, out int count)
            {
                var accessor = document["accessors"][index];
                var view = document["bufferViews"][(int)accessor["bufferView"]];
                count = (int)accessor["count"];
                return binary + ((int?)view["byteOffset"] ?? 0) + ((int?)accessor["byteOffset"] ?? 0);
            }

            int Index(int start, int index, bool wide) => wide
                ? BitConverter.ToInt32(source, start + sizeof(int) * index)
                : BitConverter.ToUInt16(source, start + sizeof(ushort) * index);
            float Float(int offset) => BitConverter.ToSingle(source, offset);
            Vector2 ReadUv(int offset) => new(Float(offset), 1f - Float(offset + 4));
        }

        static Matrix4x4 LocalTransform(JToken node)
        {
            var rotation = node["rotation"];
            return Matrix4x4.TRS(ReadVector(node["translation"], Vector3.zero),
                rotation == null ? Quaternion.identity : new Quaternion((float)rotation[0], (float)rotation[1],
                    (float)rotation[2], (float)rotation[3]), ReadVector(node["scale"], Vector3.one));
        }

        static Vector3 ReadVector(JToken value, Vector3 fallback) => value == null ? fallback : ReadVector(value);

        static Vector3 ReadVector(JToken value) => new((float)value[0], (float)value[1], (float)value[2]);

        static Vector2 ReadVector2(JToken value, Vector2 fallback) =>
            new((float?)value?["x"] ?? fallback.x, (float?)value?["y"] ?? fallback.y);
        static Color ReadColor(JToken value) => new((float)value["r"], (float)value["g"], (float)value["b"], (float)value["a"]);

        static void AddClassroomLayout(Transform root, Transform obstacles)
        {
            AddBox("Floor", root, FloorMin, FloorMax);
            AddBox("Window wall", obstacles, new Vector3(-4.5f, 0f, -4.7f), new Vector3(6.4f, 4f, -4.55f));
            AddBox("Corridor wall", obstacles, new Vector3(-4.5f, 0f, 4.725f), new Vector3(6.4f, 4f, 4.86f));
            AddBox("Blackboard wall", obstacles, new Vector3(-4.48f, 0f, -4.55f), new Vector3(-4.32f, 4f, 4.725f));
            AddBox("Back wall", obstacles, new Vector3(6.27f, 0f, -4.55f), new Vector3(6.42f, 4f, 4.725f));
            Child("Entrance", root).localPosition = new Vector3(4.93f, 0f, 4.10f);
            Child("ActorStand", root).localPosition = new Vector3(4.85f, 0f, 1.55f);
        }

        static void AddLayout(Transform root, Transform obstacles, JObject layout)
        {
            AddBox("Floor", root, ReadVector(layout["floorMin"]), ReadVector(layout["floorMax"]));
            Child("Entrance", root).localPosition = ReadVector(layout["entrance"]);
            Child("ActorStand", root).localPosition = ReadVector(layout["actorStand"]);
            if (layout["obstacles"] is JArray boxes)
                foreach (var box in boxes)
                    AddBox((string)box["name"], obstacles, ReadVector(box["min"]), ReadVector(box["max"]));
        }

        static void AddProbe(Transform parent, JToken settings, Cubemap cube)
        {
            var child = Child((string)settings["name"], parent);
            var rotation = settings["rotation"];
            child.SetLocalPositionAndRotation(ProbeVector(settings["position"]), new Quaternion(
                (float)rotation["x"], (float)rotation["y"], (float)rotation["z"], (float)rotation["w"]));
            var probe = child.gameObject.AddComponent<ReflectionProbe>();
            probe.mode = ReflectionProbeMode.Custom;
            probe.customBakedTexture = cube;
            probe.center = ProbeVector(settings["m_BoxOffset"]);
            probe.size = ProbeVector(settings["m_BoxSize"]);
            probe.boxProjection = (bool)settings["m_BoxProjection"];
            probe.intensity = (float)settings["m_IntensityMultiplier"];
            probe.blendDistance = (float)settings["m_BlendDistance"];
            probe.importance = (int)settings["m_Importance"];
            probe.resolution = (int)settings["m_Resolution"];
            probe.hdr = (bool)settings["m_HDR"];
            probe.nearClipPlane = (float)settings["m_NearClip"];
            probe.farClipPlane = (float)settings["m_FarClip"];
            probe.shadowDistance = (float)settings["m_ShadowDistance"];
            probe.enabled = (bool)settings["enabled"];
        }

        static Vector3 ProbeVector(JToken value) => new((float)value["x"], (float)value["y"], (float)value["z"]);

        static Transform Child(string name, Transform parent)
        {
            var child = new GameObject(name).transform;
            child.SetParent(parent, false);
            return child;
        }

        static void AddBox(string name, Transform parent, Vector3 min, Vector3 max)
        {
            var box = Child(name, parent).gameObject.AddComponent<BoxCollider>();
            box.center = (min + max) * .5f;
            box.size = max - min;
        }

        static bool IsFurniture(string name) => name.Contains(" Variant", StringComparison.Ordinal) &&
            (name.StartsWith("mdl_env_cmn-parts_furniture-classroom-", StringComparison.Ordinal) ||
             name.StartsWith("mdl_env_cmn-parts_furniture-chair-", StringComparison.Ordinal) ||
             name.StartsWith("mdl_env_cmn-parts_furniture-shelf-", StringComparison.Ordinal));

        sealed class Furniture
        {
            readonly string name;
            Vector3 min = Vector3.positiveInfinity;
            Vector3 max = Vector3.negativeInfinity;

            public Furniture(string name) => this.name = name;

            public void Encapsulate(Vector3 point)
            {
                min = Vector3.Min(min, point);
                max = Vector3.Max(max, point);
            }

            public void Place(Transform parent)
            {
                if (min.y > .25f || max.y < .35f || min.x < FloorMin.x - .01f || min.z < FloorMin.z - .01f ||
                    max.x > FloorMax.x + .01f || max.z > FloorMax.z + .01f) return;
                AddBox(name, parent, new Vector3(min.x, 0f, min.z), max);
            }
        }
    }
}
