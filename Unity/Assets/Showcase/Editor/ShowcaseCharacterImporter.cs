using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Showcase.Editor
{
    /// <summary>Imports the audited original Unity arrays. Never recalculates authored normals.</summary>
    public static class ShowcaseCharacterImporter
    {
        const string SourceRoot = "Assets/ShowcaseSource";
        const string OutputRoot = "Assets/ShowcaseGenerated";
        const string ResourceRoot = "Assets/Resources/Showcase";
        [Serializable] public class SourceCatalog { public int schema; public CharacterEntry[] characters; }
        [Serializable] public class CharacterEntry { public string id, displayName, outfitId, file; public float height; }
        [Serializable] public class CharacterSource { public string id, displayName, outfitId; public float height; public BoneSource[] bones; public MaterialSource[] materials; public MeshSource[] meshes; }
        [Serializable] public class BoneSource { public string name; public int parent; public float[] world; }
        [Serializable] public class MaterialSource { public string key, name, sourceId, sourceShader; public FloatSource[] floats; public ColorSource[] colors; public TextureSource[] textures; public bool outline; }
        [Serializable] public class FloatSource { public string name; public float value; }
        [Serializable] public class ColorSource { public string name; public float[] value; }
        [Serializable] public class TextureSource { public string name, file, sourceName; public float[] scale, offset; public bool linear; }
        [Serializable] public class MeshSource { public string name, file, sha256; public int[] materials, boneIndices; public int vertices, triangles, blendShapes; }
        [Serializable] public class RuntimeCatalog { public RuntimeEntry[] entries; }
        [Serializable] public class RuntimeEntry { public string id, displayName, outfitId, resourcePath; public float height; }
        [Serializable] public class ValidationReport { public int characters, vertices, triangles, blendShapes; public List<string> imported = new List<string>(); public List<string> warnings = new List<string>(); public float maxRestError; }

        [MenuItem("Campus/Import Prepared Characters")]
        public static void ImportAll() => Import(null);

        public static void ImportContact()
        {
            var arguments = Environment.GetCommandLineArgs();
            int index = Array.IndexOf(arguments, "-outfit");
            if (index < 0 || index + 1 >= arguments.Length) throw new ArgumentException("Specify -outfit.");
            string outfit = arguments[index + 1];
            Import(outfit);
            ShowcaseReactionImporter.Import(outfit);
            ShowcaseFaceDetailImporter.Import(outfit);
            ShowcaseOriginalPhysicsImporter.ImportContact(outfit);
            ShowcaseWardrobeImporter.ImportContact(outfit);
        }

        static void Import(string outfit)
        {
            var sourceCatalog = JsonUtility.FromJson<SourceCatalog>(File.ReadAllText(SourceRoot + "/catalog-source.json"));
            if (sourceCatalog.schema != 1) throw new InvalidDataException("Unsupported character source schema");
            var shader = Shader.Find("Campus/ShowcaseActor");
            var outlineShader = Shader.Find("Campus/ShowcaseOutline");
            if (shader == null || outlineShader == null) throw new InvalidOperationException("Showcase shaders must compile before importing characters");
            Directory.CreateDirectory(OutputRoot);
            Directory.CreateDirectory(ResourceRoot + "/Characters");
            AssetDatabase.Refresh();
            var sources = sourceCatalog.characters.Where(entry => outfit == null || entry.id == outfit)
                .Select(c => JsonUtility.FromJson<CharacterSource>(File.ReadAllText(SourceRoot + "/" + c.file))).ToArray();
            if (sources.Length == 0) throw new InvalidDataException("Prepared character missing: " + outfit);
            ConfigureTextures(sources);
            var report = new ValidationReport();
            var entries = new List<RuntimeEntry>();
            foreach (var character in sources)
            {
                ImportCharacter(character, shader, outlineShader, report);
                entries.Add(new RuntimeEntry { id = character.id, displayName = character.displayName, outfitId = character.outfitId,
                    height = character.height, resourcePath = "Showcase/Characters/" + character.id });
            }
            string catalogPath = ResourceRoot + "/catalog.json";
            if (outfit == null)
                File.WriteAllText(catalogPath, JsonUtility.ToJson(new RuntimeCatalog { entries = entries.ToArray() }, true), new UTF8Encoding(false));
            else
            {
                var catalog = JObject.Parse(File.ReadAllText(catalogPath));
                var rows = (JArray)catalog["entries"];
                var entry = JObject.FromObject(entries.Single());
                var existing = rows.OfType<JObject>().FirstOrDefault(row => (string)row["id"] == outfit);
                if (existing == null) rows.Add(entry);
                else existing.Merge(entry);
                using var output = new StreamWriter(catalogPath, false, new UTF8Encoding(false));
                using var writer = new Newtonsoft.Json.JsonTextWriter(output)
                    { Formatting = Newtonsoft.Json.Formatting.Indented, Indentation = 4 };
                catalog.WriteTo(writer);
                writer.WriteWhitespace("\n");
            }
            Directory.CreateDirectory("BuildReports");
            File.WriteAllText("BuildReports/character-import" + ReportSuffix(outfit) + ".json",
                JsonUtility.ToJson(report, true), new UTF8Encoding(false));
            AssetDatabase.SaveAssets();
            AssetDatabase.Refresh();
            Debug.Log("CAMPUS_CHARACTER_IMPORT " + JsonUtility.ToJson(report));
        }

        internal static string ReportSuffix(string outfit) => outfit == null ? "" : "-" + outfit;

        [MenuItem("Campus/Import Dressing Room Outfits")]
        public static void ImportWardrobe()
        {
            const string wardrobe = ResourceRoot + "/Wardrobe";
            var sourceCatalog = JsonUtility.FromJson<SourceCatalog>(File.ReadAllText(SourceRoot + "/wardrobe-source.json"));
            if (sourceCatalog.schema != 1) throw new InvalidDataException("Unsupported wardrobe source schema");
            var shader = Shader.Find("Campus/ShowcaseActor");
            var outlineShader = Shader.Find("Campus/ShowcaseOutline");
            if (shader == null || outlineShader == null)
                throw new InvalidOperationException("Wardrobe shaders must compile before importing outfits");
            Directory.CreateDirectory(wardrobe + "/Characters");
            AssetDatabase.Refresh();
            var sources = sourceCatalog.characters.Select(entry =>
                JsonUtility.FromJson<CharacterSource>(File.ReadAllText(SourceRoot + "/" + entry.file))).ToArray();
            ConfigureTextures(sources);
            var report = new ValidationReport();
            var entries = new List<ShowcaseCharacter>();
            foreach (var source in sources)
            {
                ImportCharacter(source, shader, outlineShader, report, wardrobe + "/Characters");
                entries.Add(new ShowcaseCharacter
                {
                    id = source.id, displayName = source.displayName, outfitId = source.outfitId,
                    height = source.height, resourcePath = "Showcase/Wardrobe/Characters/" + source.id,
                    physicsResourcePath = "Showcase/OriginalPhysics/" + source.id,
                    previewOnly = true
                });
            }
            File.WriteAllText(wardrobe + "/catalog.json",
                JsonUtility.ToJson(new ShowcaseCatalogData { entries = entries.ToArray() }, true), new UTF8Encoding(false));
            AssetDatabase.SaveAssets();
            AssetDatabase.Refresh();
            Debug.Log("CAMPUS_WARDROBE_IMPORT " + JsonUtility.ToJson(report));
        }

        [MenuItem("Campus/Refresh Character Preview Poses")]
        public static void RefreshPreviewPoses()
        {
            var catalog = JsonUtility.FromJson<SourceCatalog>(File.ReadAllText(SourceRoot + "/catalog-source.json"));
            foreach(var entry in catalog.characters)
            {
                var source = JsonUtility.FromJson<CharacterSource>(File.ReadAllText(SourceRoot + "/" + entry.file));
                var path = ResourceRoot + "/Characters/" + source.id + ".prefab";
                var root = PrefabUtility.LoadPrefabContents(path);
                try
                {
                    var skeleton = root.transform.Find("Skeleton");
                    var map = skeleton.GetComponentsInChildren<Transform>(true).ToDictionary(t => t.name);
                    var bones = source.bones.Select(b => map[b.name]).ToArray();
                    var worlds = source.bones.Select(b => Matrix(b.world)).ToArray();
                    for(int i=0;i<bones.Length;i++)
                    {
                        int parent = source.bones[i].parent;
                        var local = parent >= 0 ? worlds[parent].inverse * worlds[i] : worlds[i];
                        bones[i].localPosition = local.GetColumn(3);
                        bones[i].localRotation = local.rotation;
                        bones[i].localScale = local.lossyScale;
                    }
                    PoseArm(bones, worlds, "LeftArm", 74f);
                    PoseArm(bones, worlds, "RightArm", -74f);
                    PoseArm(bones, worlds, "LeftForeArm", 5f);
                    PoseArm(bones, worlds, "RightForeArm", -5f);
                    PrefabUtility.SaveAsPrefabAsset(root,path);
                }
                finally { PrefabUtility.UnloadPrefabContents(root); }
            }
            AssetDatabase.SaveAssets();
            Debug.Log("CAMPUS_PREVIEW_POSES_UPDATED " + catalog.characters.Length);
        }

        [MenuItem("Campus/Refresh Original Packed Vertex Colors")]
        public static void RefreshSourceVertexColors()
        {
            var catalog=JsonUtility.FromJson<SourceCatalog>(File.ReadAllText(SourceRoot+"/catalog-source.json"));
            int updated=0;
            foreach(var entry in catalog.characters)
            {
                var source=JsonUtility.FromJson<CharacterSource>(File.ReadAllText(SourceRoot+"/"+entry.file));
                foreach(var sourceMesh in source.meshes)
                {
                    Color32[] colors;
                    using(var stream=File.OpenRead(SourceRoot+"/"+sourceMesh.file))
                    using(var reader=new BinaryReader(stream))
                    {
                        if(Encoding.ASCII.GetString(reader.ReadBytes(4))!="CSM1")throw new InvalidDataException(sourceMesh.file);
                        int count=reader.ReadInt32();reader.ReadInt32();
                        stream.Position=12L+count*(3+3+4+2)*4L;
                        colors=new Color32[count];
                        for(int i=0;i<count;i++)colors[i]=new Color32(reader.ReadByte(),reader.ReadByte(),reader.ReadByte(),reader.ReadByte());
                    }
                    foreach(var suffix in new[]{"","_Outline"})
                    {
                        var path=OutputRoot+"/"+source.id+"/"+sourceMesh.name+suffix+".asset";
                        var mesh=AssetDatabase.LoadAssetAtPath<Mesh>(path);
                        if(mesh==null && suffix=="_Outline")continue;
                        if(mesh==null || mesh.vertexCount!=colors.Length)throw new InvalidDataException("Vertex-color count mismatch: "+path);
                        mesh.colors32=colors;EditorUtility.SetDirty(mesh);updated++;
                    }
                }
            }
            AssetDatabase.SaveAssets();
            Debug.Log("CAMPUS_VERTEX_COLORS_UPDATED "+updated);
        }

        internal static void ConfigureTextures(CharacterSource[] characters, string sourceRoot = SourceRoot, bool mobilePack = false)
        {
            var maps = characters.SelectMany(c => c.materials).SelectMany(m => m.textures).GroupBy(t => t.file).Select(g => g.First());
            AssetDatabase.StartAssetEditing();
            try
            {
                foreach (var map in maps)
                {
                    var path = sourceRoot + "/" + map.file;
                    if (mobilePack && map.file.EndsWith(".asset", StringComparison.Ordinal)) continue;
                    var importer = AssetImporter.GetAtPath(path) as TextureImporter;
                    if (importer == null) throw new InvalidOperationException("Texture failed to import: " + path);
                    importer.textureType = TextureImporterType.Default;
                    importer.sRGBTexture = !map.linear;
                    importer.alphaSource = TextureImporterAlphaSource.FromInput;
                    importer.alphaIsTransparency = false; // Alpha is frequently packed shader data.
                    bool ramp = map.name.Contains("Ramp");
                    importer.mipmapEnabled = !ramp;
                    importer.wrapMode = ramp ? TextureWrapMode.Clamp : TextureWrapMode.Repeat;
                    importer.filterMode = FilterMode.Bilinear;
                    importer.maxTextureSize = 2048;
                    importer.npotScale = TextureImporterNPOTScale.None;
                    importer.textureCompression = map.linear || ramp ? TextureImporterCompression.Uncompressed : TextureImporterCompression.CompressedHQ;
                    var android = importer.GetPlatformTextureSettings("Android");
                    android.name = "Android"; android.overridden = true; android.maxTextureSize = 2048;
                    android.format = ramp || (map.linear && !mobilePack) ? TextureImporterFormat.RGBA32 : TextureImporterFormat.ETC2_RGBA8;
                    android.compressionQuality = mobilePack ? 0 : 100;
                    importer.SetPlatformTextureSettings(android);
                    importer.SaveAndReimport();
                }
            }
            finally { AssetDatabase.StopAssetEditing(); }
        }

        internal static GameObject ImportCharacter(CharacterSource source, Shader shader, Shader outlineShader, ValidationReport report,
                                    string prefabFolder = ResourceRoot + "/Characters", string sourceRoot = SourceRoot,
                                    string outputRoot = OutputRoot)
        {
            var folder = outputRoot + "/" + source.id;
            Directory.CreateDirectory(folder);
            AssetDatabase.Refresh();
            var root = new GameObject(source.id);
            try
            {
                var boneRoot = new GameObject("Skeleton").transform;
                boneRoot.SetParent(root.transform, false);
                var bones = new Transform[source.bones.Length];
                var originalWorld = new Matrix4x4[bones.Length];
                for (int i = 0; i < bones.Length; i++)
                {
                    var data = source.bones[i];
                    originalWorld[i] = Matrix(data.world);
                    var bone = new GameObject(data.name).transform;
                    bone.SetParent(boneRoot, false);
                    bone.position = originalWorld[i].GetColumn(3);
                    bone.rotation = originalWorld[i].rotation;
                    bone.localScale = originalWorld[i].lossyScale;
                    bones[i] = bone;
                }
                for (int i = 0; i < bones.Length; i++)
                    if (source.bones[i].parent >= 0) bones[i].SetParent(bones[source.bones[i].parent], true);
                var materials = source.materials.Select(m => MakeMaterial(m, shader, folder, sourceRoot)).ToArray();
                var outlineMaterials = source.materials.Select(m => m.outline ? MakeOutlineMaterial(m, outlineShader, folder) : null).ToArray();
                foreach (var meshSource in source.meshes)
                {
                    var mesh = ReadMesh(sourceRoot + "/" + meshSource.file,
                        source.id == "fktn-casl-0000" && meshSource.name == "face_VLActorFaceModel");
                    mesh.name = meshSource.name;
                    mesh = SaveAsset(mesh, folder + "/" + meshSource.name + ".asset");
                    var meshBones = meshSource.boneIndices.Select(i => bones[i]).ToArray();
                    if(meshBones.Length != mesh.bindposes.Length) throw new InvalidDataException("Bone palette mismatch: " + mesh.name);
                    var renderer = new GameObject(meshSource.name).AddComponent<SkinnedMeshRenderer>();
                    renderer.transform.SetParent(root.transform, false);
                    renderer.sharedMesh = mesh; renderer.bones = meshBones; renderer.rootBone = root.transform;
                    renderer.sharedMaterials = meshSource.materials.Select(i => materials[i]).ToArray();
                    renderer.quality = SkinQuality.Bone4;
                    renderer.updateWhenOffscreen = true;
                    renderer.shadowCastingMode = ShadowCastingMode.Off;
                    renderer.receiveShadows = false;
                    renderer.localBounds = new Bounds(mesh.bounds.center, mesh.bounds.size + Vector3.one * .5f);
                    ValidateRest(renderer, mesh, report);
                    var enabled = Enumerable.Range(0, meshSource.materials.Length).Where(i => source.materials[meshSource.materials[i]].outline).ToArray();
                    if (enabled.Length > 0)
                    {
                        var outlineMesh = UnityEngine.Object.Instantiate(mesh);
                        outlineMesh.name = mesh.name + "_Outline";
                        var triangles = enabled.Select(i => mesh.GetTriangles(i)).ToArray();
                        outlineMesh.subMeshCount = triangles.Length;
                        for (int i = 0; i < triangles.Length; i++) outlineMesh.SetTriangles(triangles[i], i, false);
                        outlineMesh.bounds = mesh.bounds;
                        outlineMesh = SaveAsset(outlineMesh, folder + "/" + meshSource.name + "_Outline.asset");
                        var outline = new GameObject("Outline_" + meshSource.name).AddComponent<SkinnedMeshRenderer>();
                        outline.transform.SetParent(root.transform, false);
                        outline.sharedMesh = outlineMesh; outline.bones = meshBones; outline.rootBone = root.transform;
                        outline.sharedMaterials = enabled.Select(i => outlineMaterials[meshSource.materials[i]]).ToArray();
                        outline.quality = SkinQuality.Bone4; outline.updateWhenOffscreen = true;
                        outline.shadowCastingMode = ShadowCastingMode.Off; outline.receiveShadows = false;
                        outline.localBounds = renderer.localBounds;
                    }
                    report.vertices += mesh.vertexCount; report.triangles += meshSource.triangles; report.blendShapes += mesh.blendShapeCount;
                }
                // Equivalent to the audited Blender preview pose: rotate around
                // world +Z in the original Unity coordinate system, through each
                // bone's rest orientation. No source geometry or weights change.
                // The Blender conversion has determinant -1, so rotation axes
                // transform as axial vectors (the extra sign matters here).
                PoseArm(bones, originalWorld, "LeftArm", 74f);
                PoseArm(bones, originalWorld, "RightArm", -74f);
                PoseArm(bones, originalWorld, "LeftForeArm", 5f);
                PoseArm(bones, originalWorld, "RightForeArm", -5f);
                var path = prefabFolder + "/" + source.id + ".prefab";
                var prefab = PrefabUtility.SaveAsPrefabAsset(root, path);
                if (prefab == null) throw new InvalidOperationException("Prefab creation failed: " + path);
                report.characters++; report.imported.Add(source.id);
                return prefab;
            }
            finally { UnityEngine.Object.DestroyImmediate(root); }
        }

        static void PoseArm(Transform[] bones, Matrix4x4[] worlds, string name, float degrees)
        {
            int index = Array.FindIndex(bones, b => b.name == name);
            if (index < 0) return;
            var r = worlds[index].rotation;
            var delta = Quaternion.Inverse(r) * Quaternion.AngleAxis(degrees, Vector3.forward) * r;
            bones[index].localRotation = bones[index].localRotation * delta;
        }

        static Material MakeMaterial(MaterialSource source, Shader shader, string folder, string sourceRoot)
        {
            var material = new Material(shader) { name = source.name + "_" + source.sourceId };
            foreach (var f in source.floats) if (material.HasProperty(f.name)) material.SetFloat(f.name, f.value);
            foreach (var c in source.colors) if (material.HasProperty(c.name)) material.SetVector(c.name, Vec4(c.value));
            foreach (var t in source.textures)
            {
                if (!material.HasProperty(t.name)) continue;
                var image = AssetDatabase.LoadAssetAtPath<Texture2D>(sourceRoot + "/" + t.file);
                if (image == null) throw new InvalidDataException("Missing texture " + t.file);
                material.SetTexture(t.name, image);
                material.SetTextureScale(t.name, new Vector2(t.scale[0], t.scale[1]));
                material.SetTextureOffset(t.name, new Vector2(t.offset[0], t.offset[1]));
            }
            ShowcaseActorMaterials.ConfigureSurface(material, name => source.textures.Any(t => t.name == name));
            material = SaveAsset(material, folder + "/" + source.key + ".mat");
            return material;
        }

        static Material MakeOutlineMaterial(MaterialSource source, Shader shader, string folder)
        {
            var material = new Material(shader) { name = source.name + "_Outline_" + source.sourceId };
            foreach (var c in source.colors) if (material.HasProperty(c.name)) material.SetVector(c.name, Vec4(c.value));
            material.renderQueue = 1999;
            material = SaveAsset(material, folder + "/" + source.key + "_Outline.mat");
            return material;
        }

        static Vector4 Vec4(float[] v) { return new Vector4(v[0],v[1],v[2],v.Length > 3 ? v[3] : 1); }
        static Matrix4x4 Matrix(float[] values) { var m = new Matrix4x4(); for (int row = 0; row < 4; row++) for (int col = 0; col < 4; col++) m[row,col] = values[row*4+col]; return m; }
        static T SaveAsset<T>(T obj, string path) where T : UnityEngine.Object
        {
            var existing = AssetDatabase.LoadAssetAtPath<UnityEngine.Object>(path);
            if (existing == null) { AssetDatabase.CreateAsset(obj, path); return obj; }
            if (!(existing is T)) throw new InvalidDataException("Asset type mismatch: " + path);
            EditorUtility.CopySerialized(obj, existing); UnityEngine.Object.DestroyImmediate(obj); return (T)existing;
        }

        static Mesh ReadMesh(string path, bool resizeKotoneCanines)
        {
            using (var stream = File.OpenRead(path))
            using (var reader = new BinaryReader(stream))
            {
                if (Encoding.ASCII.GetString(reader.ReadBytes(4)) != "CSM1") throw new InvalidDataException(path);
                int count = reader.ReadInt32(), boneCount = reader.ReadInt32();
                var mesh = new Mesh { indexFormat = count > 65535 ? IndexFormat.UInt32 : IndexFormat.UInt16 };
                var vertices = ReadV3(reader, count);
                if (resizeKotoneCanines) ResizeKotoneCanines(vertices);
                mesh.vertices = vertices;
                mesh.normals = ReadV3(reader, count);
                var tangents = new Vector4[count];
                for (int i=0;i<count;i++) tangents[i] = new Vector4(reader.ReadSingle(),reader.ReadSingle(),reader.ReadSingle(),reader.ReadSingle());
                mesh.tangents = tangents;
                var uv = new Vector2[count];
                for (int i=0;i<count;i++) uv[i] = new Vector2(reader.ReadSingle(),reader.ReadSingle());
                mesh.uv = uv;
                var colors = new Color32[count];
                for (int i=0;i<count;i++) colors[i] = new Color32(reader.ReadByte(),reader.ReadByte(),reader.ReadByte(),reader.ReadByte());
                mesh.colors32 = colors;
                var weights = new BoneWeight[count];
                for (int i=0;i<count;i++) { weights[i].boneIndex0=reader.ReadInt32();weights[i].boneIndex1=reader.ReadInt32();weights[i].boneIndex2=reader.ReadInt32();weights[i].boneIndex3=reader.ReadInt32(); }
                for (int i=0;i<count;i++) { weights[i].weight0=reader.ReadSingle();weights[i].weight1=reader.ReadSingle();weights[i].weight2=reader.ReadSingle();weights[i].weight3=reader.ReadSingle(); }
                mesh.boneWeights=weights;
                var bindposes=new Matrix4x4[boneCount];
                for (int i=0;i<boneCount;i++) for(int row=0;row<4;row++) for(int col=0;col<4;col++) bindposes[i][row,col]=reader.ReadSingle();
                mesh.bindposes=bindposes;
                mesh.subMeshCount=reader.ReadInt32();
                for(int sub=0;sub<mesh.subMeshCount;sub++) { var triangle=new int[reader.ReadInt32()];for(int i=0;i<triangle.Length;i++)triangle[i]=reader.ReadInt32();mesh.SetTriangles(triangle,sub,false); }
                int shapes=reader.ReadInt32();
                for (int s = 0; s < shapes; s++)
                {
                    var name = Encoding.UTF8.GetString(reader.ReadBytes(reader.ReadInt32()));
                    var offsets = ReadV3(reader, count);
                    if (resizeKotoneCanines) ResizeKotoneCanines(offsets);
                    mesh.AddBlendShapeFrame(name, 100, offsets, null, null);
                }
                if(stream.Position!=stream.Length)throw new InvalidDataException("Unexpected trailing mesh data: "+path);
                mesh.RecalculateBounds();
                // Keep CPU access for bounds/expression validation; do not call
                // RecalculateNormals/Tangents or optimize/reorder the vertices.
                return mesh;
            }
        }

        static void ResizeKotoneCanines(Vector3[] positions)
        {
            const int firstCanine = 3958;
            const int verticesPerCanine = 32;
            const float scale = .36f;
            // Each canine has two surfaces. Apply the same gum-line pivot to both,
            // including its displacement in each blend shape, to keep the surfaces joined.
            for (int start = firstCanine; start < firstCanine + 2 * verticesPerCanine; start += verticesPerCanine)
            {
                var root = (positions[start] + positions[start + 2] + positions[start + 4]) / 3f;
                for (int i = start; i < start + verticesPerCanine; i++)
                    positions[i] = Vector3.LerpUnclamped(root, positions[i], scale);
            }
        }
        static Vector3[] ReadV3(BinaryReader reader,int count) { var values=new Vector3[count];for(int i=0;i<count;i++)values[i]=new Vector3(reader.ReadSingle(),reader.ReadSingle(),reader.ReadSingle());return values; }
        static void ValidateRest(SkinnedMeshRenderer renderer, Mesh source, ValidationReport report)
        {
            var baked = new Mesh();
            renderer.BakeMesh(baked);
            var a=source.vertices;var b=baked.vertices;
            if(a.Length!=b.Length)throw new InvalidDataException("Rest bake vertex mismatch");
            float max=0;for(int i=0;i<a.Length;i++)max=Mathf.Max(max,Vector3.Distance(a[i],b[i]));
            UnityEngine.Object.DestroyImmediate(baked);
            report.maxRestError=Mathf.Max(report.maxRestError,max);
            if(max>.001f)throw new InvalidDataException("Rest skin changed source vertices: "+max+" on "+source.name);
        }
    }
}
