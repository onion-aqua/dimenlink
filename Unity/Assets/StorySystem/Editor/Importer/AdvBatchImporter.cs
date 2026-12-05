using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    public sealed class AdvImportReport
    {
        public int Files { get; set; }
        public int SuccessfulFiles { get; set; }
        public int RecoveredFiles { get; set; }
        public int FailedFiles { get; set; }
        public int FilesWithDialogue { get; set; }
        public int ChoiceOptions { get; set; }
        public int UnresolvedChoiceGroups { get; set; }
        public int LinkedDialogueVoiceEvents { get; set; }
        public SortedDictionary<string, int> SourceRootCounts { get; } = new(StringComparer.Ordinal);
        public SortedDictionary<string, int> CommandCounts { get; } = new(StringComparer.Ordinal);
        public SortedDictionary<string, int> UnsupportedCommandCounts { get; } = new(StringComparer.Ordinal);
        public SortedDictionary<string, int> TrackEventCounts { get; } = new(StringComparer.Ordinal);
        public SortedDictionary<string, int> UnresolvedSourceIdCounts { get; } = new(StringComparer.Ordinal);
    }

    public static class AdvBatchImporter
    {
        static readonly UTF8Encoding Utf8 = new(false, true);
        static readonly string[] AuditedRoots =
        {
            "../work/android_extract/decoded/resources",
            "../work/character-card-original-jp/supplement",
            "../work/kotone-call-effects-20261125/sources"
        };

        public static AdvImportReport ImportAuditedSources(string projectRoot, string output, string revision = null)
        {
            string catalogPath = Path.Combine(projectRoot, "Assets/Resources/Showcase/catalog.json");
            var catalog = JObject.Parse(File.ReadAllText(catalogPath, Utf8));
            var outfits = catalog["entries"].Values<JObject>().Select(entry => (string)entry["id"]).ToArray();
            var roleIds = new HashSet<string>(outfits.Select(id => id.Split('-')[0]), StringComparer.Ordinal);
            string aliasesPath = Path.Combine(projectRoot, "../outputs/人物关系网络图_20261126/数据/character_relationships.json");
            var aliases = File.Exists(aliasesPath) ? ReadAliases(aliasesPath, roleIds) : null;
            return Import(projectRoot, AuditedRoots, output, outfits, revision, aliases);
        }

        public static AdvImportReport Import(string projectRoot, IEnumerable<string> roots, string output,
            IEnumerable<string> outfitIds, string revision = null, IReadOnlyDictionary<string, string> speakerAliases = null)
        {
            Directory.CreateDirectory(output);
            var report = new AdvImportReport();
            var issues = new List<StoryDiagnostic>();
            var unresolved = new SortedDictionary<string, SortedSet<string>>(StringComparer.Ordinal);
            var scriptIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (string relativeRoot in roots)
            {
                string root = Path.GetFullPath(Path.Combine(projectRoot, relativeRoot));
                if (!Directory.Exists(root))
                {
                    issues.Add(new StoryDiagnostic { Code = "missing_source_root", Severity = "error", Stage = "import", Message = relativeRoot });
                    report.SourceRootCounts[relativeRoot] = 0;
                    continue;
                }
                var files = Directory.GetFiles(root, "adv_*.txt").OrderBy(path => path, StringComparer.Ordinal).ToArray();
                report.SourceRootCounts.Add(relativeRoot, files.Length);
                report.Files += files.Length;
                foreach (string file in files)
                {
                    string source = Path.GetRelativePath(projectRoot, file).Replace('\\', '/');
                    try
                    {
                        var document = AdvParser.Parse(source, File.ReadAllText(file, Utf8));
                        string id = Path.GetFileNameWithoutExtension(file);
                        if (!scriptIds.Add(id)) throw new InvalidDataException($"Duplicate story ID {id}.");
                        var story = AdvStoryImporter.Import(document, outfitIds, revision, speakerAliases);
                        File.WriteAllText(Path.Combine(output, $"{id}.json"), StoryJson.Write(story) + "\n", Utf8);
                        Accumulate(story, report, unresolved);
                        issues.AddRange(story.Diagnostics);
                    }
                    catch (Exception error) when (error is IOException or UnauthorizedAccessException or DecoderFallbackException)
                    {
                        report.FailedFiles++;
                        issues.Add(new StoryDiagnostic
                        {
                            Code = "import_failed", Severity = "error", Stage = "import", Message = error.Message,
                            Source = new StorySourceReference { File = source }
                        });
                    }
                }
            }
            foreach (var set in unresolved) report.UnresolvedSourceIdCounts.Add(set.Key, set.Value.Count);
            File.WriteAllText(Path.Combine(output, "import_report.json"), StoryJson.Write(report) + "\n", Utf8);
            File.WriteAllText(Path.Combine(output, "command_counts.json"), StoryJson.Write(report.CommandCounts) + "\n", Utf8);
            File.WriteAllText(Path.Combine(output, "import_issues.json"), StoryJson.Write(issues) + "\n", Utf8);
            File.WriteAllText(Path.Combine(output, "unresolved_source_ids.json"), StoryJson.Write(unresolved) + "\n", Utf8);
            return report;
        }

        static IReadOnlyDictionary<string, string> ReadAliases(string path, HashSet<string> roleIds)
        {
            var relationship = JObject.Parse(File.ReadAllText(path, Utf8));
            return relationship["nodes"].Values<JObject>()
                .Select(node => (name: (string)node["jp"], character: (string)node["id"]))
                .Where(node => !string.IsNullOrEmpty(node.name) && roleIds.Contains(node.character))
                .GroupBy(node => node.name, StringComparer.Ordinal)
                .Where(group => group.Select(node => node.character).Distinct().Count() == 1)
                .ToDictionary(group => group.Key, group => group.First().character, StringComparer.Ordinal);
        }

        static void Accumulate(StoryScript story, AdvImportReport report, SortedDictionary<string, SortedSet<string>> unresolved)
        {
            if (story.Diagnostics.Any(issue => issue.Code == "invalid_command")) report.RecoveredFiles++;
            else report.SuccessfulFiles++;
            if (story.Nodes.Any(node => node.Type is "dialogue" or "narration")) report.FilesWithDialogue++;
            report.ChoiceOptions += story.Choices.Count;
            report.UnresolvedChoiceGroups += story.Choices.Where(choice => choice.TargetNodeId == null)
                .Select(choice => choice.NodeId).Distinct().Count();
            report.LinkedDialogueVoiceEvents += story.Nodes.Count(node => node.VoiceEventId != null);
            foreach (var command in story.Commands)
            {
                Add(report.CommandCounts, command.Name);
                if (story.UnsupportedCommands.Contains(command.Name)) Add(report.UnsupportedCommandCounts, command.Name);
            }
            foreach (var track in story.Tracks)
            {
                Add(report.TrackEventCounts, track.Type, track.Events.Count);
                foreach (var item in track.Events.Where(item => !string.IsNullOrEmpty(item.SourceAssetId) && item.RuntimeAssetId == null))
                {
                    if (!unresolved.TryGetValue(track.Type, out var ids))
                        unresolved.Add(track.Type, ids = new SortedSet<string>(StringComparer.Ordinal));
                    ids.Add(item.SourceAssetId);
                }
            }
        }

        static void Add(IDictionary<string, int> counts, string key, int increment = 1)
        {
            counts.TryGetValue(key, out int prior);
            counts[key] = prior + increment;
        }
    }
}
