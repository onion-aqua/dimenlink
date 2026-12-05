using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    public static class VideoCallCatalogExport
    {
        const string CatalogPath = "../companion-memory/server/app/services/video_call_catalog.json";
        const string MotionIntentsPath = "../shared/video_call_motion_intents.json";

        static readonly Dictionary<string, (string name, string description)> MotionDescriptions = new()
        {
            ["ask"] = ("询问", "角色作出询问的动作，适合追问或请对方确认。"),
            ["doya"] = ("得意", "角色得意地展示自信，适合为成果自豪时。"),
            ["glad"] = ("欣喜", "角色用肢体动作表达欣喜，适合好消息或受到表扬时。"),
            ["kobiru"] = ("撒娇", "角色作出讨喜的动作，适合撒娇或请对方帮忙时。"),
            ["report-end"] = ("结束汇报", "角色结束汇报时的动作，适合总结或告知汇报完毕。"),
            ["tanoshimu"] = ("尽兴", "角色表现出玩得开心，适合愉快的闲聊。"),
            ["tereru-001"] = ("害羞", "角色因夸奖或亲近的话语而感到害羞。"),
            ["tereru-002"] = ("害羞（另一个动作）", "害羞反应的另一段原片，适合带点不好意思的回应。"),
            ["yaruki"] = ("鼓起干劲", "角色展现干劲，适合接受挑战或下定决心。"),
            ["yes"] = ("点头", "角色点头表示同意或确认。"),
        };

        [MenuItem("Campus/Export Video Call Catalog")]
        public static void Export()
        {
            var entries = ShowcaseCatalogData.Load(ShowcaseCatalogData.DefaultResourcePath)?.entries
                ?? throw new InvalidDataException("Missing character catalog at Assets/Resources/Showcase/catalog.json.");
            var project = Directory.GetParent(Application.dataPath).FullName;
            var annotations = Path.Combine(project, MotionIntentsPath);
            var motionIntents = new JObject();
            if (File.Exists(annotations)) motionIntents = JObject.Parse(File.ReadAllText(annotations));
            else Debug.LogWarning("Video-call action intents are empty. Add mappings at shared/video_call_motion_intents.json to export them.");
            var characters = new SortedDictionary<string, object>(StringComparer.Ordinal);
            var characterExpressions = new SortedDictionary<string, object>(StringComparer.Ordinal);
            var characterEffects = new SortedDictionary<string, object>(StringComparer.Ordinal);
            var commonExpressions = new HashSet<string>(StringComparer.Ordinal);
            (string id, string name, string description)[] expressions = null;

            foreach (var character in entries.GroupBy(entry => entry.CharacterId))
            {
                string id = character.Key;
                bool nativeFace = Resources.Load<ShowcaseFaceDetailProfile>("Showcase/FaceDetails/" + id) != null;
                if (!nativeFace && id != ShowcaseCallEffects.Robin) continue;

                Dictionary<string, ShowcaseReactionProfile.Reaction> commonActions = null;
                (string id, string name, string description)[] specialExpressions = null;
                Dictionary<string, ShowcaseCallEffects.Cue> commonEffects = null;
                foreach (var outfit in character)
                {
                    var model = Resources.Load<GameObject>(outfit.resourcePath);
                    string profilePath = string.IsNullOrEmpty(outfit.reactionResourcePath)
                        ? "Showcase/Interactions/" + id : outfit.reactionResourcePath;
                    var profile = Resources.Load<ShowcaseReactionProfile>(profilePath);
                    if (model == null || profile == null || profile.idle == null)
                        throw new InvalidDataException("Missing model or idle profile for " + outfit.id);

                    var availableExpressions = ShowcaseEmotionPlayer.GetPlayableExpressions(model).ToArray();
                    if (nativeFace && expressions == null)
                    {
                        expressions = availableExpressions;
                        commonExpressions.UnionWith(expressions.Select(expression => expression.id));
                    }
                    else if (nativeFace)
                        commonExpressions.IntersectWith(availableExpressions.Select(expression => expression.id));
                    var special = ShowcaseEmotionPlayer.GetPlayableExpressions(model, id, outfit.id);
                    specialExpressions = (specialExpressions == null ? special : specialExpressions.Intersect(special)).ToArray();

                    var effects = ShowcaseCallEffects.GetPlayableEffects(model, outfit.id).ToDictionary(cue => cue.id);
                    if (commonEffects == null) commonEffects = effects;
                    else
                        foreach (string effect in commonEffects.Keys.Where(key => !effects.ContainsKey(key)).ToArray())
                            commonEffects.Remove(effect);

                    var actions = profile.CallReactions
                        .ToDictionary(action => action.sourceMotionId, StringComparer.Ordinal);
                    if (commonActions == null) commonActions = actions;
                    else
                        foreach (string motionId in commonActions.Keys.Where(key => !actions.ContainsKey(key)).ToArray())
                            commonActions.Remove(motionId);
                }

                characters.Add(id, commonActions.Values.OrderBy(action => action.sourceMotionId, StringComparer.Ordinal)
                    .Where(action => motionIntents[id]?[action.sourceMotionId] is JArray { Count: > 0 })
                    .Select(action => Describe(action, motionIntents[id]?[action.sourceMotionId] as JArray)).ToArray());
                if (specialExpressions is { Length: > 0 })
                    characterExpressions.Add(id, DescribeExpressions(specialExpressions));
                if (commonEffects.Count > 0)
                    characterEffects.Add(id, commonEffects.Values.Select(cue => new { cue.id, cue.label, cue.guide }).ToArray());
            }

            if (expressions == null) throw new InvalidDataException("No video call characters found.");
            var catalog = new
            {
                expressions = DescribeExpressions(expressions.Where(expression => commonExpressions.Contains(expression.id))),
                character_expressions = characterExpressions,
                characters,
                effects = characterEffects
            };
            string output = Path.GetFullPath(Path.Combine(project, CatalogPath));
            Directory.CreateDirectory(Path.GetDirectoryName(output));
            File.WriteAllText(output, JsonConvert.SerializeObject(catalog, Formatting.Indented) + "\n");
        }

        static object[] DescribeExpressions(IEnumerable<(string id, string name, string description)> expressions) =>
            expressions.Select(expression => new { expression.id, expression.name, expression.description }).ToArray();

        static object Describe(ShowcaseReactionProfile.Reaction action, JArray intents)
        {
            string id = action.sourceMotionId;
            string name = action.displayName;
            string description = action.description;
            if (string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(description))
            {
                // Original profiles identify the gesture by its source clip name.
                string gesture = id.Split('_').Reverse().Skip(1).FirstOrDefault() ?? id;
                int version = gesture.LastIndexOf('-');
                var kind = version < 0 ? gesture : gesture.Substring(0, version);
                if (!MotionDescriptions.TryGetValue(gesture, out var labels) &&
                    !MotionDescriptions.TryGetValue(kind, out labels))
                    throw new InvalidDataException("Add the title and description for " + id);
                if (string.IsNullOrWhiteSpace(name)) name = labels.name;
                if (string.IsNullOrWhiteSpace(description)) description = labels.description;
            }
            if (intents == null || intents.Count == 0) return new { id, name, description };
            return new { id, name, description, intents };
        }
    }
}
