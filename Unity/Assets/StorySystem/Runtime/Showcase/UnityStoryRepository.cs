using System;
using System.IO;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Story
{
    public static class UnityStoryRepository
    {
        public const string ResourceFolder = "StorySystem/Scripts/";

        public static StoryScript Load(string scriptId)
        {
            if (string.IsNullOrWhiteSpace(scriptId)) throw new ArgumentException("剧情 ID 为空。");
            foreach (char character in scriptId)
                if (!(character is >= 'A' and <= 'Z' or >= 'a' and <= 'z' or >= '0' and <= '9' or '_' or '-'))
                    throw new ArgumentException("剧情 ID 含无效字符。");

            var asset = Resources.Load<TextAsset>(ResourceFolder + scriptId);
            if (asset == null) throw new InvalidOperationException("找不到本地剧本 " + scriptId);
            var script = Read(asset);
            if (script.ScriptId != scriptId) throw new InvalidOperationException("剧情文件 ID 与入口不一致。");
            return script;
        }

        public static StoryScript Read(TextAsset asset)
        {
            if (asset == null) throw new ArgumentNullException(nameof(asset));
            return Read(asset.text);
        }

        public static StoryScript LoadPrivateGenerated(string scriptId, string revisionId, out string directory)
        {
            directory = GeneratedStoryFiles.RevisionDirectory(Path.Combine(Application.persistentDataPath, "story-generation"),
                scriptId, revisionId);
            var story = PublishedStoryPackage.ReadDocument(directory, "story.json");
            var script = Read(story.ToString(Newtonsoft.Json.Formatting.None));
            var metadata = PublishedStoryPackage.ReadDocument(directory, "generation.json");
            if (script.ScriptId != scriptId || (string)metadata?["scriptId"] != scriptId ||
                (string)metadata["revisionId"] != revisionId || (string)metadata["scriptRevision"] != script.ScriptRevision)
                throw new InvalidDataException("生成剧情文件与仓库版本不一致。");
            PublishedStoryPackage.Validate(directory, story, metadata, script, revisionId);
            return script;
        }

        internal static StoryScript Read(string text)
        {
            var json = JObject.Parse(text);
            var version = (string)json["schemaVersion"];
            if (!Version.TryParse(version, out var parsed) || parsed.Major != 1 || parsed.Revision != -1 || parsed.Build < 0)
                throw new InvalidOperationException("无法读取 StoryScript 版本 " + version);
            return StoryJson.Read<StoryScript>(text);
        }
    }

    sealed class StoryPlaybackBuffer
    {
        readonly string path;
        (DateTime Changed, long Length) read;

        internal string Directory { get; }
        internal bool Complete { get; private set; }

        internal StoryPlaybackBuffer(string revisionId)
        {
            Directory = GeneratedStoryFiles.RollingDirectory(Path.Combine(Application.persistentDataPath, "story-generation"),
                revisionId);
            path = Path.Combine(Directory, "story.json");
        }

        internal StoryScript ReadUpdate()
        {
            var file = new FileInfo(path);
            var stamp = (file.LastWriteTimeUtc, file.Length);
            if (stamp == read) return null;
            var document = PublishedStoryPackage.ReadDocument(Directory, "story.json");
            var script = UnityStoryRepository.Read(document["script"].ToString(Newtonsoft.Json.Formatting.None));
            read = stamp;
            Complete = (bool?)document["complete"] == true;
            return script;
        }
    }
}
