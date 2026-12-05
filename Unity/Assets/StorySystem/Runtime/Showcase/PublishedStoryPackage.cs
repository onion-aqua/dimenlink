using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using Newtonsoft.Json.Linq;

namespace Campus.Story
{
    static class PublishedStoryPackage
    {
        const string Version = "1.0.0";

        public static void Validate(string directory, JObject story, JObject generation, StoryScript script, string revisionId)
        {
            var manifest = ReadDocument(directory, "story-package.json");
            bool onDevice = script.ScriptRevision == null && (string)generation["providerKind"] == "android_chat_llm" &&
                            (string)manifest["source"]?["providerKind"] == "android_chat_llm";
            if ((string)manifest["packageVersion"] != Version ||
                (string)manifest["requirements"]?["minimumStoryRuntimeVersion"] != Version ||
                (string)manifest["sourceKind"] != "generated" || (string)story["sourceKind"] != "generated" ||
                (string)manifest["schemaVersion"] != script.SchemaVersion ||
                (string)manifest["scriptId"] != script.ScriptId || (string)manifest["revisionId"] != revisionId ||
                (string)manifest["scriptRevision"] != script.ScriptRevision ||
                (string)manifest["source"]?["generationId"] != (string)generation["generationId"] ||
                (!onDevice && script.ScriptRevision != StoryJson.ComputeScriptRevision(script)))
                throw new InvalidDataException("剧情发布清单与剧本版本不一致。");

            var diagnostic = StoryScriptValidator.Validate(script).FirstOrDefault(issue => issue.Severity == "error");
            if (diagnostic != null) throw new InvalidDataException(diagnostic.Message);
            var files = Index(manifest["files"]);
            var audio = Index(manifest["audio"]);
            ValidateFile(directory, "story.json", files);
            ValidateFile(directory, "generation.json", files);
            var references = new HashSet<string>(StringComparer.Ordinal);
            foreach (var track in script.Tracks)
                foreach (var item in track.Events)
                {
                    if (item.Data?["generatedVoice"] == null) continue;
                    var reference = item.Data["generatedVoice"];
                    if (track.Type != "voice" || reference is not JObject)
                        throw new InvalidDataException("生成语音引用无效。");
                    string id = (string)reference["audioId"];
                    string fullPath = GeneratedStoryFiles.VoicePath(directory, id);
                    string path = $"voice/{id}.wav";
                    if (!files.TryGetValue(path, out var file) || !audio.TryGetValue(path, out var format) ||
                        !File.Exists(fullPath) || new FileInfo(fullPath).Length != (long?)file["sizeBytes"] ||
                        (long?)file["sizeBytes"] != (long?)format["sizeBytes"] ||
                        !GeneratedStoryFiles.IsDigest((string)file["sha256"]) ||
                        (string)file["sha256"] != (string)format["sha256"] ||
                        (string)format["sha256"] != (string)reference["sha256"] ||
                        (int?)format["sampleRate"] != (int?)reference["sampleRate"] ||
                        (int?)format["channels"] != (int?)reference["channels"] ||
                        (int?)format["sampleCount"] != (int?)reference["frameCount"] ||
                        (int?)format["bitsPerSample"] != 16 ||
                        Math.Abs(((double?)format["durationSeconds"] ?? double.PositiveInfinity) -
                                 ((double?)reference["durationSeconds"] ?? 0)) > 1e-7)
                        throw new InvalidDataException("剧情包语音清单与剧本不一致 " + path);
                    references.Add(path);
                }
            if (!references.SetEquals(audio.Keys) || files.Count != audio.Count + 2 || files.Count >= 256)
                throw new InvalidDataException("剧情包文件清单与剧本引用不一致。");

            ValidateRegistry(script, manifest["dependencies"]);
        }

        public static JObject ReadDocument(string directory, string name)
        {
            var file = new FileInfo(Path.Combine(directory, name));
            long limit = name == "story-package.json" ? 512 * 1024 : 16 * 1024 * 1024;
            if (file.Length <= 0 || file.Length > limit) throw new InvalidDataException("剧情包文档大小无效 " + name);
            return JObject.Parse(File.ReadAllText(file.FullName));
        }

        static Dictionary<string, JObject> Index(JToken entries)
        {
            if (entries is not JArray array) throw new InvalidDataException("缺少剧情包文件清单。");
            var index = new Dictionary<string, JObject>(StringComparer.Ordinal);
            foreach (var item in array)
                if (item is not JObject entry || (string)entry["path"] is not string path || !index.TryAdd(path, entry))
                    throw new InvalidDataException("剧情包文件清单含无效或重复条目。");
            return index;
        }

        static void ValidateFile(string directory, string name, Dictionary<string, JObject> files)
        {
            if (!files.TryGetValue(name, out var entry)) throw new InvalidDataException("剧情包缺少 " + name);
            using var stream = File.OpenRead(Path.Combine(directory, name));
            using var hash = SHA256.Create();
            if (stream.Length != (long?)entry["sizeBytes"] ||
                BitConverter.ToString(hash.ComputeHash(stream)).Replace("-", "").ToLowerInvariant() != (string)entry["sha256"])
                throw new InvalidDataException("剧情包文件完整性校验失败 " + name);
        }

