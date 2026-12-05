using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    /// <summary>Builds portable profiles from recovered ActorSwing data; it does not claim native solver parity.</summary>
    public static class ShowcaseSecondaryMotionImporter
    {
        const string SourceRoot = "Assets/ShowcasePhysicsSource";
        const string SourceFile = SourceRoot + "/actor-swing-portable-v1.json";
        const string GarmentSourceFile = SourceRoot + "/garment-drivers.json";
        const string ProfileRoot = "Assets/Resources/Showcase/SecondaryMotion";
        const float MinimumTipLengthSquared = 1e-12f;

        [MenuItem("Campus/Import Original Secondary Motion")]
        public static void ImportAll()
        {
            var source = JObject.Parse(File.ReadAllText(SourceFile));
            if ((int?)source["schemaVersion"] != 1 || (bool?)source["originalAlgorithmRecovered"] != false)
                throw new InvalidDataException("Unsupported secondary-motion schema or algorithm provenance.");
            var characters = ((JArray)source["characters"]).Cast<JObject>().ToDictionary(c => (string)c["characterId"]);
            var garmentSource = JObject.Parse(File.ReadAllText(GarmentSourceFile));
            if ((int?)garmentSource["schema"] != 1 || (bool?)garmentSource["originalAlgorithmRecovered"] != false
                || (string)garmentSource["sourceClass"] != "ActorAnimation.ActorAnimationQuartzDriverSkirtBone")
                throw new InvalidDataException("Unsupported original garment driver schema or provenance.");
            var garmentCharacters = ((JArray)garmentSource["characters"]).Cast<JObject>().ToDictionary(c => (string)c["characterId"]);
            var catalog = JObject.Parse(File.ReadAllText("Assets/Resources/Showcase/catalog.json"));
            var reports = new List<object>();
            var errors = new List<string>();
            Directory.CreateDirectory(ProfileRoot);
            AssetDatabase.Refresh();
            foreach (var entry in ((JArray)catalog["entries"]).Cast<JObject>())
            {
                string outfit = (string)entry["id"], characterId = outfit.Split('-')[0];
                try
                {
                    if (!characters.TryGetValue(characterId, out var character) || (string)character["outfitId"] != outfit)
                        throw new InvalidDataException("Original source selection differs from current outfit: " + outfit);
                    if (!garmentCharacters.TryGetValue(characterId, out var garmentCharacter) || (string)garmentCharacter["outfitId"] != outfit)
                        throw new InvalidDataException("Original garment driver selection differs from current outfit: " + outfit);
                    string prefabPath = "Assets/Resources/" + (string)entry["resourcePath"] + ".prefab";
                    var prefab = AssetDatabase.LoadAssetAtPath<GameObject>(prefabPath);
                    if (prefab == null) throw new InvalidDataException("Character prefab missing: " + prefabPath);
                    var transforms = prefab.GetComponentsInChildren<Transform>(true).GroupBy(t => t.name)
                        .ToDictionary(g => g.Key, g => g.ToArray(), StringComparer.Ordinal);
                    var skipped = new List<object>();
                    var allBones = ((JArray)character["dynamicBones"]).Cast<JObject>().ToArray();
                    var boneSources = allBones.ToDictionary(b => (string)b["boneName"], StringComparer.Ordinal);
                    ValidateSourceBones(allBones, transforms);
                    var bones = BuildBones(allBones, boneSources, transforms, skipped);
                    var colliders = BuildColliders((JArray)character["staticColliders"], transforms, skipped);
                    var links = BuildLinks((JArray)character["chains"], boneSources, bones, skipped);
                    var garmentDrivers = BuildGarmentDrivers(garmentCharacter, character, transforms, skipped);

                    string assetPath = ProfileRoot + "/" + characterId + ".asset";
                    var existing = AssetDatabase.LoadAssetAtPath<ShowcaseSecondaryMotionProfile>(assetPath);
                    var profile = existing != null ? existing : ScriptableObject.CreateInstance<ShowcaseSecondaryMotionProfile>();
                    // Updating in place retains the GUID and user settings, including disabled simulation.
                    profile.name = characterId + "_OriginalSecondaryMotion";
                    profile.characterId = characterId;
                    profile.outfitId = outfit;
                    profile.originalAlgorithmRecovered = false;
                    profile.bones = bones;
                    profile.colliders = colliders;
                    profile.links = links;
                    profile.garmentDrivers = garmentDrivers;
                    if (existing == null) AssetDatabase.CreateAsset(profile, assetPath);
                    else EditorUtility.SetDirty(profile);
                    reports.Add(new
                    {
                        characterId, outfitId = outfit, prefabPath, assetPath,
                        sourceBones = allBones.Length,
                        sourceEnabledBones = allBones.Count(Enabled),
                        presentSourceBones = allBones.Count(b => (bool)b["presentInAssembledModel"]),
                        sourceEndpoints = allBones.Count(b => !(bool)b["presentInAssembledModel"]),
                        effectiveBones = bones.Length,
                        effectiveSegments = bones.Count(b => b.tip.sqrMagnitude > MinimumTipLengthSquared),
                        type0Bones = bones.Count(b => b.sourceDynamicType == 0),
                        type1Bones = bones.Count(b => b.sourceDynamicType == 1),
                        zeroTipType1 = bones.Count(b => b.sourceDynamicType == 1 && b.tip.sqrMagnitude <= MinimumTipLengthSquared),
                        sourceColliders = ((JArray)character["staticColliders"]).Count,
                        effectiveColliders = colliders.Length,
                        sourceChains = ((JArray)character["chains"]).Count,
                        effectiveLinks = links.Length,
                        sourceGarmentDrivers = ((JArray)garmentCharacter["drivers"]).Count,
                        garmentDrivers = garmentDrivers.Length,
                        garmentSourceHashes = garmentCharacter["sources"].DeepClone(),
                        preservedExistingSettings = existing != null,
                        simulationEnabled = profile.simulationEnabled,
                        responseScale = profile.responseScale, inertia = profile.inertia, maxAngle = profile.maxAngle,
                        sourceHashes = character["sources"].DeepClone(), skipped
                    });
                }
                catch (Exception error) { errors.Add(characterId + ": " + error.GetType().Name + ": " + error.Message); }
            }
            AssetDatabase.SaveAssets();
            Directory.CreateDirectory("BuildReports");
            File.WriteAllText("BuildReports/secondary-motion-import.json", JsonConvert.SerializeObject(new
            {
                schema = 1, originalAlgorithmRecovered = false, sourceFile = SourceFile,
                sourceFileSha256 = Hash(SourceFile), colliderEvidenceSha256 = Hash(SourceRoot + "/collider-encoding-evidence.json"),
                garmentSourceFile = GarmentSourceFile, garmentSourceSha256 = Hash(GarmentSourceFile),
                adaptation = new[] {
                    "type0 collider uses source A as center and float_A as sphere radius",
                    "type1 collider adapts B.x as local X/Y/Z axis and B.y as full axis segment length; original half/full extent semantics are not recovered",
                    "type2 collider uses a verified named direct main-bone child as its endpoint; unknown chains are skipped",
                    "point radius and mask are taken from the actual source child dynamicCollider; source collider type4 disables that point collision",
                    "source dynamicType1 may retain a zero tip for angle inertia; no synthetic endpoint is created",
                    "Skin/Bust/Breast are excluded; source data does not establish native solver equations",
                    "garment profiles preserve original SkirtBone targets, same-outfit UpLeg references, inner/outer coefficients and angle limits",
                    "garment rotation driving is an explicit runtime adaptation from an authored baseline; native inner/outer evaluation, Euler order and connection-axis formulas are not recovered; source contains no translation-driver parameters"
                }, profiles = reports.Count, characters = reports, errors
            }, Formatting.Indented), new UTF8Encoding(false));
            if (errors.Count != 0) throw new InvalidOperationException("Secondary-motion import failed: " + string.Join("; ", errors));
            Debug.Log("CAMPUS_SECONDARY_MOTION_IMPORT profiles=" + reports.Count + " errors=0");
        }

        static void ValidateSourceBones(IEnumerable<JObject> bones, Dictionary<string, Transform[]> transforms)
        {
            foreach (var bone in bones)
            {
                string name = (string)bone["boneName"], parent = (string)bone["parentName"];
                if (Excluded(name)) throw new InvalidDataException("Out-of-scope body dynamic in portable source: " + name);
                if ((bool)bone["presentInAssembledModel"])
                {
                    var target = RequireTransform(transforms, name);
                    if (target.parent == null || target.parent.name != parent)
                        throw new InvalidDataException("Source dynamic bone parent differs from prefab: " + name + " -> " + parent);
                }
                else
                {
                    if (!name.EndsWith("_End", StringComparison.Ordinal))
                        throw new InvalidDataException("Non-endpoint source bone is missing from assembled character: " + name);
                    RequireTransform(transforms, parent);
                }
            }
        }

        static ShowcaseSecondaryMotionProfile.Driver[] BuildGarmentDrivers(JObject character, JObject physicsCharacter,
            Dictionary<string, Transform[]> transforms, List<object> skipped)
        {
            var output = new List<ShowcaseSecondaryMotionProfile.Driver>();
            var targetNames = new HashSet<string>(StringComparer.Ordinal);
            var bodyHashes = new HashSet<string>(((JArray)physicsCharacter["sources"]).Cast<JObject>()
                .Where(s => (string)s["part"] == "body").Select(s => (string)s["sha256"]), StringComparer.OrdinalIgnoreCase);
            foreach (var source in ((JArray)character["drivers"]).Cast<JObject>())
            {
                string name = (string)source["boneName"];
                if (!Enabled(source)) { Skip(skipped, "garmentDriver", name, "component disabled"); continue; }
                if (!bodyHashes.Contains((string)source["sourceSha256"]))
                    throw new InvalidDataException("Garment driver body source hash differs from selected outfit: " + name);
                if (!targetNames.Add(name)) throw new InvalidDataException("Duplicate original garment driver target: " + name);
                var target = RequireTransform(transforms, name);
                string referenceName = (string)source["reference"]["name"];
                var reference = RequireTransform(transforms, referenceName);
                if (target.parent == null || target.parent.name != (string)source["target"]["parentName"]
                    || reference.parent == null || reference.parent.name != (string)source["reference"]["parentName"])
                    throw new InvalidDataException("Original garment driver hierarchy differs from prefab: " + name);
                if (name != (string)source["target"]["name"] || !name.EndsWith("Skirt_A", StringComparison.Ordinal)
                    || !((name.StartsWith("Left", StringComparison.Ordinal) && referenceName == "LeftUpLeg")
                        || (name.StartsWith("Right", StringComparison.Ordinal) && referenceName == "RightUpLeg")))
                    throw new InvalidDataException("Unsupported original skirt target/reference pairing: " + name + " -> " + referenceName);
                int rotationOrder = (int)source["rotationOrder"], connectionAxis = (int)source["connectionAxis"];
                if (rotationOrder != 0 || connectionAxis != 0)
                    throw new InvalidDataException("Unverified original garment rotation/connection enum on " + name);
                var minimum = ArrayVector(source["limitMin"]);
                var maximum = ArrayVector(source["limitMax"]);
                if (minimum.x > maximum.x || minimum.y > maximum.y || minimum.z > maximum.z)
                    throw new InvalidDataException("Inverted original garment angle limits on " + name);
                output.Add(new ShowcaseSecondaryMotionProfile.Driver
                {
                    boneName = name, referenceBoneName = referenceName,
                    rotationOrder = rotationOrder, connectionAxis = connectionAxis,
                    inner = ArrayVector(source["innerCoefficient"]), outer = ArrayVector(source["outerCoefficient"]),
                    minAngles = minimum, maxAngles = maximum
                });
            }
            return output.ToArray();
        }

        static ShowcaseSecondaryMotionProfile.Bone[] BuildBones(JObject[] allBones, Dictionary<string, JObject> sources,
            Dictionary<string, Transform[]> transforms, List<object> skipped)
        {
            var output = new List<ShowcaseSecondaryMotionProfile.Bone>();
            foreach (var source in allBones)
            {
                string name = (string)source["boneName"];
                if (!Enabled(source)) { Skip(skipped, "bone", name, "component disabled"); continue; }
                if (!(bool)source["presentInAssembledModel"]) { Skip(skipped, "bone", name, "source endpoint retained as parent tip only"); continue; }
                int dynamicType = (int)source["dynamicType"];
                if (dynamicType != 0 && dynamicType != 1) { Skip(skipped, "bone", name, "unsupported original dynamicType " + dynamicType); continue; }
                var directChildren = new List<JObject>();
                foreach (string childName in ((JArray)source["dynamicChildNames"]).Values<string>())
                {
                    if (!sources.TryGetValue(childName, out var child) || !Enabled(child)) continue;
                    if ((string)child["parentName"] != name || !((JArray)source["childNames"]).Values<string>().Contains(childName))
                        throw new InvalidDataException("Source dynamic child is not a direct child: " + name + " -> " + childName);
                    directChildren.Add(child);
                }
                var nonzero = directChildren.Where(c => ArrayVector(c["localPosition"]).sqrMagnitude > MinimumTipLengthSquared).ToArray();
                if (nonzero.Length > 1) { Skip(skipped, "bone", name, "ambiguous nonzero direct dynamic children: " + string.Join(",", nonzero.Select(c => (string)c["boneName"]))); continue; }
                JObject tipSource = nonzero.Length == 1 ? nonzero[0] : null;
                if (tipSource == null && dynamicType == 0)
                { Skip(skipped, "bone", name, directChildren.Count == 0 ? "type0 has no enabled direct dynamic child" : "type0 direct dynamic children have zero length"); continue; }
                if (tipSource == null && directChildren.Count == 1) tipSource = directChildren[0];
                Vector3 tip = tipSource != null ? ArrayVector(tipSource["localPosition"]) : Vector3.zero;
                string childNameForOutput = tipSource != null ? (string)tipSource["boneName"] : "";
                if (tipSource != null && (bool)tipSource["presentInAssembledModel"] && RequireTransform(transforms, childNameForOutput).parent != RequireTransform(transforms, name))
                    throw new InvalidDataException("Prefab dynamic child is not a direct child: " + name + " -> " + childNameForOutput);
                var collider = tipSource?["dynamicCollider"] as JObject;
                int pointType = collider != null ? (int)collider["type"] : 4;
                var limits = (JObject)source["limitInfo"];
                output.Add(new ShowcaseSecondaryMotionProfile.Bone
                {
                    name = name, childName = childNameForOutput, category = Category((string)source["part"], name),
                    sourceDynamicType = dynamicType, tip = tip,
                    damping = Number(source["damping"]), stiffness = Number(source["stiffness"]), spring = Number(source["spring"]),
                    mass = Number(source["mass"]), rootWeight = Number(source["rootWeight"]),
                    pointRadius = collider != null ? Nonnegative(collider["float_A"]) : 0,
                    collisionMask = pointType == 4 || collider == null ? 0 : (int)collider["collisionMask"],
                    useLimits = (int)limits["useLimit"] != 0,
                    minAngles = new Vector3(Number(limits["axisX"]["x"]), Number(limits["axisY"]["x"]), Number(limits["axisZ"]["x"])),
                    maxAngles = new Vector3(Number(limits["axisX"]["y"]), Number(limits["axisY"]["y"]), Number(limits["axisZ"]["y"]))
                });
            }
            return output.ToArray();
        }

        static ShowcaseSecondaryMotionProfile.Collider[] BuildColliders(JArray sources, Dictionary<string, Transform[]> transforms, List<object> skipped)
        {
            var output = new List<ShowcaseSecondaryMotionProfile.Collider>();
            foreach (var source in sources.Cast<JObject>())
            {
                string name = (string)source["boneName"];
                if (!Enabled(source)) { Skip(skipped, "collider", name, "component disabled"); continue; }
                var transform = RequireTransform(transforms, name);
                var data = (JObject)source["staticCollider"];
                int type = (int)data["type"], axis = 0;
                string endName = "";
                float length = 0;
                if (type == 1)
                {
                    float sourceAxis = Number(data["vector3_B"]["x"]);
                    axis = (int)sourceAxis;
                    if (sourceAxis != axis || axis < 0 || axis > 2)
                        throw new InvalidDataException("Invalid source encoded capsule axis: " + name);
                    length = Nonnegative(data["vector3_B"]["y"]);
                }
                else if (type == 2)
                {
                    endName = MainChild(name);
                    if (endName == null || !((JArray)source["childNames"]).Values<string>().Contains(endName))
                    { Skip(skipped, "collider", name, "type2 direct main-bone endpoint unconfirmed"); continue; }
                    var end = RequireTransform(transforms, endName);
                    if (end.parent != transform) throw new InvalidDataException("Type2 collider main endpoint is not a direct prefab child: " + name + " -> " + endName);
                    length = end.localPosition.magnitude;
                    if (length * length <= MinimumTipLengthSquared) { Skip(skipped, "collider", name, "type2 verified main-bone endpoint has zero length"); continue; }
                }
                else if (type != 0) { Skip(skipped, "collider", name, "unsupported static collider type " + type); continue; }
                output.Add(new ShowcaseSecondaryMotionProfile.Collider
                {
                    boneName = name, endBoneName = endName, sourceType = type, mask = (int)data["collisionMask"], axis = axis,
                    center = ObjectVector(data["vector3_A"]), length = length,
                    radiusA = Nonnegative(data["float_A"]), radiusB = Nonnegative(data["float_B"])
                });
            }
            return output.ToArray();
        }

        static ShowcaseSecondaryMotionProfile.Link[] BuildLinks(JArray sources, Dictionary<string, JObject> bones,
            ShowcaseSecondaryMotionProfile.Bone[] imported, List<object> skipped)
        {
            var output = new List<ShowcaseSecondaryMotionProfile.Link>();
            var particleNames = new HashSet<string>(imported.Where(b => b.tip.sqrMagnitude > MinimumTipLengthSquared).Select(b => b.childName));
            foreach (var chain in sources.Cast<JObject>())
            {
                string name = (string)chain["boneName"];
                if (!Enabled(chain)) { Skip(skipped, "chain", name, "component disabled"); continue; }
                int layerIndex = 0;
                foreach (var layer in ((JArray)chain["layers"]).Cast<JObject>())
                {
                    int index = layerIndex++;
                    if ((int)layer["active"] == 0) continue;
                    var names = ((JArray)layer["boneNames"]).Values<string>().ToArray();
                    if (names.Length < 2) { Skip(skipped, "chain", name, "active layer has fewer than two nodes: " + index); continue; }
                    float radius = Nonnegative(layer["radius"]);
                    int pairCount = names.Length - 1 + ((int)layer["around"] != 0 ? 1 : 0);
                    for (int i = 0; i < pairCount; i++)
                    {
                        string a = names[i], b = names[(i + 1) % names.Length];
                        if (a == b || !bones.TryGetValue(a, out var aSource) || !bones.TryGetValue(b, out var bSource) || !Enabled(aSource) || !Enabled(bSource)
                            || !particleNames.Contains(a) || !particleNames.Contains(b))
                        { Skip(skipped, "link", name, "layer " + index + " pair has no enabled exported tail particle: " + a + " -> " + b); continue; }
                        output.Add(new ShowcaseSecondaryMotionProfile.Link { a = a, b = b, radius = radius });
                    }
                }
            }
            return output.ToArray();
        }

        static string MainChild(string name)
        {
            foreach (string side in new[] { "Left", "Right" })
            {
                if (name == side + "Shoulder") return side + "Arm";
                if (name == side + "Arm") return side + "ForeArm";
                if (name == side + "ForeArm") return side + "Hand";
                if (name == side + "UpLeg") return side + "Leg";
                if (name == side + "Leg") return side + "Foot";
                if (name == side + "Foot") return side + "ToeBase";
            }
            // Hand has several finger children, and Head has several facial branches: no guessed endpoint.
            return null;
        }
        static Transform RequireTransform(Dictionary<string, Transform[]> map, string name)
        {
            if (string.IsNullOrEmpty(name) || !map.TryGetValue(name, out var matches) || matches.Length != 1)
                throw new InvalidDataException("Missing or ambiguous prefab bone: " + name);
            return matches[0];
        }
        static bool Enabled(JObject source) => (bool?)source["enabled"] == true;
        static bool Excluded(string name) => new[] { "skin", "bust", "breast" }.Any(word => name.IndexOf(word, StringComparison.OrdinalIgnoreCase) >= 0);
        static string Category(string part, string name)
        {
            if (part == "hair") return "hair";
            return new[] { "acce", "ribbon", "necklace", "tie", "strap", "pendant", "belt", "chain" }
                .Any(word => name.IndexOf(word, StringComparison.OrdinalIgnoreCase) >= 0) ? "accessory" : "clothing";
        }
        static float Number(JToken token)
        {
            if (token == null) throw new InvalidDataException("Missing numeric source parameter.");
            float value = (float)token;
            if (float.IsNaN(value) || float.IsInfinity(value)) throw new InvalidDataException("Nonfinite source parameter.");
            return value;
        }
        static float Nonnegative(JToken token)
        {
            float value = Number(token);
            if (value < 0) throw new InvalidDataException("Negative source length or radius.");
            return value;
        }
        static Vector3 ArrayVector(JToken token)
        {
            if (!(token is JArray values) || values.Count != 3) throw new InvalidDataException("Expected a source Vector3 array.");
            return new Vector3(Number(values[0]), Number(values[1]), Number(values[2]));
        }
        static Vector3 ObjectVector(JToken token) => new Vector3(Number(token["x"]), Number(token["y"]), Number(token["z"]));
        static void Skip(List<object> entries, string kind, string name, string reason) => entries.Add(new { kind, name, reason });
        static string Hash(string path)
        {
            using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(File.ReadAllBytes(path))).Replace("-", "").ToLowerInvariant();
        }
    }
}
