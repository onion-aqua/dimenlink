using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.UIElements;

namespace Campus.Story.Editor
{
    public sealed partial class StoryPreviewWindow
    {
        VisualElement generatedRevisionActions;
        DropdownField generatedTtsMode;
        readonly List<Button> revisionControls = new();
        readonly List<Button> previewAnimationControls = new();
        Task<string> revisionJob;

        void InitializeRevisionActions(VisualElement root)
        {
            generatedRevisionActions = root.Q("generatedRevisionActions");
            generatedTtsMode = root.Q<DropdownField>("generatedTtsMode");
            generatedTtsMode.choices = new List<string> { "已配置配音", "测试音", "仅字幕" };
            generatedTtsMode.SetValueWithoutNotify(generatedTtsMode.choices[0]);
            root.Q<Button>("regenerateStoryVoice").clicked += () => RunRevision("voice", null);
            root.Q<Button>("regenerateStoryCamera").clicked += () => RunRevision("camera", null);
            root.Q<Button>("rematchStoryAssets").clicked += () => RunRevision("rematch", null);
        }

        static string DescribeStage(JToken stage)
        {
            string requested = (string)stage?["requestedTime"];
            string rendered = (string)stage?["backdropTime"];
            if (string.IsNullOrEmpty(requested) || string.IsNullOrEmpty(rendered)) return "";
            string reason = (string)stage["substitutionReason"];
            return $"\n时间  {requested} → {rendered}" +
                (reason == null ? "" : $"  ·  替代背景 {reason}");
        }

        string DescribeVoice(StoryNode line, JToken voice)
        {
            string status = (string)voice?["status"];
            string reason = (string)voice?["reason"];
            if (status == "ready")
            {
                string id = (string)voice["audioId"];
                if (id != null && !File.Exists(GeneratedStoryFiles.VoicePath(generatedDocument.Directory, id)))
                    return "语音文件缺失，播放时显示字幕";
                string cache = (bool?)voice["cacheHit"] == true ? "缓存命中" :
                    (bool?)voice["retained"] == true ? "沿用此句语音" : "生成完成";
                return $"语音就绪  ·  {(double?)voice["durationSeconds"]:F2} 秒  ·  {cache}  ·  " +
                    $"{voice["voiceProfileId"] ?? voice["provider"]}".TrimEnd();
            }
            if (line.VoiceEventId != null) return "剧情原声";
            string state = status switch { "failed" => "语音生成失败", "pending" => "语音待生成", _ => "字幕" };
            return reason == null ? state : $"{state}  ·  {reason}";
        }

        VisualElement LineRevisionActions(string nodeId)
        {
            var row = new VisualElement();
            row.AddToClassList("story-row");
            AddRevisionButton(row, "重生成语音", () => RunRevision("voice", nodeId));
            AddRevisionButton(row, "重生成动作", () => RunRevision("motion", nodeId));
            AddRevisionButton(row, "重生成表情", () => RunRevision("face", nodeId));
            AddRevisionButton(row, "重生成镜头", () => RunRevision("camera", nodeId));
            AddRevisionButton(row, "重新匹配", () => RunRevision("rematch", nodeId));
            return row;
        }

        void AddRevisionButton(VisualElement root, string label, Action action)
        {
            var button = new Button(action) { text = label };
            revisionControls.Add(button);
            root.Add(button);
        }

        void AddIntentControls(VisualElement container, string intentId, JObject resolution)
        {
            var candidates = new Foldout { text = "Resolver 候选", value = false };
            foreach (var channel in Objects(resolution?["channels"]))
                foreach (var item in Objects(channel["candidates"]))
                {
                    string reasons = string.Join("、", item["blockers"]?.Values<string>() ?? Enumerable.Empty<string>());
                    string eligibility = (bool?)item["eligible"] == true ? "可用" : reasons;
                    candidates.Add(Detail($"{channel["channel"]}  ·  {item["assetId"]}  ·  {eligibility}"));
                }
            if (candidates.contentContainer.childCount != 0) container.Add(candidates);

            bool locked = generatedDocument.Generation["manualIntentIds"]?.Values<string>().Contains(intentId) == true;
            var row = new VisualElement();
            row.AddToClassList("story-row");
            if (locked || Objects(resolution?["channels"]).Any(item => !string.IsNullOrEmpty((string)item["selectedAssetId"])))
                AddRevisionButton(row, locked ? "解除演出锁定" : "锁定已确认演出", () => SaveIntentLock(intentId, !locked));

            foreach (var track in generatedDocument.Script.Tracks.Where(item => item.Type is "body_motion" or "face_motion" or "expression"))
                foreach (var motion in track.Events.Where(item => (string)item.Data?["narrativeIntentId"] == intentId))
                {
                    var button = new Button(() => PreviewGeneratedAnimation(motion.EventId))
                    { text = track.Type == "body_motion" ? "预览动作" : "预览表情" };
                    previewAnimationControls.Add(button);
                    row.Add(button);
                }
            if (row.childCount > 0) container.Add(row);
        }

