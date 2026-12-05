using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    internal sealed class GeneratedStoryRevision
    {
        public JObject StoryDocument { get; }
        public JObject Generation { get; }
        public StoryScript Script { get; }
        public string Directory { get; }
        public string RevisionId => (string)Generation["revisionId"];

        public GeneratedStoryRevision(string directory, JObject storyDocument, JObject generation)
        {
            Directory = directory;
            StoryDocument = storyDocument;
            Generation = generation;
            Script = StoryJson.Read<StoryScript>(storyDocument.ToString());
        }
    }

    internal sealed class GeneratedStoryRepository : IStoryScriptRepository
    {
        const string StoryFile = "story.json";
        const string GenerationFile = "generation.json";
        static readonly Regex ScriptIdPattern = new(@"\A[A-Za-z0-9][A-Za-z0-9_-]{0,63}\z");
        static readonly Regex RevisionIdPattern = new(@"\Arev_[0-9a-f]{32}\z");

        readonly string storiesPath;
        readonly string selectedRevisionId;

        public GeneratedStoryRepository(string storePath, string selectedRevisionId = null)
        {
            storiesPath = Path.Combine(Path.GetFullPath(storePath), "stories");
            this.selectedRevisionId = selectedRevisionId;
        }

        public List<string> ScriptIds() => Directory.Exists(storiesPath)
            ? Directory.EnumerateDirectories(storiesPath).Select(Path.GetFileName)
                .Where(id => ScriptIdPattern.IsMatch(id) && RevisionIds(id).Count > 0)
                .OrderBy(id => id, StringComparer.Ordinal).ToList()
            : new List<string>();

        public List<string> RevisionIds(string scriptId)
        {
            string scriptPath = ScriptPath(scriptId);
            if (!Directory.Exists(scriptPath)) return new List<string>();
            return new DirectoryInfo(scriptPath).EnumerateDirectories()
                .Where(entry => RevisionIdPattern.IsMatch(entry.Name) &&
                    File.Exists(Path.Combine(entry.FullName, StoryFile)) &&
                    File.Exists(Path.Combine(entry.FullName, GenerationFile)))
                .OrderByDescending(entry => entry.LastWriteTimeUtc)
                .ThenBy(entry => entry.Name, StringComparer.Ordinal)
                .Select(entry => entry.Name).ToList();
        }

        public StoryScript Load(string scriptId) => ReadRevision(scriptId, selectedRevisionId).Script;

        public GeneratedStoryRevision ReadRevision(string scriptId, string revisionId = null)
        {
            string scriptPath = ScriptPath(scriptId);
            revisionId ??= RevisionIds(scriptId).FirstOrDefault();
            if (revisionId == null || !RevisionIdPattern.IsMatch(revisionId))
                throw new InvalidOperationException("找不到生成剧本版本 " + scriptId);
            string path = Path.Combine(scriptPath, revisionId);
            var document = new GeneratedStoryRevision(path, ReadDocument(path, StoryFile), ReadDocument(path, GenerationFile));
            if ((string)document.StoryDocument["sourceKind"] != "generated" ||
                document.Script.ScriptId != scriptId || (string)document.Generation["scriptId"] != scriptId ||
                document.RevisionId != revisionId || (string)document.Generation["scriptRevision"] != document.Script.ScriptRevision)
                throw new InvalidOperationException("生成剧本的 ID 与仓库目录不一致。");
            return document;
        }

        public string SaveDialogue(GeneratedStoryRevision source, IReadOnlyDictionary<string, string> edits)
        {
            if (edits.Count == 0) throw new InvalidOperationException("没有需要保存的台词修改。");
            var story = (JObject)source.StoryDocument.DeepClone();
            var generation = (JObject)source.Generation.DeepClone();
            var manualNodes = new HashSet<string>(generation["manualNodeIds"].Values<string>(), StringComparer.Ordinal);
            foreach (var edit in edits)
            {
                string nodeId = edit.Key;
                string text = edit.Value;
                if (string.IsNullOrWhiteSpace(text) || text.Length - text.Count(char.IsLowSurrogate) > 240)
                    throw new InvalidOperationException($"节点 {nodeId} 的台词必须有内容，最多 240 个字符。");
                var storyNode = story["nodes"].OfType<JObject>().FirstOrDefault(node => (string)node["nodeId"] == nodeId);
                var stageNode = generation["dialogue"]["nodes"].OfType<JObject>()
                    .FirstOrDefault(node => (string)node["nodeId"] == nodeId);
                if (stageNode == null || (string)storyNode?["type"] is not ("dialogue" or "narration"))
                    throw new InvalidOperationException("生成剧本没有可编辑的节点 " + nodeId);
                storyNode["text"] = text;
                stageNode["text"] = text;
                InvalidateVoice(story, generation, storyNode, nodeId);
                manualNodes.Add(nodeId);
            }
            generation["manualNodeIds"] = new JArray(manualNodes.OrderBy(id => id, StringComparer.Ordinal));
            return Publish(source, story, generation, "editor_dialogue");
        }

        static void InvalidateVoice(JObject story, JObject generation, JObject node, string nodeId)
        {
            string eventId = (string)node["voiceEventId"];
            if (!string.IsNullOrEmpty(eventId))
            {
                foreach (var track in story["tracks"].OfType<JObject>().Where(item => (string)item["type"] == "voice").ToArray())
                {
                    var events = (JArray)track["events"];
                    foreach (var item in events.OfType<JObject>().Where(item => (string)item["eventId"] == eventId &&
                        item["data"]?["generatedVoice"] != null).ToArray())
                    {
                        item.Remove();
                        node.Remove("voiceEventId");
                    }
                    if (events.Count == 0) track.Remove();
                }
            }
            if ((string)node["type"] != "dialogue") return;
            if (generation["voice"] is not JObject voice) generation["voice"] = voice = new JObject();
            if (voice["lines"] is not JObject lines) voice["lines"] = lines = new JObject();
            lines[nodeId] = new JObject { ["status"] = "pending", ["reason"] = "dialogue_edited" };
        }

        public string SaveIntentLock(GeneratedStoryRevision source, string intentId, bool locked)
        {
            var generation = (JObject)source.Generation.DeepClone();
            var intents = generation["performance"]["intents"].OfType<JObject>();
            if (!intents.Any(item => (string)item["intentId"] == intentId))
                throw new InvalidOperationException("生成剧本没有演出意图 " + intentId);
            var manual = new HashSet<string>(generation["manualIntentIds"]?.Values<string>() ?? Enumerable.Empty<string>(),
                StringComparer.Ordinal);
            if (locked) manual.Add(intentId);
            else manual.Remove(intentId);
            generation["manualIntentIds"] = new JArray(manual.OrderBy(id => id, StringComparer.Ordinal));
            return Publish(source, (JObject)source.StoryDocument.DeepClone(), generation, "editor_performance_lock");
        }

        string Publish(GeneratedStoryRevision source, JObject story, JObject generation, string operation)
        {
            var script = StoryJson.Read<StoryScript>(story.ToString());
            var invalid = StoryScriptValidator.Validate(script).FirstOrDefault(item => item.Severity == "error");
            if (invalid != null) throw new InvalidOperationException(invalid.Message);
            string scriptRevision = StoryJson.ComputeScriptRevision(script);
            story["scriptRevision"] = scriptRevision;

            string revisionId = "rev_" + Guid.NewGuid().ToString("N");
            generation["parentRevisionId"] = source.RevisionId;
            generation["revisionId"] = revisionId;
            generation["scriptRevision"] = scriptRevision;
            generation["generatedAt"] = DateTimeOffset.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:sszzz", CultureInfo.InvariantCulture);
            generation["operation"] = operation;
            if (story["generation"] is JObject metadata)
                foreach (string field in new[] { "revisionId", "parentRevisionId", "generatedAt", "operation", "manualNodeIds", "manualIntentIds" })
                    if (metadata.ContainsKey(field)) metadata[field] = generation[field].DeepClone();
            string scriptPath = ScriptPath(script.ScriptId);
            string pendingPath = Path.Combine(scriptPath, "." + revisionId);
            Directory.CreateDirectory(pendingPath);
            var copiedVoice = new List<string>();
            try
            {
                foreach (string id in script.Tracks.Where(track => track.Type == "voice").SelectMany(track => track.Events)
                    .Select(item => (string)item.Data?["generatedVoice"]?["audioId"]).Where(id => id != null).Distinct())
                {
                    string origin = GeneratedStoryFiles.VoicePath(source.Directory, id);
                    if (!File.Exists(origin)) continue;
                    string destination = GeneratedStoryFiles.VoicePath(pendingPath, id);
                    Directory.CreateDirectory(Path.GetDirectoryName(destination));
                    copiedVoice.Add(destination);
                    File.Copy(origin, destination);
                }
                File.WriteAllText(Path.Combine(pendingPath, StoryFile), StoryJson.Write(story));
                File.WriteAllText(Path.Combine(pendingPath, GenerationFile), StoryJson.Write(generation));
                Directory.Move(pendingPath, Path.Combine(scriptPath, revisionId));
            }
            finally
            {
                if (Directory.Exists(pendingPath))
                {
                    foreach (string voice in copiedVoice) File.Delete(voice);
                    if (copiedVoice.Count > 0) Directory.Delete(Path.GetDirectoryName(copiedVoice[0]));
                    File.Delete(Path.Combine(pendingPath, StoryFile));
                    File.Delete(Path.Combine(pendingPath, GenerationFile));
                    Directory.Delete(pendingPath);
                }
            }
            return revisionId;
        }

        string ScriptPath(string scriptId)
        {
            if (scriptId == null || !ScriptIdPattern.IsMatch(scriptId))
                throw new ArgumentException("生成剧本 ID 无效。", nameof(scriptId));
            return Path.Combine(storiesPath, scriptId);
        }

        static JObject ReadDocument(string path, string fileName) =>
            StoryJson.Read<JObject>(File.ReadAllText(Path.Combine(path, fileName))) ??
            throw new InvalidOperationException("无法读取生成剧本内容 " + fileName);
    }
}
