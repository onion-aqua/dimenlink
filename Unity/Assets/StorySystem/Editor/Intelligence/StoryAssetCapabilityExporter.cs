using System;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Story.Editor
{
    public static class StoryAssetCapabilityExporter
    {
        static readonly (string ScriptId, string EventId, string SourceKind, string Intent, string TargetSlot)[] Shots =
        {
            ("adv_dear_ssmk_001_dual_excerpt", "dual_excerpt_two_shot", "adapted", "two_shot", null),
            ("story_dual_actor_fixture", "fixture_close_a", "manual", "close_up", "ssmk"),
            ("story_dual_actor_fixture", "fixture_close_b", "manual", "close_up", "dat"),
        };

        [MenuItem("Window/CampusShowcase/Export Story Asset Capabilities")]
        public static void ExportFromMenu()
        {
            var folder = Path.GetFullPath(Path.Combine(Application.dataPath, "../../work/story-system-phase3a"));
            Directory.CreateDirectory(folder);
            string path = EditorUtility.SaveFilePanel("Export Story Asset Capabilities", folder, "asset-capabilities", "json");
            if (!string.IsNullOrEmpty(path)) Export(path);
        }

        public static string Export(string path)
        {
            var registry = StoryAssetRegistry.LoadDefault();
            if (registry == null) throw new InvalidOperationException("The Story Asset Registry is unavailable.");

            path = Path.GetFullPath(path);
            string folder = Path.GetDirectoryName(path);
            Directory.CreateDirectory(folder);
            string previewsPath = Path.Combine(folder, "asset-previews.json");
            var previews = File.Exists(previewsPath) ? JArray.Parse(File.ReadAllText(previewsPath)) : new JArray();

            var assets = registry.Entries.OrderBy(asset => asset.AssetId, StringComparer.Ordinal)
                .Select(asset => new
                {
                    asset.AssetId,
                    SourceAssetId = asset.SourceId,
                    asset.Type,
                    CharacterIds = string.IsNullOrEmpty(asset.CharacterId) ? Array.Empty<string>() : new[] { asset.CharacterId },
                    asset.OutfitIds,
                    asset.Track,
                    asset.DurationSeconds,
                    asset.Loop,
                    PlaybackStatus = asset.StatusId,
                    RuntimeAvailable = asset.CanLoadRuntimeReference(),
                    asset.RuntimeKind,
                    asset.VerifiedBy,
                    asset.Guid,
                    asset.SourceBundle,
                    asset.SourcePathId,
                    asset.SourceClipName,
                    asset.SourceSubstream,
                }).ToArray();
            var cameraProfiles = new JArray();
            foreach (var shot in Shots)
            {
                var asset = Resources.Load<TextAsset>(UnityStoryRepository.ResourceFolder + shot.ScriptId);
                if (asset == null) continue;
                var script = UnityStoryRepository.Read(asset);
                var cut = script.Tracks.Where(track => track.Type == "camera").SelectMany(track => track.Events)
                    .SingleOrDefault(item => item.EventId == shot.EventId);
                if (cut?.Data?["setting"] is not JObject setting) continue;

                var actors = script.Actors.Where(actor => shot.TargetSlot == null || actor.SlotId == shot.TargetSlot).ToArray();
                var actorBindings = actors.Select(actor => new
                {
                    ActorSlotId = actor.SlotId,
                    actor.CharacterId,
                    actor.OutfitId,
                    Position = (script.Tracks.Where(track => track.Type == "actor_layout" && track.ActorSlotId == actor.SlotId)
                        .SelectMany(track => track.Events).Where(layout => layout.StartSeconds <= cut.StartSeconds)
                        .OrderBy(layout => layout.StartSeconds).ThenBy(layout => layout.Source?.CommandOrdinal)
                        .LastOrDefault()?.Data?["transform"]?["position"] ?? actor.InitialState?["position"])?.DeepClone(),
                }).ToArray();
                cameraProfiles.Add(JObject.Parse(StoryJson.Write(new
                {
                    ProfileId = $"{shot.ScriptId}:{shot.EventId}",
                    AssetId = "camera.inline",
                    shot.ScriptId,
                    ScriptRevision = StoryJson.ComputeScriptRevision(script),
                    shot.EventId,
                    shot.SourceKind,
                    Source = cut.Source,
                    SourceTimeSeconds = cut.StartSeconds,
                    RecommendedIntent = shot.Intent,
                    TargetActorSlotId = shot.TargetSlot,
                    ActorSlotIds = actors.Select(actor => actor.SlotId).ToArray(),
                    CharacterIds = actors.Select(actor => actor.CharacterId).ToArray(),
                    OutfitIds = actors.Select(actor => actor.OutfitId).ToArray(),
                    ActorBindings = actorBindings,
                    CameraSetting = setting.DeepClone(),
                })));
            }

            var result = new
            {
                SchemaVersion = "1.0.0",
                RegistrySource = AssetDatabase.GetAssetPath(registry),
                UnityVersion = Application.unityVersion,
                StatusCounts = assets.GroupBy(asset => asset.PlaybackStatus)
                    .OrderBy(group => group.Key, StringComparer.Ordinal).ToDictionary(group => group.Key, group => group.Count()),
                Assets = assets,
                CameraProfiles = cameraProfiles,
                Previews = previews,
            };
            File.WriteAllText(path, StoryJson.Write(result) + "\n");
            return path;
        }
    }
}
