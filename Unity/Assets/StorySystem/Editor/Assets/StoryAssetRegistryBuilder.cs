using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    public static class StoryAssetRegistryBuilder
    {
        const string RegistryPath = "Assets/Resources/StorySystem/AssetRegistry.asset";
        const string IndexPath = "Assets/StorySystem/Editor/Assets/LocalInputs/original-index.json";
        const string SampleRoot = "Assets/StorySystem/Imported/LocalAssets";
        const string EncounterBackgroundRoot = "Assets/Resources/StorySystem/EncounterBackgrounds";
        const string ReportPath = "Docs/story-system/ASSET_REGISTRY_STATUS.md";
        const string SampleActor = "fktn";
        const string SampleOutfit = "fktn-casl-0000";
        const string SampleBody = "mot_all_chr_cmmn_turn-005_in";
        const string SampleFace = "mot_all_chr_cmmn_facial-all-yowaki1-egao1_in";
        const string SampleScriptPath = "Assets/Resources/StorySystem/Scripts/adv_dear_fktn_001.json";
        const string SampleVoiceBank = "work/android_extract/decoded/resources/sud_vo_adv_dear_fktn_001.acb";

        [MenuItem("Window/CampusShowcase/Build Story Asset Registry")]
        public static void BuildDefault()
        {
            if (EditorApplication.isPlaying)
                throw new InvalidOperationException("Stop Play Mode to build the story asset registry.");
            AssetDatabase.Refresh();
            StoryGoldenMotionImporter.Import();

            var registry = AssetDatabase.LoadAssetAtPath<StoryAssetRegistry>(RegistryPath);
            var prior = registry?.Entries.Where(entry => entry.HasRuntimeReference)
                .ToDictionary(entry => entry.AssetId);
            var entries = new Dictionary<string, StoryAsset>(StringComparer.Ordinal);
            var originalRows = File.Exists(IndexPath)
                ? (JArray)JObject.Parse(File.ReadAllText(IndexPath))["assets"] : new JArray();
            AddShowcaseActors(entries);
            AddExplorationScenes(entries);
            AddSampleAssets(entries, originalRows);
            AddDualSampleAssets(entries);
            AddOriginalPerformance(entries);
            AddEncounterBackgrounds(entries);
            AddOriginalIndex(entries, originalRows);
            AddUnresolvedReferences(entries);

            foreach (var entry in entries.Values)
                if (prior != null && prior.TryGetValue(entry.AssetId, out var old) &&
                    entry.HasRuntimeReference && old.Guid == entry.Guid && old.SourceId == entry.SourceId &&
                    old.RuntimePath == entry.RuntimePath && old.ResourcesPath == entry.ResourcesPath &&
                    old.RuntimeKey == entry.RuntimeKey &&
                    old.CharacterId == entry.CharacterId && old.OutfitIds.SequenceEqual(entry.OutfitIds) &&
                    (entry.Status != StoryAssetStatus.RuntimeResolved || old.VerifiedBy != entry.VerifiedBy) &&
                    old.Status is StoryAssetStatus.RuntimeResolved or StoryAssetStatus.PlaybackVerified)
                {
                    entry.Status = old.Status;
                    entry.VerifiedBy = old.VerifiedBy;
                }

            if (registry == null)
            {
                Directory.CreateDirectory(Path.GetDirectoryName(RegistryPath));
                AssetDatabase.Refresh();
                registry = ScriptableObject.CreateInstance<StoryAssetRegistry>();
                AssetDatabase.CreateAsset(registry, RegistryPath);
            }
            registry.SetEntries(entries.Values.OrderBy(entry => entry.Type, StringComparer.Ordinal)
                .ThenBy(entry => entry.AssetId, StringComparer.Ordinal));
            Save(registry);
            Debug.Log($"STORY_ASSET_REGISTRY entries={registry.Entries.Count} " +
                      $"verified={entries.Values.Count(entry => entry.Status == StoryAssetStatus.PlaybackVerified)}");
        }

        public static void VerifyPlayback(string assetId, string evidence) =>
            VerifyPlaybackBatch(new Dictionary<string, string>(StringComparer.Ordinal) { [assetId] = evidence });

        public static void VerifyPlaybackBatch(IReadOnlyDictionary<string, string> evidenceByAssetId)
        {
            var registry = LoadForVerification();
            var verified = evidenceByAssetId.Select(item =>
            {
                if (string.IsNullOrWhiteSpace(item.Value))
                    throw new ArgumentException("Record the tested actor, playback path and observed result for " + item.Key);
                return (entry: RequireMapped(registry, item.Key), evidence: item.Value);
            }).ToArray();
            foreach (var (entry, evidence) in verified)
            {
                entry.Status = StoryAssetStatus.PlaybackVerified;
                entry.VerifiedBy = evidence;
            }
            Save(registry);
        }

        public static void RecordRuntimeResolution(string assetId)
        {
            var registry = LoadForVerification();
            var entry = RequireMapped(registry, assetId);
            if (entry.Status == StoryAssetStatus.PlaybackVerified) return;
            entry.Status = StoryAssetStatus.RuntimeResolved;
            Save(registry);
        }

        public static void RefreshRuntimeBindings(string catalogResourcePath)
        {
            var registry = LoadForVerification();
            var catalog = ShowcaseCatalogData.Load(catalogResourcePath)
                ?? throw new InvalidDataException("Showcase character catalog is unavailable.");
            var entries = registry.Entries.ToDictionary(entry => entry.AssetId, StringComparer.Ordinal);
            AddExplorationScenes(entries);
            AddEncounterBackgrounds(entries);
            var cast = new Dictionary<string, (GameObject model, ShowcaseReactionProfile profile,
                HashSet<string> expressions)>(StringComparer.Ordinal);

            foreach (var outfit in catalog.entries)
            {
                if (outfit.previewOnly || string.IsNullOrEmpty(outfit.resourcePath)) continue;
                var model = Resources.Load<GameObject>(outfit.resourcePath);
                var profile = Resources.Load<ShowcaseReactionProfile>(ShowcaseApp.ReactionPath(outfit));
                if (model == null || profile?.idle == null || profile.idle.legacy ||
                    model.GetComponentInChildren<SkinnedMeshRenderer>(true) == null)
                    continue;

                var expressions = ShowcaseEmotionPlayer.GetPlayableExpressions(model)
                    .Select(expression => expression.id).ToHashSet(StringComparer.Ordinal);
                cast.Add(outfit.id, (model, profile, expressions));
                if (!entries.ContainsKey("character." + outfit.id))
                    AddShowcaseActor(entries, outfit, model, profile, expressions);
            }

            bool changed = entries.Count != registry.Entries.Count;
            foreach (var entry in entries.Values)
            {
                if (!entry.HasRuntimeReference || entry.Type is not ("character" or "scene" or "body_motion" or "face_motion" or "expression") ||
                    entry.Status is not (StoryAssetStatus.Mapped or StoryAssetStatus.RuntimeResolved))
                    continue;
                bool resolves = entry.Type == "scene" ? IsPlayableScene(entry) :
                    entry.OutfitIds.Length > 0 && entry.OutfitIds.All(outfit =>
                        cast.TryGetValue(outfit, out var actor) && OutfitBindingResolves(entry, actor));
                var status = resolves ? StoryAssetStatus.RuntimeResolved : StoryAssetStatus.Mapped;
                if (entry.Status == status) continue;
                entry.Status = status;
                changed = true;
            }

            if (changed)
            {
                registry.SetEntries(entries.Values.OrderBy(entry => entry.Type, StringComparer.Ordinal)
                    .ThenBy(entry => entry.AssetId, StringComparer.Ordinal));
                EditorUtility.SetDirty(registry);
                AssetDatabase.SaveAssetIfDirty(registry);
            }
            Debug.Log($"STORY_RUNTIME_CATALOG characters={cast.Count} " +
                      $"scenes={entries.Values.Count(entry => entry.Type == "scene" && entry.IsPlaybackAvailable)} " +
                      $"backgrounds={entries.Values.Count(entry => entry.Type == "background" && entry.IsPlaybackAvailable)} " +
                      $"body={entries.Values.Count(entry => entry.Type == "body_motion" && entry.IsPlaybackAvailable)} " +
                      $"expressions={entries.Values.Count(entry => entry.Type == "expression" && entry.IsPlaybackAvailable)}");
        }

        static bool OutfitBindingResolves(StoryAsset entry,
            (GameObject model, ShowcaseReactionProfile profile, HashSet<string> expressions) actor)
        {
            if (entry.Type is "character" or "expression")
            {
                if (entry.RuntimePath != AssetDatabase.GetAssetPath(actor.model)) return false;
                return entry.Type == "character" || actor.expressions.Contains(entry.RuntimeKey);
            }
            bool original = entry.RuntimePath?.StartsWith(StoryOriginalPerformanceImporter.Output + "/", StringComparison.Ordinal) == true;
            if (entry.Asset is not AnimationClip clip || clip.legacy ||
                !original && !ProfileHasClip(actor.profile, clip, entry.SourceId))
                return false;
            var curves = AnimationUtility.GetCurveBindings(clip);
            var expected = entry.Type == "face_motion" ? typeof(SkinnedMeshRenderer) : typeof(Transform);
            return curves.Any(curve => curve.type == expected) &&
                curves.All(curve => ReactionCurveResolves(actor.model.transform, curve));
        }

        static bool ProfileHasClip(ShowcaseReactionProfile profile, AnimationClip clip, string sourceId) =>
            profile.idle == clip && profile.idleSourceId == sourceId ||
            profile.reactions.Concat(profile.videoCallReactions).Any(reaction =>
                reaction != null && reaction.clip == clip && reaction.sourceMotionId == sourceId);

        static bool ReactionCurveResolves(Transform root, EditorCurveBinding curve)
        {
            var target = string.IsNullOrEmpty(curve.path) ? root : root.Find(curve.path);
            if (target == null) return false;
            if (curve.type == typeof(Transform)) return true;

            const string blendShape = "blendShape.";
            return curve.type == typeof(SkinnedMeshRenderer) &&
                curve.propertyName.StartsWith(blendShape, StringComparison.Ordinal) &&
                target.GetComponent<SkinnedMeshRenderer>()?.sharedMesh?.GetBlendShapeIndex(
                    curve.propertyName.Substring(blendShape.Length)) >= 0;
        }

        static bool IsPlayableScene(StoryAsset entry)
        {
            var prefab = entry.LoadAsset<GameObject>();
            return prefab != null && prefab.GetComponent<ClassroomEnvironment>() != null &&
                prefab.transform.Find("Entrance") != null && prefab.transform.Find("ActorStand") != null &&
                prefab.transform.Find("Floor")?.GetComponent<BoxCollider>() != null;
        }

        static StoryAssetRegistry LoadForVerification()
        {
            if (EditorApplication.isPlaying)
                throw new InvalidOperationException("Record the verification after stopping Play Mode.");
            return AssetDatabase.LoadAssetAtPath<StoryAssetRegistry>(RegistryPath)
                ?? throw new InvalidOperationException("Build the story asset registry before recording verification.");
        }

        static StoryAsset RequireMapped(StoryAssetRegistry registry, string assetId)
        {
            var entry = registry.Entries.SingleOrDefault(candidate => candidate.AssetId == assetId);
            if (entry == null || !entry.CanLoadRuntimeReference() || entry.Status == StoryAssetStatus.Unsupported)
                throw new InvalidOperationException("A supported, resolved project reference is required for " + assetId);
            return entry;
        }

        static void Save(StoryAssetRegistry registry)
        {
            EditorUtility.SetDirty(registry);
            AssetDatabase.SaveAssets();
            WriteReport(registry);
        }

        static void AddShowcaseActors(Dictionary<string, StoryAsset> entries)
        {
            var catalog = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath)
                ?? throw new InvalidDataException("Showcase character catalog is unavailable.");
            foreach (var outfit in catalog.entries)
            {
                var prefab = Resources.Load<GameObject>(outfit.resourcePath);
                var profile = Resources.Load<ShowcaseReactionProfile>(ShowcaseApp.ReactionPath(outfit));
                var expressions = prefab == null ? Enumerable.Empty<string>() :
                    ShowcaseEmotionPlayer.GetPlayableExpressions(prefab).Select(expression => expression.id);
                AddShowcaseActor(entries, outfit, prefab, profile, expressions);
            }
        }

        static void AddShowcaseActor(Dictionary<string, StoryAsset> entries, ShowcaseCharacter actor, GameObject prefab,
            ShowcaseReactionProfile profile, IEnumerable<string> expressions)
        {
            string outfit = actor.id;
            string role = actor.CharacterId;
            Add(entries, $"character.{outfit}", role, "character", prefab, "prefab", role, outfit, outfit);
            if (prefab == null) return;

            if (profile != null)
            {
                Add(entries, $"body_motion.{role}.idle", profile.idleSourceId, "body_motion",
                    profile.idle, "animation_clip", role, outfit, track: "body");
                foreach (var reaction in profile.reactions.Concat(profile.videoCallReactions))
                {
                    if (reaction == null || string.IsNullOrEmpty(reaction.sourceMotionId)) continue;
                    string id = $"body_motion.{role}.{reaction.sourceMotionId}";
                    Add(entries, id, reaction.sourceMotionId, "body_motion", reaction.clip, "animation_clip",
                        role, outfit, track: "body");
                }

                int voiceCount = Math.Min(profile.voices.Length, profile.voiceSourceIds.Length);
                for (int index = 0; index < voiceCount; index++)
                {
                    string id = profile.voiceSourceIds[index];
                    Add(entries, $"voice.{role}.{id}", id, "voice", profile.voices[index], "audio_clip", role, outfit);
                }
            }

            foreach (string expression in expressions)
                Add(entries, $"expression.{role}.{expression}", expression, "expression",
                    prefab, "expression", role, outfit, expression, "face");

            foreach (var effect in ShowcaseCallEffects.GetPlayableEffects(prefab, outfit))
            {
                var particle = string.IsNullOrEmpty(effect.path) ? null : Resources.Load<GameObject>(effect.path);
                Add(entries, $"effect.{role}.{effect.id}", effect.id, "effect", particle,
                    "prefab", role, outfit, effect.id).Status = StoryAssetStatus.Unsupported;
            }
        }

        static void AddExplorationScenes(Dictionary<string, StoryAsset> entries)
        {
            const string sourceRoot = "Assets/ShowcaseClassroomSource";
            foreach (string folder in Directory.EnumerateDirectories(sourceRoot))
            {
                string settingsPath = Path.Combine(folder, "Render.json");
                if (!File.Exists(settingsPath)) continue;
                string source = (string)JObject.Parse(File.ReadAllText(settingsPath))["sourceScene"];
                string slug = Path.GetFileName(folder);
                string asset = slug is "Noon" or "Evening" or "Night" ? "Classroom" + slug : slug;
                if (entries.ContainsKey($"scene.{asset}")) continue;
                var prefab = Resources.Load<GameObject>("Showcase/Exploration/" + asset);
                if (prefab == null || string.IsNullOrEmpty(source)) continue;
                Add(entries, $"scene.{asset}", source, "scene", prefab, "prefab", key: asset)
                    .SourceBundle = source + ".unity3d";
            }
        }

        static void AddSampleAssets(Dictionary<string, StoryAsset> entries, JArray originalRows)
        {
            if (Directory.Exists(SampleRoot))
            {
                foreach (string file in Directory.EnumerateFiles(SampleRoot))
                {
                    if (Path.GetExtension(file) is not (".png" or ".jpg")) continue;
                    string source = Path.GetFileNameWithoutExtension(file);
                    Add(entries, $"background.{source}", source, "background",
                        AssetDatabase.LoadAssetAtPath<Texture2D>(file.Replace('\\', '/')), "texture", key: source)
                        .SourceBundle = source + ".unity3d";
                }
                AddSampleVoices(entries, originalRows);
                Add(entries, $"body_motion.{SampleActor}.{SampleBody}", SampleBody, "body_motion",
                    AssetDatabase.LoadAssetAtPath<AnimationClip>($"{SampleRoot}/{SampleBody}.anim"),
                    "animation_clip", SampleActor, SampleOutfit, track: "body");
                Add(entries, $"face_motion.{SampleActor}.{SampleFace}", SampleFace, "face_motion",
                    AssetDatabase.LoadAssetAtPath<AnimationClip>($"{SampleRoot}/{SampleFace}.anim"),
                    "animation_clip", SampleActor, SampleOutfit, track: "face");
            }
            entries.Add("camera.inline", new StoryAsset
            {
                AssetId = "camera.inline",
                SourceId = "inline",
                Type = "camera",
                RuntimeKind = "camera_inline",
                RuntimeKey = "inline",
                Status = StoryAssetStatus.Mapped
            });
        }

        static void AddEncounterBackgrounds(Dictionary<string, StoryAsset> entries)
        {
            const string ground = "env_3d_adv_ground-00-00-noon";
            const string originalGround = "background.env_2d_adv_school-ground-00-noon";
            if (!entries.ContainsKey("background." + ground) &&
                entries.TryGetValue(originalGround, out var original) &&
                original.LoadAsset<Texture2D>() is { } groundTexture)
            {
                var background = Add(entries, "background." + ground, ground, "background", groundTexture,
                    "texture", key: ground);
                background.SourceBundle = original.SourceBundle;
                background.SourcePathId = original.SourcePathId;
                background.Status = StoryAssetStatus.RuntimeResolved;
            }

            if (!AssetDatabase.IsValidFolder(EncounterBackgroundRoot)) return;
            foreach (string guid in AssetDatabase.FindAssets("t:Texture2D", new[] { EncounterBackgroundRoot }))
            {
                string path = AssetDatabase.GUIDToAssetPath(guid);
                string source = Path.GetFileNameWithoutExtension(path);
                string id = "background." + source;
                if (entries.ContainsKey(id)) continue;
                var texture = AssetDatabase.LoadAssetAtPath<Texture2D>(path);
                if (texture == null) continue;
                var background = Add(entries, id, source, "background", texture, "texture", key: source);
                background.Asset = null;
                background.Status = StoryAssetStatus.RuntimeResolved;
            }
        }

        static void AddSampleVoices(Dictionary<string, StoryAsset> entries, JArray originalRows)
        {
            if (!File.Exists(SampleScriptPath)) return;
            var sample = StoryJson.Read<StoryScript>(File.ReadAllText(SampleScriptPath));
            var voices = sample.Tracks.Where(track => track.Type == "voice")
                .SelectMany(track => track.Events.Where(cue => cue.Operation == "voice"),
                            (track, cue) => (track.ActorSlotId, cue.SourceAssetId))
                .GroupBy(cue => cue.SourceAssetId, StringComparer.Ordinal);
            var sources = originalRows.Where(row => (string)row["type"] == "voice" &&
                                                    (string)row["sourceBundle"] == SampleVoiceBank)
                .ToLookup(row => (string)row["sourceId"], StringComparer.Ordinal);
            foreach (var cue in voices)
            {
                var source = sources[cue.Key].SingleOrDefault();
                if (source == null) continue;
                string path = $"{SampleRoot}/{cue.Key}.wav";
                if (!File.Exists(path)) continue;
                var clip = AssetDatabase.LoadAssetAtPath<AudioClip>(path);
                int rate = (int)source["sampleRate"];
                double duration = (double)source["durationSeconds"];
                if (clip == null || clip.name != cue.Key || clip.frequency != rate ||
                    clip.channels != (int)source["channels"] || clip.samples != (int)Math.Round(duration * rate))
                    throw new InvalidDataException("Imported audio does not match the source cue " + cue.Key);

                var slots = cue.Select(reference => reference.ActorSlotId).Distinct().ToArray();
                string slot = slots.Contains(null) ? null : slots.Single();
                var actor = slot == null ? null : sample.Actors.SingleOrDefault(item => item.SlotId == slot);
                if (slot != null && actor == null)
                    throw new InvalidDataException($"Voice cue {cue.Key} references unknown actor slot {slot}.");
                var entry = Add(entries, $"voice.{cue.Key}", cue.Key, "voice", clip, "audio_clip",
                    actor?.CharacterId, actor?.OutfitId);
                entry.DurationSeconds = (float)duration;
                SetOriginalEvidence(entry, source);
            }
        }

        static void AddDualSampleAssets(Dictionary<string, StoryAsset> entries)
        {
            foreach (var binding in StoryGoldenMotionImporter.DualBindings())
            {
                string source = (string)binding["id"];
                string type = (string)binding["type"];
                string role = (string)binding["characterId"];
                string outfit = (string)binding["outfitId"];
                string path = StoryGoldenMotionImporter.DualAssetPath(binding);
                string id = type is "body_motion" or "face_motion" ? $"{type}.{role}.{source}" : $"{type}.{source}";
                string kind = type switch
                {
                    "body_motion" or "face_motion" => "animation_clip",
                    "voice" => "audio_clip",
                    "background" => "texture",
                    _ => throw new InvalidDataException("Unsupported dual-sample binding type " + type)
                };
                Object asset = kind switch
                {
                    "animation_clip" => AssetDatabase.LoadAssetAtPath<AnimationClip>(path),
                    "audio_clip" => AssetDatabase.LoadAssetAtPath<AudioClip>(path),
                    _ => AssetDatabase.LoadAssetAtPath<Texture2D>(path)
                };
                if (asset == null) throw new InvalidDataException("Missing dual-sample asset " + path);
                if (asset is AudioClip audio && (audio.frequency != (int)binding["sampleRate"] ||
                    audio.channels != (int)binding["channels"] || audio.samples != (int)binding["samples"]))
                    throw new InvalidDataException("Imported audio does not match the source cue " + source);
                if (!string.IsNullOrEmpty(role) &&
                    (!entries.TryGetValue("character." + outfit, out var actor) || actor.CharacterId != role))
                    throw new InvalidDataException("Missing dual-sample character binding " + outfit);
                string track = type == "body_motion" ? "body" : type == "face_motion" ? "face" : null;
                var entry = Add(entries, id, source, type, asset, kind, role, outfit,
                    type == "background" ? source : null, track);
                SetOriginalEvidence(entry, binding);
            }
        }

        static void AddOriginalPerformance(Dictionary<string, StoryAsset> entries)
        {
            if (!File.Exists(StoryOriginalPerformanceImporter.BindingPath)) return;
            var manifest = JObject.Parse(File.ReadAllText(StoryOriginalPerformanceImporter.BindingPath));
            foreach (var row in manifest["entries"])
            {
                string source = (string)row["sourceId"];
                string type = (string)row["type"];
                string path = (string)row["clipPath"];
                var clip = AssetDatabase.LoadAssetAtPath<AnimationClip>(path);
                if (clip == null) throw new InvalidDataException("Missing imported original animation " + path);
                var fits = row["outfitIds"].Values<string>()
                    .Select(outfit => entries["character." + outfit])
                    .GroupBy(actor => actor.CharacterId, StringComparer.Ordinal);
                foreach (var group in fits)
                {
                    string id = $"{type}.{group.Key}.{source}";
                    string[] outfits = group.SelectMany(actor => actor.OutfitIds).Distinct(StringComparer.Ordinal)
                        .OrderBy(outfit => outfit, StringComparer.Ordinal).ToArray();
                    if (entries.TryGetValue(id, out var existing))
                    {
                        if (existing.Asset == clip)
                            existing.OutfitIds = existing.OutfitIds.Union(outfits, StringComparer.Ordinal)
                                .OrderBy(outfit => outfit, StringComparer.Ordinal).ToArray();
                        continue;
                    }
                    var entry = Add(entries, id, source, type, clip, "animation_clip", group.Key,
                        track: type == "body_motion" ? "body" : "face");
                    entry.OutfitIds = outfits;
                    SetOriginalEvidence(entry, row);
                    entry.Status = StoryAssetStatus.RuntimeResolved;
                    entry.VerifiedBy = "Unity Editor sampled original animation curves and verified playback bindings on " + string.Join(", ", outfits);
                }
            }
        }

        static StoryAsset Add(Dictionary<string, StoryAsset> entries, string id, string sourceId, string type, Object asset,
            string runtimeKind, string role = null, string outfit = null, string key = null, string track = null)
        {
            string path = asset == null ? null : AssetDatabase.GetAssetPath(asset);
            bool loadPrefabByPath = runtimeKind is "prefab" or "expression";
            if (entries.TryGetValue(id, out var existing))
            {
                if (loadPrefabByPath ? existing.RuntimePath == path : existing.Asset == asset) return existing;
                throw new InvalidDataException("Conflicting project mappings for " + id);
            }
            var entry = new StoryAsset
            {
                AssetId = id,
                SourceId = sourceId ?? id,
                Type = type,
                CharacterId = role,
                OutfitIds = outfit == null ? Array.Empty<string>() : new[] { outfit },
                Track = track,
                Status = asset == null ? StoryAssetStatus.Missing : StoryAssetStatus.Mapped,
                RuntimeKind = runtimeKind,
                RuntimeKey = key,
                Asset = loadPrefabByPath ? null : asset
            };
            if (asset != null)
            {
                entry.RuntimePath = path;
                entry.Guid = AssetDatabase.AssetPathToGUID(path);
                const string marker = "/Resources/";
                int index = path.IndexOf(marker, StringComparison.Ordinal);
                if (index >= 0)
                {
                    string suffix = path.Substring(index + marker.Length);
                    entry.ResourcesPath = suffix.Substring(0, suffix.LastIndexOf('.'));
                }
                if (loadPrefabByPath && string.IsNullOrEmpty(entry.ResourcesPath))
                    throw new InvalidDataException("A Resources path is required for " + id);
                if (asset is AnimationClip clip)
                {
                    entry.DurationSeconds = clip.length;
                    entry.Loop = clip.isLooping;
                }
                else if (asset is AudioClip audio)
                {
                    entry.DurationSeconds = audio.length;
                }
            }
            entries.Add(id, entry);
            return entry;
        }

        static void AddOriginalIndex(Dictionary<string, StoryAsset> entries, JArray rows)
        {
            var mapped = entries.Values.Where(entry => entry.HasRuntimeReference)
                .ToLookup(entry => (type: entry.Type, source: entry.SourceId));
            foreach (var group in rows.GroupBy(row => (type: (string)row["type"], source: (string)row["sourceId"])))
            {
                var candidates = group.ToArray();
                var bindings = mapped[group.Key].ToArray();
                if (candidates.Length == 1 && bindings.Length > 0)
                {
                    foreach (var entry in bindings.Where(entry => string.IsNullOrEmpty(entry.SourceBundle)))
                        SetOriginalEvidence(entry, candidates[0]);
                    continue;
                }

                foreach (var row in candidates)
                {
                    string identity = (string)row["sourcePathId"] ??
                        ((int?)row["sourceSubstream"] ?? 0).ToString(System.Globalization.CultureInfo.InvariantCulture);
                    var entry = new StoryAsset
                    {
                        AssetId = $"original.{group.Key.type}.{group.Key.source}.{identity}",
                        SourceId = group.Key.source,
                        Type = group.Key.type,
                        Status = candidates.Length == 1 ? StoryAssetStatus.IndexedOnly : StoryAssetStatus.Ambiguous,
                        DurationSeconds = (float?)row["durationSeconds"] ?? 0,
                        Loop = (bool?)row["loop"] ?? false,
                        Track = group.Key.type == "face_motion" ? "face" : group.Key.type == "body_motion" ? "body" : null
                    };
                    SetOriginalEvidence(entry, row);
                    if (entries.ContainsKey(entry.AssetId))
                        entry.AssetId += "." + Path.GetFileNameWithoutExtension(entry.SourceBundle);
                    entries.Add(entry.AssetId, entry);
                }
            }
        }

        static void SetOriginalEvidence(StoryAsset entry, JToken source)
        {
            entry.SourceBundle = (string)source["sourceBundle"];
            entry.SourcePathId = (string)source["sourcePathId"];
            entry.SourceClipName = (string)source["sourceClipName"];
            entry.SourceSubstream = (int?)source["sourceSubstream"] ?? 0;
        }

        static void AddUnresolvedReferences(Dictionary<string, StoryAsset> entries)
        {
            var present = entries.Values.Select(entry => (entry.Type, entry.SourceId)).ToHashSet();
            var folders = new[] { "Assets/StorySystem/Imported", "Assets/Resources/StorySystem" };
            var kinds = new HashSet<string> { "background", "body_motion", "face_motion", "expression", "effect", "voice", "bgm", "sfx", "camera" };
            foreach (string folder in folders.Where(Directory.Exists))
                foreach (string file in Directory.EnumerateFiles(folder, "*.json", SearchOption.AllDirectories))
                {
                    var document = JToken.Parse(File.ReadAllText(file));
                    if (document is not JObject script || script["scriptId"] == null || script["tracks"] is not JArray tracks)
                        continue;
                    foreach (var track in tracks)
                    {
                        string type = (string)track["type"];
                        if (!kinds.Contains(type) || track["events"] is not JArray events) continue;
                        foreach (var storyEvent in events)
                        {
                            string sourceId = (string)storyEvent["sourceAssetId"];
                            if (string.IsNullOrWhiteSpace(sourceId) || !present.Add((type, sourceId))) continue;
                            string id = $"missing.{type}.{sourceId}";
                            entries.Add(id, new StoryAsset { AssetId = id, SourceId = sourceId,
                                Type = type, Status = StoryAssetStatus.Missing });
                        }
                    }
                }
        }

        static void WriteReport(StoryAssetRegistry registry)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(ReportPath));
            var report = new StringBuilder();
            report.AppendLine("# 剧情资源注册表");
            report.AppendLine();
            report.AppendLine("运行时以资源类型、原作 ID、角色和服装定位资产。表中的数量按注册记录统计。同一原作 ID 可有多个角色绑定或多个源子流。");
            report.AppendLine();
            report.AppendLine("| 资源类型 | 原作 ID 数 | 已匹配 | 运行时已解析 | 已播放验证 | 仅索引 | 未找到 | 多义 | 暂不支持 |");
            report.AppendLine("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |");
            foreach (var group in registry.Entries.GroupBy(entry => entry.Type))
            {
                int Count(StoryAssetStatus status) => group.Count(entry => entry.Status == status);
                int matched = Count(StoryAssetStatus.Mapped) + Count(StoryAssetStatus.RuntimeResolved)
                    + Count(StoryAssetStatus.PlaybackVerified);
                report.AppendLine($"| {group.Key} | {group.Select(entry => entry.SourceId).Distinct().Count()} " +
                    $"| {matched} | {Count(StoryAssetStatus.RuntimeResolved)} | {Count(StoryAssetStatus.PlaybackVerified)} " +
                    $"| {Count(StoryAssetStatus.IndexedOnly)} | {Count(StoryAssetStatus.Missing)} " +
                    $"| {Count(StoryAssetStatus.Ambiguous)} | {Count(StoryAssetStatus.Unsupported)} |");
            }
            report.AppendLine();
            report.AppendLine("## 琴音样本");
            report.AppendLine();
            report.AppendLine("| 类型 | 原作 ID | 运行时 ID | 状态 | 原始对象或子流 |");
            report.AppendLine("| --- | --- | --- | --- | --- |");
            foreach (var row in registry.Entries.Where(entry => entry.HasRuntimeReference &&
                (entry.AssetId == $"character.{SampleOutfit}" || entry.SourceId is SampleBody or SampleFace ||
                 entry.SourceBundle == SampleVoiceBank ||
                 entry.Type == "background" || entry.AssetId == "camera.inline"))
                 .OrderBy(entry => entry.Type, StringComparer.Ordinal).ThenBy(entry => entry.SourceSubstream)
                 .ThenBy(entry => entry.AssetId, StringComparer.Ordinal))
                report.AppendLine($"| {row.Type} | {row.SourceId} | {row.AssetId} | {row.StatusId} " +
                    $"| {(row.SourceClipName ?? row.SourceBundle ?? row.RuntimePath ?? row.RuntimeKey)}" +
                    $"{(row.SourceSubstream > 0 ? $" / {row.SourceSubstream}" : "")} |");
            report.AppendLine();
            report.AppendLine("琴音原声按 ACB 子流名称和剧情引用匹配，登记原始子流编号及解码时长。带角色槽位的事件限定角色和服装，省略槽位的原声保留通用绑定。第 4 子流为 252,963 帧 48 kHz 单声道 PCM，时长 5.2700625 秒。");
            report.AppendLine();
            report.AppendLine("身体片段经现有骨架烘焙器绑定到琴音便服。面部片段单独绑定原始 BlendShape 权重。街道和黑场使用本地背景导出，教室使用本地已有的静态渲染。");
            report.AppendLine();
            report.AppendLine("运行器按需通过 Resources 地址加载角色、场景和表情宿主，直接读取动画、音频和背景引用。playback_verified 需要已保存的播放记录。索引与匹配记录可在编辑器中查看。");
            report.AppendLine();
            var dual = registry.Entries.Where(entry => entry.RuntimePath?.StartsWith(
                StoryGoldenMotionImporter.DualOutput + "/", StringComparison.Ordinal) == true).ToArray();
            if (dual.Length > 0)
            {
                report.AppendLine("## 双人物样本");
                report.AppendLine();
                report.AppendLine("| 运行时 ID | 角色 | 服装 | 状态 | Unity GUID | 源 PathID 或子流 |");
                report.AppendLine("| --- | --- | --- | --- | --- | --- |");
                foreach (var entry in dual)
                    report.AppendLine($"| {entry.AssetId} | {entry.CharacterId} | {string.Join(", ", entry.OutfitIds)} " +
                        $"| {entry.StatusId} | {entry.Guid} | {entry.SourcePathId ?? entry.SourceSubstream.ToString()} |");
                report.AppendLine();
            }
            report.AppendLine("## 播放证据");
            report.AppendLine();
            var verified = registry.Entries.Where(entry => entry.Status == StoryAssetStatus.PlaybackVerified).ToArray();
            if (verified.Length == 0) report.AppendLine("尚无已保存的剧情播放证据。");
            foreach (var entry in verified)
                report.AppendLine($"- **{entry.AssetId}** {entry.VerifiedBy}");
            report.AppendLine();
            report.AppendLine("## 已知问题");
            report.AppendLine();
            report.AppendLine("未转码的 CRI cue 保留音库和子流记录。多段 BGM 的播放次序与循环需要原序列证据。通话特效仍需独立的剧情适配。");
            report.AppendLine("历史动作索引中的文件名只用于查找已记录的源对象。确认其他服装的骨骼和面部绑定仍需逐项播放验证。");
            File.WriteAllText(ReportPath, report.ToString(), new UTF8Encoding(false));
        }
    }
}