        static void MatchIds(JToken ids, HashSet<string> expected)
        {
            if (ids is not JArray array || array.Count != expected.Count || !expected.SetEquals(array.Values<string>()))
                throw new InvalidDataException("剧情包资源依赖与剧本不一致。");
        }

        static void ValidateRegistry(StoryScript script, JToken dependencies)
        {
            var registry = StoryAssetRegistry.LoadDefault();
            if (registry == null) throw new InvalidOperationException("找不到剧情资源注册表。");
            var actors = script.Actors.ToDictionary(actor => actor.SlotId, StringComparer.Ordinal);
            var actorOutfits = new HashSet<(string Character, string Outfit)>();
            var assets = new HashSet<string>(StringComparer.Ordinal);
            var backgrounds = new HashSet<string>(StringComparer.Ordinal);
            var cameras = new HashSet<string>(StringComparer.Ordinal);

            foreach (var actor in script.Actors)
            {
                if (string.IsNullOrEmpty(actor.CharacterId) || string.IsNullOrEmpty(actor.OutfitId))
                    throw new InvalidDataException("剧情包的角色或服装依赖无效。");
                actorOutfits.Add((actor.CharacterId, actor.OutfitId));
                assets.Add(Resolve("character", actor.CharacterId, "character." + actor.OutfitId, actor));
            }
            var declaredActors = dependencies?["actorOutfits"] as JArray;
            if (actors.Count == 0 || declaredActors == null || declaredActors.Count != actorOutfits.Count ||
                !actorOutfits.SetEquals(declaredActors.Select(item => ((string)item["characterId"], (string)item["outfitId"]))))
                throw new InvalidDataException("剧情包角色服装清单与剧本不一致。");

            if (!string.IsNullOrEmpty(script.Scene?.BackgroundSourceId))
                backgrounds.Add(Resolve("background", script.Scene.BackgroundSourceId, "background." + script.Scene.BackgroundSourceId));
            if (!string.IsNullOrEmpty(script.Scene?.RuntimeSceneId))
                backgrounds.Add(Resolve("scene", null, script.Scene.RuntimeSceneId));

            foreach (var track in script.Tracks)
            {
                var actor = track.ActorSlotId == null ? null : actors[track.ActorSlotId];
                foreach (var item in track.Events)
                {
                    switch (track.Type)
                    {
                        case "actor_layout" when item.Data?["transform"] is JObject ||
                            item.Data?["from"] is JObject && item.Data?["to"] is JObject:
                        case "actor_behavior" when item.Operation == "story_return_to_idle":
                        case "actor_behavior" when actor != null && item.Operation is ("story_enter" or "story_exit"):
                        case "actor_behavior" when item.Operation == "story_handheld" && actor != null &&
                            item.Data?["propAction"]?.Type == JTokenType.String:
                        case "actor_behavior" when item.Operation == "story_effect" && actor != null &&
                            item.Data?["effectId"]?.Type == JTokenType.String:
                        case "bgm" when item.Operation == "bgmstop":
                        case "voice" when StoryGeneratedAudio.IsGenerated(item):
                            continue;
                        case "actor_behavior" when item.Operation == "story_gaze":
                            string target = (string)item.Data?["targetActorSlotId"];
                            if (target != null && (!actors.ContainsKey(target) || target == track.ActorSlotId))
                                throw new InvalidDataException("剧情内的视线目标无效。");
                            continue;
                        case "camera" when item.Data?["setting"] is JObject ||
                            item.Data?["from"] is JObject && item.Data?["to"] is JObject:
                        case "camera" when item.Operation == "camerasetting" && item.RuntimeAssetId == "camera.inline" &&
                            item.Data?["directorShotId"]?.Type == JTokenType.String &&
                            item.Data?["cameraIntent"]?.Type == JTokenType.String:
                            cameras.Add(Resolve("camera", item.SourceAssetId, item.RuntimeAssetId));
                            continue;
                        case "background":
                            backgrounds.Add(Resolve(track.Type, item.SourceAssetId, item.RuntimeAssetId));
                            continue;
                        case "voice":
                        case "bgm":
                        case "sfx":
                        case "body_motion":
                        case "face_motion":
                        case "expression":
                            assets.Add(Resolve(track.Type, item.SourceAssetId, item.RuntimeAssetId, actor));
                            continue;
                        default:
                            throw new InvalidDataException($"当前剧情 Runtime 不支持 {track.Type}/{item.Operation}。");
                    }
                }
            }
            assets.UnionWith(backgrounds);
            assets.UnionWith(cameras);
            MatchIds(dependencies?["backgroundIds"], backgrounds);
            MatchIds(dependencies?["cameraIds"], cameras);
            MatchIds(dependencies?["assetIds"], assets);

            string Resolve(string type, string sourceId, string runtimeId, StoryActor actor = null)
            {
                if (string.IsNullOrEmpty(runtimeId)) throw new InvalidDataException($"剧情包缺少 {type} 注册表 ID。");
                if (!registry.TryResolve(type, sourceId, runtimeId, actor?.CharacterId, actor?.OutfitId, out var entry, out var reason))
                    throw new InvalidDataException(reason);
                return entry.AssetId;
            }
        }
    }
}
