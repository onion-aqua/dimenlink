using System;
using System.Linq;
using UnityEditor;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    public static class StoryAssetRegistryChecks
    {
        const string Actor = "fktn";
        const string Outfit = "fktn-casl-0000";

        [MenuItem("Window/CampusShowcase/Test Story Asset Registry")]
        public static void Run()
        {
            var registry = StoryAssetRegistry.LoadDefault();
            Require(registry != null, "The registry loads as a Resources asset.");
            Require(registry.Entries.Select(entry => entry.AssetId).Distinct().Count() == registry.Entries.Count,
                "Every registry ID is unique.");
            var actor = Candidate("character", Actor);
            Require(actor.Asset == null && actor.LoadAsset<GameObject>() != null && actor.RuntimeKey == Outfit,
                "The role maps to its catalog prefab without an eager prefab reference.");
            Require(registry.Entries.Where(entry => entry.Type is "character" or "scene" or "expression")
                .All(entry => entry.Asset == null), "Prefab mappings load by Resources path.");
            var body = Candidate("body_motion", "mot_all_chr_cmmn_turn-005_in");
            var face = Candidate("face_motion", "mot_all_chr_cmmn_facial-all-yowaki1-egao1_in");
            var voice = Candidate("voice", "sud_vo_adv_dear_fktn_001_fktn-004");
            Require(body.Asset is AnimationClip bodyClip && bodyClip.length > 0 &&
                AnimationUtility.GetCurveBindings(bodyClip).Length > 0 &&
                AnimationUtility.GetCurveBindings(bodyClip).All(binding => binding.type == typeof(Transform)),
                "The body clip drives only the rig transforms.");
            Require(face.Asset is AnimationClip faceClip && faceClip.length > 0 &&
                AnimationUtility.GetCurveBindings(faceClip).Length > 0 && AnimationUtility.GetCurveBindings(faceClip)
                .All(binding => binding.type == typeof(SkinnedMeshRenderer) &&
                    binding.propertyName.StartsWith("blendShape.", StringComparison.Ordinal)),
                "The facial clip drives only the face weights.");
            Require(voice.Asset is AudioClip audio && audio.channels == 1 && audio.frequency == 48000 && audio.samples == 252963,
                "The imported source cue has the expected decoded media properties.");
            CheckSampleVoices(registry);
            foreach (var entry in new[] { actor, body, face, voice })
            {
                Require(entry.RuntimePath == AssetDatabase.GUIDToAssetPath(entry.Guid), $"{entry.AssetId} resolves by GUID.");
                Require(registry.TryResolve(entry.Type, entry.SourceId, entry.AssetId, Actor, Outfit, out _, out _) ==
                    entry.IsPlaybackAvailable, $"{entry.AssetId} respects the playback gate.");
            }
            Require(!registry.TryGetCandidate("voice", "unavailable-cue", null, Actor, Outfit, out _, out var detail)
                && !string.IsNullOrEmpty(detail), "A missing asset includes an explanation.");
            Require(!registry.TryResolve(body.Type, body.SourceId, body.AssetId, "amao", Outfit, out _, out _),
                "A role mismatch does not resolve.");
            CheckAmbiguity(body);
            CheckDualSample(registry);
            Debug.Log("STORY_ASSET_REGISTRY_CHECKS PASS");

            StoryAsset Candidate(string type, string id)
            {
                Require(registry.TryGetCandidate(type, id, null, Actor, Outfit, out var entry, out var reason),
                    $"{type} {id} resolves for {Outfit}. {reason}");
                Require(entry.HasRuntimeReference, $"{id} is mapped to an actual Unity resource.");
                return entry;
            }
        }

        static void CheckSampleVoices(StoryAssetRegistry registry)
        {
            const string cuePrefix = "sud_vo_adv_dear_fktn_001_fktn-";
            var voices = registry.Entries.Where(entry => entry.Type == "voice" && entry.HasRuntimeReference &&
                entry.SourceId.StartsWith(cuePrefix, StringComparison.Ordinal)).OrderBy(entry => entry.SourceSubstream).ToArray();
            Require(voices.Select(entry => entry.SourceSubstream).SequenceEqual(Enumerable.Range(1, 31)),
                "Every Golden Sample voice cue has a unique source substream.");
            foreach (var entry in voices)
            {
                Require(entry.Asset is AudioClip clip && clip.channels == 1 && clip.frequency == 48000 &&
                    clip.samples == (int)Math.Round(entry.DurationSeconds * 48000.0),
                    $"{entry.AssetId} has the source media duration.");
                Require(registry.TryGetCandidate("voice", entry.SourceId, null, Actor, Outfit, out var bound, out _) &&
                    bound == entry, $"{entry.AssetId} is available to the single-actor dispatcher.");
                Require(registry.TryGetCandidate("voice", entry.SourceId, null, null, null, out _, out _) ==
                    string.IsNullOrEmpty(entry.CharacterId), $"{entry.AssetId} respects the declared slot.");
            }
            Require(voices.Count(entry => entry.CharacterId == Actor && entry.OutfitIds.SequenceEqual(new[] { Outfit })) == 18 &&
                voices.Count(entry => string.IsNullOrEmpty(entry.CharacterId) && entry.OutfitIds.Length == 0) == 13,
                "The imported Golden Sample retains its named and unassigned voice tracks.");
        }

        static void CheckDualSample(StoryAssetRegistry registry)
        {
            foreach (var binding in StoryGoldenMotionImporter.DualBindings())
            {
                string source = (string)binding["id"];
                string type = (string)binding["type"];
                string role = (string)binding["characterId"];
                string outfit = (string)binding["outfitId"];
                Require(registry.TryGetCandidate(type, source, null, role, outfit, out var asset, out var error),
                    "Dual-sample candidate " + source + ". " + error);
                Require(asset.HasRuntimeReference && asset.SourceBundle == (string)binding["sourceBundle"] &&
                    (asset.SourcePathId ?? "") == ((string)binding["sourcePathId"] ?? "") &&
                    asset.RuntimePath == AssetDatabase.GUIDToAssetPath(asset.Guid) &&
                    (asset.CharacterId ?? "") == (role ?? "") &&
                    (outfit == null ? asset.OutfitIds.Length == 0 : asset.OutfitIds.SequenceEqual(new[] { outfit })),
                    source + " retains the source and project references.");
                Require(registry.TryResolve(type, source, asset.AssetId, role, outfit, out _, out _) ==
                    asset.IsPlaybackAvailable, source + " respects the playback gate.");
                if (asset.Asset is AnimationClip clip)
                {
                    var bindings = AnimationUtility.GetCurveBindings(clip);
                    Require(clip.length > 0 && bindings.Length > 0 && bindings.All(curve => type == "body_motion"
                        ? curve.type == typeof(Transform)
                        : curve.type == typeof(SkinnedMeshRenderer) && curve.propertyName.StartsWith("blendShape.", StringComparison.Ordinal)),
                        source + " has the requested body or face curve bindings.");
                }
                if (type == "voice")
                    Require(asset.Asset is AudioClip audio && audio.samples == (int)binding["samples"] &&
                        asset.SourceSubstream == (int)binding["sourceSubstream"],
                        source + " retains the original samples and cue.");
            }
        }

        static void CheckAmbiguity(StoryAsset body)
        {
            var registry = ScriptableObject.CreateInstance<StoryAssetRegistry>();
            try
            {
                var entries = new[]
                {
                    new StoryAsset { AssetId = "ordered.1", SourceId = body.SourceId, Type = body.Type },
                    new StoryAsset { AssetId = "ordered.2", SourceId = body.SourceId, Type = body.Type }
                };
                registry.SetEntries(entries);
                Require(!registry.TryGetCandidate(body.Type, body.SourceId, null, Actor, Outfit, out _, out var reason)
                    && reason.StartsWith("Ambiguous", StringComparison.Ordinal), "Ambiguous candidates remain distinct.");
                Require(!registry.TryResolve(body.Type, body.SourceId, "ordered.1", Actor, Outfit, out _, out _),
                    "An indexed record cannot execute.");
            }
            finally { Object.DestroyImmediate(registry); }
        }

        static void Require(bool condition, string message)
        {
            if (!condition) throw new InvalidOperationException("Registry test failed. " + message);
        }
    }
}