        void SaveIntentLock(string intentId, bool locked)
        {
            try
            {
                generatedRevisionId = generatedRepository.SaveIntentLock(generatedDocument, intentId, locked);
                RefreshGeneratedStore();
                generatedNotice.text = locked ? "演出已锁定到新版本" : "演出锁定已解除";
            }
            catch (Exception error) { generatedNotice.text = error.Message; }
        }

        void UpdateAnimationPreviewActions()
        {
            var state = observedPlayer?.State;
            bool canPreview = EditorApplication.isPlaying && revisionJob == null && dialogueEdits.Count == 0 &&
                session?.IsLoading != true && state is not (StoryPlayerState.Playing or StoryPlayerState.Paused or StoryPlayerState.WaitingForChoice);
            foreach (var control in previewAnimationControls) control.SetEnabled(canPreview);
        }

        void PreviewGeneratedAnimation(string eventId)
        {
            try
            {
                var previewSession = LoadGeneratedForPlayback();
                IVisualElementScheduledItem pending = null;
                pending = rootVisualElement.schedule.Execute(() =>
                {
                    if (previewSession != null && previewSession.IsLoading) return;
                    pending?.Pause();
                    if (previewSession == null) return;
                    if (!previewSession.PreviewAnimation(eventId))
                        generatedNotice.text = previewSession.Error ?? "当前演出无法预览。";
                }).Every(100);
            }
            catch (Exception error) { generatedNotice.text = error.Message; }
        }

        void RunRevision(string operation, string nodeId)
        {
            if (revisionJob != null || dialogueEdits.Count != 0 || generatedDocument == null) return;
            string project = Path.GetFullPath(Path.Combine(Application.dataPath, ".."));
            string python = Path.Combine(project, "companion-memory", "server", ".venv", "Scripts", "python.exe");
            if (!File.Exists(python)) python = "python";
            string mode = generatedTtsMode.index switch { 1 => "mock", 2 => "off", _ => "configured" };
            var arguments = new List<string>
            {
                "-X", "utf8", "-B", "-m", "Tools.story_generation", "--store", generatedStorePath, "--tts", mode,
                "revise", Path.Combine(generatedDocument.Directory, "story.json"), operation,
            };
            if (!string.IsNullOrEmpty(nodeId)) arguments.AddRange(new[] { "--target", nodeId });
            revisionJob = Task.Run(() => ExecuteRevision(project, python, arguments));
            generatedNotice.text = "正在生成新版本…";
            UpdateGeneratedActions();
        }

        void PollRevision()
        {
            if (revisionJob == null || !revisionJob.IsCompleted) return;
            var job = revisionJob;
            revisionJob = null;
            try
            {
                generatedRevisionId = job.GetAwaiter().GetResult();
                RefreshGeneratedStore();
                if (generatedDocument?.RevisionId == generatedRevisionId) generatedNotice.text = "已生成新版本";
            }
            catch (Exception error) { generatedNotice.text = error.Message; }
            UpdateGeneratedActions();
        }

        static string ExecuteRevision(string project, string python, IEnumerable<string> arguments)
        {
            var command = new ProcessStartInfo(python)
            {
                WorkingDirectory = project, Arguments = string.Join(" ", arguments.Select(QuoteArgument)),
                UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8, CreateNoWindow = true,
            };
            using var process = Process.Start(command) ?? throw new InvalidOperationException("无法启动剧情生成工具。");
            Task<string> output = process.StandardOutput.ReadToEndAsync();
            Task<string> errors = process.StandardError.ReadToEndAsync();
            process.WaitForExit();
            if (process.ExitCode != 0)
                throw new InvalidOperationException($"剧情生成失败。{errors.GetAwaiter().GetResult().Trim()}");
            var result = JObject.Parse(output.GetAwaiter().GetResult());
            return (string)result["revisionId"] ?? throw new InvalidOperationException("生成工具未返回版本标识。");
        }

        static string QuoteArgument(string value) => "\"" + Regex.Replace(value, @"(\\*)(""|$)", match =>
            match.Groups[1].Value + match.Groups[1].Value + (match.Groups[2].Length == 0 ? "" : "\\\"")) + "\"";
    }
}
