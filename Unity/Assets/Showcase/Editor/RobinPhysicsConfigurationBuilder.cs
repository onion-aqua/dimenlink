using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    /// <summary>
    /// Explicit external-avatar adaptation. The archive contains no Robin ActorSwing data.
    /// Existing regional ActorSwing records supply coefficients; topology and collision geometry
    /// come from this assembled Robin rig. It is not an original Robin physics reconstruction.
    /// </summary>
    public static class RobinPhysicsConfigurationBuilder
    {
        public const string OutfitId = "robin-trial-0000";
        const string DonorPath = "Assets/ShowcasePhysicsSource/Original/fktn-casl-0000.json";
        const string SourceFbxPath = "Assets/ExternalAvatars/Robin/Source/Robin.fbx";
        const int HairMask = 1, GarmentMask = 2, AccessoryMask = 4;
        const string Part = "external-robin";

        sealed class PathInfo
        {
            public string region;
            public Transform[] nodes;
        }

        sealed class BuildContext
        {
            public Transform root;
            public Dictionary<string, Transform> bones;
            public readonly List<JObject> components = new List<JObject>();
            public readonly Dictionary<Transform, JObject> dynamic = new Dictionary<Transform, JObject>();
            public readonly List<object> colliderFits = new List<object>();
            public long nextId = 1000000000;
        }

        /// <summary>Call on the assembled, neutrally posed instance before animation/physics initialization.</summary>
        public static ShowcaseOriginalPhysicsProfile Build(GameObject root, string outputFolder)
        {
            if (root == null) throw new ArgumentNullException(nameof(root));
            outputFolder = outputFolder.Replace('\\', '/').TrimEnd('/');
            if (!outputFolder.StartsWith("Assets/Resources/Showcase/External/Robin/", StringComparison.Ordinal))
                throw new ArgumentException("Robin generated physics must stay in its external resource directory.", nameof(outputFolder));
            Directory.CreateDirectory(Absolute(outputFolder));
            var donor = JObject.Parse(File.ReadAllText(Absolute(DonorPath)));
            var donorComponents = ((JArray)donor["parts"]).SelectMany(p => (JArray)p["components"]).Cast<JObject>().ToArray();
            Func<string, JObject> donorBone = name => donorComponents.Single(c =>
                (string)c["class"] == "ActorSwingDynamicBone" && (string)c["bone"]["name"] == name);
            var all = BreadthFirst(root.transform).ToArray();
            var duplicateNames = all.GroupBy(t => t.name).Where(g => g.Count() != 1).Select(g => g.Key).ToArray();
            if (duplicateNames.Length != 0) throw new InvalidOperationException("Robin physics requires unique bone names: " + string.Join(", ", duplicateNames));
            var context = new BuildContext { root = root.transform, bones = all.ToDictionary(t => t.name) };
            RequireBone(context, "Bip001 Pelvis");
            var eligible = all.Where(t => Region(t.name) != null).ToArray();
            var eligibleSet = new HashSet<Transform>(eligible);
            var paths = new List<PathInfo>();
            foreach (var start in eligible)
            {
                if (start.parent != null && eligibleSet.Contains(start.parent)) continue;
                var nodes = new List<Transform> { start };
                while (true)
                {
                    var children = nodes[nodes.Count - 1].Cast<Transform>()
                        .Where(t => eligibleSet.Contains(t) && Region(t.name) == Region(start.name)).ToArray();
                    if (children.Length == 0) break;
                    // Geometric reach chooses one main path. Unselected fork branches retain skinning
                    // and inherit motion from their nearest selected ancestor; they are not discarded.
                    var chosen = children.OrderByDescending(t => Reach(t, eligibleSet)).ThenBy(t => t.name, StringComparer.Ordinal).First();
                    nodes.Add(chosen);
                }
                if (nodes.Count >= 2) paths.Add(new PathInfo { region = Region(start.name), nodes = nodes.ToArray() });
            }
            var selected = new HashSet<Transform>(paths.SelectMany(p => p.nodes));
            foreach (var path in paths)
                for (int i = 0; i < path.nodes.Length; i++)
                {
                    string sourceName;
                    switch (path.region)
                    {
                        case "garment": sourceName = i == 0 ? "LeftBackSkirt1_S" : "LeftBackSkirt2_S"; break;
                        case "sleeve": sourceName = i == 0 ? "LeftArmSleeve1_S" : "LeftArmSleeve2_S"; break;
                        default: sourceName = i == 0 ? "LeftBackInHair1_S" : "LeftBackInHair2_S_End"; break;
                    }
                    JObject source = donorBone(sourceName);
                    var data = (JObject)source["data"].DeepClone();
                    int mask = path.region == "hair" ? HairMask : path.region == "accessory" ? AccessoryMask : GarmentMask;
                    // Sphere size and dynamics remain donor values. Only region membership changes.
                    data["dynamicCollider"]["collisionMask"] = (int)data["dynamicCollider"]["type"] == 4 ? 0 : mask;
                    data["referenceLimitInfo"] = new JObject {
                        ["bone"] = Pointer(0), ["min"] = Flags(), ["max"] = Flags()
                    };
                    data["modelingTransform"] = Modeling(path.nodes[i], root.transform);
                    var component = Record(context, "ActorSwingDynamicBone", path.nodes[i], data);
                    component["adaptation"] = new JObject {
                        ["mode"] = "regional-donor-adaptation", ["region"] = path.region,
                        ["pathRoot"] = path.nodes[0].name, ["pathIndex"] = i,
                        ["donorFile"] = DonorPath, ["donorComponentPathId"] = source["component_path_id"].DeepClone(),
                        ["donorBone"] = sourceName,
                        ["unchangedDynamics"] = "dynamicType/resetType/damping/stiffness/spring/pendulum/pendulumRange/mass/rootWeight/axisAdd/wind/limits",
                        ["adaptedFields"] = new JArray("host bone/TRS", "modelingTransform", "dynamicCollider.collisionMask", "referenceLimitInfo cleared across rigs")
                    };
                    context.dynamic.Add(path.nodes[i], component);
                }

            FitColliders(context);
            int skirtLayers = AddSkirtRing(context, paths.Where(p => p.region == "garment").ToArray(), donorComponents);

            // Register generated components in the actual target hierarchy's BFS order. Multiple
            // records on one transform retain their creation order, like a component list.
            var order = all.SelectMany(t => context.components.Where(c => (string)c["bone"]["name"] == t.name)).ToArray();
            if (order.Length != context.components.Count) throw new InvalidOperationException("Generated component registration coverage differs.");
            var regionCounts = paths.GroupBy(p => p.region).ToDictionary(g => g.Key, g => g.Sum(p => p.nodes.Length));
            var pathCounts = paths.GroupBy(p => p.region).ToDictionary(g => g.Key, g => g.Count());
            var coverage = eligible.Select(t => new {
                bone = t.name, region = Region(t.name), independentlySimulated = selected.Contains(t),
                selectedAncestor = NearestSelectedAncestor(t, selected)?.name,
                disposition = selected.Contains(t) ? "active main path" : NearestSelectedAncestor(t, selected) != null ? "passive branch follows ancestor skinning" : "single-node ornament retained in authored pose"
            }).ToArray();
            var report = new {
                mode = "external-adaptation", originalRobinPhysics = false, sourceArchiveContainsPhysicsConfiguration = false,
                donorConfiguration = DonorPath, donorSha256 = Hash(Absolute(DonorPath)), sourceFbx = SourceFbxPath,
                sourceFbxSha256 = Hash(Absolute(SourceFbxPath)), hipsBone = "Bip001 Pelvis",
                eligibleNodes = eligible.Length, simulatedNodes = selected.Count, paths = paths.Count,
                regionNodeCounts = regionCounts, regionPathCounts = pathCounts,
                passiveNodes = eligible.Length - selected.Count,
                createdSkeletonEndpoints = 0, interpolatedBoneLengths = 0,
                coordinatePolicy = "Unity FBX import metres. Existing local TRS and measured child vectors retained; no skeleton rescaling or guessed terminal length.",
                dynamicsPolicy = "Regional donor float values and signed Euler/Slide limit values retained. Target major links use the same local X longitudinal convention; this is a cross-model starting preset, not equivalent original Robin dynamics.",
                topologyPolicy = "One longest existing path per eligible root; fork branches remain parented and skinned. No dynamic transform has more than one dynamic child.",
                colliders = context.colliderFits, activeSkirtLayers = skirtLayers,
                skirtTopology = "Measured radial ordering of the eight garment panel paths; explicit adapted collision rings, not a recovered Robin cloth topology.",
                coverage,
                limits = new[] { "Archive supplies no original Robin solver parameters or animation.", "Passive side forks inherit their parent motion rather than having independent spring states.", "Capsule radii use documented proportions fitted from this rig; visual validation is still required.", "No claim of original-game Robin physics, cloth self-collision, or all-pose penetration prevention." }
            };
            var json = new JObject {
                ["schema"] = 1, ["outfitId"] = OutfitId, ["characterId"] = "robin",
                ["configurationKind"] = "external-adaptation", ["originalRobinPhysics"] = false,
                ["parts"] = new JArray(new JObject { ["part"] = Part, ["components"] = new JArray(context.components) }),
                ["componentRegistrationOrder"] = new JArray(new JObject {
                    ["part"] = Part, ["componentPathIds"] = new JArray(order.Select(c => c["component_path_id"].DeepClone()))
                }),
                ["adaptationReport"] = JObject.FromObject(report)
            };
            string jsonPath = outputFolder + "/" + OutfitId + "-physics.json";
            File.WriteAllText(Absolute(jsonPath), json.ToString(Formatting.Indented) + "\n");
            File.WriteAllText(Absolute(outputFolder + "/robin-physics-adaptation-report.json"), JsonConvert.SerializeObject(report, Formatting.Indented) + "\n");
            AssetDatabase.Refresh();
            string profilePath = outputFolder + "/RobinPhysics.asset";
            var profile = AssetDatabase.LoadAssetAtPath<ShowcaseOriginalPhysicsProfile>(profilePath);
            bool create = profile == null;
            if (create) profile = ScriptableObject.CreateInstance<ShowcaseOriginalPhysicsProfile>();
            profile.name = "RobinExternalPhysics"; profile.characterId = "robin"; profile.outfitId = OutfitId;
            profile.hipsBoneName = "Bip001 Pelvis";
            profile.originalConfiguration = AssetDatabase.LoadAssetAtPath<TextAsset>(jsonPath);
            if (profile.originalConfiguration == null) throw new InvalidOperationException("Generated Robin JSON was not imported.");
            profile.configurationSha256 = Hash(Absolute(jsonPath));
            profile.sourceDynamicBones = context.dynamic.Count;
            profile.sourceStaticColliders = context.components.Count(c => (string)c["class"] == "ActorSwingStaticBone");
            profile.sourceChains = skirtLayers == 0 ? 0 : 1;
            profile.sourceHairDrivers = profile.sourceSkirtDrivers = 0;
            if (create) AssetDatabase.CreateAsset(profile, profilePath); else EditorUtility.SetDirty(profile);
            AssetDatabase.SaveAssets();
            // Parse through the production reader, and independently assert the host's branch rule.
            var parsed = OriginalPhysicsConfiguration.Parse(profile);
            if (parsed.components.Length != context.components.Count) throw new InvalidOperationException("Robin generated profile round-trip differs.");
            foreach (var node in selected)
                if (node.Cast<Transform>().Count(selected.Contains) > 1) throw new InvalidOperationException("Generated Robin branch is unsupported: " + node.name);
            Debug.Log($"ROBIN_PHYSICS_ADAPTER nodes={profile.sourceDynamicBones} paths={paths.Count} colliders={profile.sourceStaticColliders} skirtLayers={skirtLayers} originalRobinPhysics=false");
            return profile;
        }

        static string Region(string name)
        {
            if (name.StartsWith("Ctr_", StringComparison.Ordinal) && name.Contains("Hair")) return "hair";
            if (name.StartsWith("Ctr_", StringComparison.Ordinal) && name.Contains("Skirt")) return "garment";
            if (name.StartsWith("Skn_", StringComparison.Ordinal) && name.Contains("Sleeve")) return "sleeve";
            if (name.StartsWith("Ctr_", StringComparison.Ordinal) &&
                new[] { "Earring", "Lingdai", "BowTie", "Tape" }.Any(name.Contains)) return "accessory";
            if (name.StartsWith("Ctr_L_Wings_", StringComparison.Ordinal) || name.StartsWith("Ctr_R_Wings_", StringComparison.Ordinal)) return "accessory";
            return null;
        }

        static float Reach(Transform node, HashSet<Transform> eligible)
        {
            var children = node.Cast<Transform>().Where(t => eligible.Contains(t) && Region(t.name) == Region(node.name)).ToArray();
            return node.localPosition.magnitude + (children.Length == 0 ? 0 : children.Max(t => Reach(t, eligible)));
        }

        static IEnumerable<Transform> BreadthFirst(Transform root)
        {
            var queue = new Queue<Transform>(); queue.Enqueue(root);
            while (queue.Count != 0) { var t = queue.Dequeue(); yield return t; foreach (Transform child in t) queue.Enqueue(child); }
        }

        static Transform NearestSelectedAncestor(Transform node, HashSet<Transform> selected)
        { for (var p = node.parent; p != null; p = p.parent) if (selected.Contains(p)) return p; return null; }

        static JObject Record(BuildContext context, string type, Transform bone, JObject data)
        {
            var result = new JObject {
                ["class"] = type, ["component_path_id"] = context.nextId++, ["enabled"] = true,
                ["script"] = new JObject { ["class"] = type, ["namespace"] = "Campus.Showcase.ExternalAdapter", ["assembly"] = "GeneratedAdapterData" },
                ["bone"] = new JObject { ["name"] = bone.name, ["parent_name"] = bone.parent?.name,
                    ["path"] = AnimationUtility.CalculateTransformPath(bone, context.root),
                    ["local_position"] = Vector(bone.localPosition), ["local_rotation"] = Rotation(bone.localRotation), ["local_scale"] = Vector(bone.localScale) },
                ["bone_exists_in_assembled_character"] = true, ["data"] = data, ["resolved_references"] = new JArray()
            };
            context.components.Add(result); return result;
        }

        static void FitColliders(BuildContext context)
        {
            var root = context.root; var b = context.bones;
            var face = root.GetComponentsInChildren<SkinnedMeshRenderer>(true).FirstOrDefault(r => r.name == "Robin_Face");
            if (face == null) throw new InvalidOperationException("Robin Face bounds are needed to fit the head collider.");
            float headRadius = Mathf.Max(face.bounds.extents.x, face.bounds.extents.y * .70f);
            Sphere(context, b["Bip001 Head"], face.bounds.center, headRadius, HairMask | AccessoryMask,
                "Head sphere: max(face half-width, 0.70 * face half-height), fitted to Face renderer bounds");
            float halfShoulder = Vector3.Distance(b["Bip001 L UpperArm"].position, b["Bip001 R UpperArm"].position) * .5f;
            float halfHip = Vector3.Distance(b["Bip001 L Thigh"].position, b["Bip001 R Thigh"].position) * .5f;
            Capsule(context, b["Bip001 Spine"], b["Bip001 Spine2"], halfShoulder * .48f, HairMask | GarmentMask | AccessoryMask,
                "Torso capsule: 0.48 * half distance between upper-arm roots");
            Sphere(context, b["Bip001 Pelvis"], b["Bip001 Pelvis"].position, halfHip * .90f, GarmentMask,
                "Pelvis sphere: 0.90 * half distance between thigh roots");
            foreach (string side in new[] { "L", "R" })
            {
                Capsule(context, b["Bip001 " + side + " Thigh"], b["Bip001 " + side + " Calf"], halfHip * .65f, GarmentMask,
                    "Thigh capsule: 0.65 * half distance between thigh roots");
                var upper = b["Bip001 " + side + " UpperArm"]; var fore = b["Bip001 " + side + " Forearm"]; var hand = b["Bip001 " + side + " Hand"];
                Capsule(context, upper, fore, Vector3.Distance(upper.position, fore.position) * .13f, HairMask | GarmentMask | AccessoryMask,
                    "Upper arm capsule: 0.13 * measured upper-arm length");
                Capsule(context, fore, hand, Vector3.Distance(fore.position, hand.position) * .10f, GarmentMask,
                    "Forearm capsule: 0.10 * measured forearm length");
            }
        }

        static void Sphere(BuildContext context, Transform host, Vector3 worldCenter, float worldRadius, int mask, string rule)
        {
            float scale = MinScale(host); Positive(worldRadius, "sphere radius");
            var collider = RawCollider(0, mask, host.InverseTransformPoint(worldCenter), Vector3.zero, worldRadius / scale, worldRadius / scale);
            Record(context, "ActorSwingStaticBone", host, new JObject { ["staticCollider"] = collider });
            context.colliderFits.Add(new { host = host.name, type = "Sphere", worldRadius, worldCenter = Vector(worldCenter), mask, rule, source = "target rig geometry fit; not original Robin data" });
        }

        static void Capsule(BuildContext context, Transform from, Transform to, float worldRadius, int mask, string rule)
        {
            float scale = MinScale(from); Positive(worldRadius, "capsule radius");
            Vector3 localEnd = from.InverseTransformPoint(to.position); int axis = Dominant(localEnd);
            float radius = worldRadius / scale, length = Mathf.Abs(localEnd[axis]); Positive(length, "capsule segment");
            var vectorB = new Vector3(axis, length + radius * 2, 0);
            var collider = RawCollider(1, mask, localEnd * .5f, vectorB, radius, radius);
            Record(context, "ActorSwingStaticBone", from, new JObject { ["staticCollider"] = collider });
            var projected = Vector3.zero; projected[axis] = localEnd[axis];
            context.colliderFits.Add(new { host = from.name, end = to.name, type = "Capsule", worldRadius,
                measuredLength = Vector3.Distance(from.position, to.position), axis,
                alignmentResidualWorld = (localEnd - projected).magnitude * scale, mask, rule,
                source = "target skeleton length/proportion fit; not original Robin data" });
        }

        static int AddSkirtRing(BuildContext context, PathInfo[] skirt, JObject[] donors)
        {
            if (skirt.Length != 8) throw new InvalidOperationException("Robin garment adapter expects the eight inspected skirt panel paths.");
            var hips = context.bones["Bip001 Pelvis"];
            skirt = skirt.OrderBy(p => {
                Vector3 v = context.root.InverseTransformVector(p.nodes[0].position - hips.position);
                return Mathf.Atan2(v.z, v.x);
            }).ToArray();
            int sharedCount = skirt.Min(p => p.nodes.Length);
            var donor = donors.Single(c => (string)c["class"] == "ActorSwingChain" && (string)c["bone"]["name"] == "Pelvis");
            var donorLayers = (JArray)donor["data"]["chains"]["layers"];
            var layers = new JArray();
            var references = new JArray();
            var roots = new JArray();
            for (int i = 0; i < skirt.Length; i++)
            {
                JObject component = context.dynamic[skirt[i].nodes[0]];
                roots.Add(Pointer((long)component["component_path_id"]));
                references.Add(Reference("rootBones[" + i + "]", component));
            }
            for (int depth = 0; depth < sharedCount; depth++)
            {
                var sourceLayer = donorLayers[Math.Min(depth, donorLayers.Count - 1)];
                var layer = new JObject {
                    ["active"] = depth == 0 ? 0 : 1, ["around"] = depth == 0 ? 0 : 1,
                    ["radius"] = sourceLayer["radius"].DeepClone(), ["smoothing"] = sourceLayer["smoothing"].DeepClone(), ["bones"] = new JArray()
                };
                for (int i = 0; i < skirt.Length; i++)
                {
                    var component = context.dynamic[skirt[i].nodes[depth]];
                    ((JArray)layer["bones"]).Add(Pointer((long)component["component_path_id"]));
                    references.Add(Reference($"chains.layers[{depth}].bones[{i}]", component));
                }
                layers.Add(layer);
            }
            var ring = Record(context, "ActorSwingChain", hips, new JObject { ["rootBones"] = roots, ["chains"] = new JObject { ["layers"] = layers } });
            ring["resolved_references"] = references;
            ring["adaptation"] = new JObject {
                ["mode"] = "generated-target-collision-ring", ["donorFile"] = DonorPath,
                ["donorComponentPathId"] = donor["component_path_id"].DeepClone(),
                ["policy"] = "Target panel roots sorted by measured XZ radial angle; only existing equal-depth points connected. Radius/smoothing repeated from nearest available source layer.",
                ["panelOrder"] = new JArray(skirt.Select(p => p.nodes[0].name))
            };
            return sharedCount - 1;
        }

        static JObject Reference(string field, JObject component) => new JObject {
            ["field"] = field, ["path_id"] = component["component_path_id"].DeepClone(), ["file_id"] = 0,
            ["target_type"] = "GeneratedAdapterRecord", ["target_class"] = "ActorSwingDynamicBone", ["bone_name"] = component["bone"]["name"].DeepClone()
        };
        static JObject Modeling(Transform t, Transform root) => new JObject {
            ["localPosition"] = Vector(t.localPosition), ["localRotation"] = new JObject { ["value"] = Rotation(t.localRotation) },
            ["position"] = Vector(root.InverseTransformPoint(t.position)), ["rotation"] = new JObject { ["value"] = Rotation(Quaternion.Inverse(root.rotation) * t.rotation) }
        };
        static JObject RawCollider(int type, int mask, Vector3 a, Vector3 b, float radiusA, float radiusB) => new JObject {
            ["type"] = type, ["collisionMask"] = mask, ["seatDynamicCorrectionDisableCollisionMask"] = 0,
            ["vector3_A"] = Vector(a), ["vector3_B"] = Vector(b), ["float_A"] = radiusA, ["float_B"] = radiusB
        };
        static JObject Vector(Vector3 v) => new JObject { ["x"] = v.x, ["y"] = v.y, ["z"] = v.z };
        static JObject Rotation(Quaternion q) => new JObject { ["x"] = q.x, ["y"] = q.y, ["z"] = q.z, ["w"] = q.w };
        static JObject Pointer(long id) => new JObject { ["m_FileID"] = 0, ["m_PathID"] = id };
        static JObject Flags() => new JObject { ["x"] = 0, ["y"] = 0, ["z"] = 0 };
        static Transform RequireBone(BuildContext context, string name) => context.bones.TryGetValue(name, out var result) ? result : throw new InvalidOperationException("Robin bone missing: " + name);
        static int Dominant(Vector3 v) => Mathf.Abs(v.x) >= Mathf.Abs(v.y) && Mathf.Abs(v.x) >= Mathf.Abs(v.z) ? 0 : Mathf.Abs(v.y) >= Mathf.Abs(v.z) ? 1 : 2;
        static float MinScale(Transform t) { float value = Mathf.Min(t.lossyScale.x, Mathf.Min(t.lossyScale.y, t.lossyScale.z)); Positive(value, "lossy scale"); return value; }
        static void Positive(float value, string name) { if (value <= 0 || !float.IsFinite(value)) throw new InvalidOperationException("Invalid target " + name); }
        static string Absolute(string path) => Path.GetFullPath(Path.Combine(Application.dataPath, "..", path));
        static string Hash(string path) { using (var sha = SHA256.Create()) return BitConverter.ToString(sha.ComputeHash(File.ReadAllBytes(path))).Replace("-", "").ToLowerInvariant(); }
    }
}
