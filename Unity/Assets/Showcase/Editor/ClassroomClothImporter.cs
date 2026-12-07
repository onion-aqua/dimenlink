using System.Collections.Generic;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEditor.AssetImporters;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Showcase.Editor
{
    static class ClassroomClothImporter
    {
        public static void Import(AssetImportContext context, Transform root, string path)
        {
            if (!File.Exists(path)) return;
            context.DependsOnSourceAsset(path);
            var source = JObject.Parse(File.ReadAllText(path));
            var meshes = new Dictionary<string, Mesh>();
            foreach (var item in ((JObject)source["meshes"]).Properties())
            {
                var data = item.Value;
                var mesh = new Mesh { name = item.Name };
                mesh.vertices = data["vertices"].Select(Vector).ToArray();
                mesh.normals = data["normals"].Select(Vector).ToArray();
                mesh.uv = data["uv"].Select(uv => new Vector2((float)uv[0], (float)uv[1])).ToArray();
                mesh.triangles = data["triangles"].ToObject<int[]>();
                mesh.RecalculateTangents();
                mesh.RecalculateBounds();
                meshes[item.Name] = mesh;
                context.AddObjectToAsset("Cloth mesh " + item.Name, mesh);
            }

            var materials = new Dictionary<string, Material>();
            const string litShaderPath = "Packages/com.unity.render-pipelines.universal/Shaders/Lit.shader";
            context.DependsOnArtifact(litShaderPath);
            var lit = AssetDatabase.LoadAssetAtPath<Shader>(litShaderPath);
            foreach (var item in ((JObject)source["materials"]).Properties())
            {
                var data = item.Value;
                var material = new Material(lit) { name = item.Name };
                foreach (string property in new[] { "_Metallic", "_Smoothness", "_BumpScale", "_OcclusionStrength", "_Cull" })
                    material.SetFloat(property, (float)data["floats"][property]);
                var tint = data["baseColor"];
                material.SetColor("_BaseColor", new Color((float)tint["r"], (float)tint["g"], (float)tint["b"], (float)tint["a"]));
                material.SetTexture("_BaseMap", Texture("_BaseMap"));
                material.SetTexture("_BumpMap", Texture("_BumpMap"));
                var mask = Texture("_DefMap");
                material.SetTexture("_MetallicGlossMap", mask);
                material.SetTexture("_OcclusionMap", mask);
                material.EnableKeyword("_METALLICSPECGLOSSMAP");
                material.EnableKeyword("_NORMALMAP");
                material.EnableKeyword("_OCCLUSIONMAP");
                materials[item.Name] = material;
                context.AddObjectToAsset("Cloth material " + item.Name, material);

                Texture2D Texture(string slot)
                {
                    string asset = (string)data["textures"][slot];
                    context.DependsOnArtifact(asset);
                    return AssetDatabase.LoadAssetAtPath<Texture2D>(asset);
                }
            }

            foreach (var data in source["instances"])
            {
                var go = new GameObject((string)data["name"]);
                go.transform.SetParent(root, false);
                var q = data["rotation"];
                go.transform.SetLocalPositionAndRotation(Vector(data["position"]),
                    new Quaternion((float)q[0], (float)q[1], (float)q[2], (float)q[3]));
                go.transform.localScale = Vector(data["scale"]);
                var renderer = go.AddComponent<SkinnedMeshRenderer>();
                renderer.sharedMesh = meshes[(string)data["mesh"]];
                renderer.localBounds = renderer.sharedMesh.bounds;
                renderer.sharedMaterial = materials[(string)data["material"]];
                renderer.shadowCastingMode = (ShadowCastingMode)(int)data["castShadows"];
                renderer.receiveShadows = (bool)data["receiveShadows"];
                var cloth = go.AddComponent<Cloth>();
                var settings = data["cloth"];
                cloth.stretchingStiffness = (float)settings["StretchingStiffness"];
                cloth.bendingStiffness = (float)settings["BendingStiffness"];
                cloth.useTethers = (bool)settings["UseTethers"];
                cloth.useGravity = (bool)settings["UseGravity"];
                cloth.damping = (float)settings["Damping"];
                cloth.externalAcceleration = Vector(settings["ExternalAcceleration"]);
                cloth.randomAcceleration = Vector(settings["RandomAcceleration"]);
                cloth.worldVelocityScale = (float)settings["WorldVelocityScale"];
                cloth.worldAccelerationScale = (float)settings["WorldAccelerationScale"];
                cloth.friction = (float)settings["Friction"];
                cloth.clothSolverFrequency = (float)settings["SolverFrequency"];
                cloth.sleepThreshold = (float)settings["SleepThreshold"];
                cloth.coefficients = settings["coefficients"].Select(c => new ClothSkinningCoefficient
                    {maxDistance = (float)c[0], collisionSphereDistance = (float)c[1]}).ToArray();
            }
        }

        static Vector3 Vector(JToken values) => new((float)values[0], (float)values[1], (float)values[2]);
    }
}
