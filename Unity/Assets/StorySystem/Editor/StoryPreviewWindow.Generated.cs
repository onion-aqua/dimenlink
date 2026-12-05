using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.UIElements;

namespace Campus.Story.Editor
{
    public sealed partial class StoryPreviewWindow
    {
        [SerializeField] bool useGenerated;
        [SerializeField] string generatedStorePath;
        [SerializeField] string generatedScriptId;
        [SerializeField] string generatedRevisionId;

        readonly Dictionary<string, string> dialogueEdits = new(StringComparer.Ordinal);
        GeneratedStoryRepository generatedRepository;
        GeneratedStoryRevision generatedDocument;
        VisualElement fixedSource, generatedSource, generatedDetails, generatedLines;
        Label generatedStore, generatedNotice, generatedTitle, generatedScene;
        Foldout generatedOutline, generatedGlobalPerformance;
        DropdownField generatedStory, generatedRevision;
        Button chooseGeneratedStore, refreshGenerated, saveGenerated, discardGenerated;

        public static StoryPreviewWindow OpenGenerated(string storePath, string scriptId, string revisionId = null)
        {
            var window = OpenPreviewWindow();
            if (window.dialogueEdits.Count != 0) throw new InvalidOperationException("请先保存当前的台词修改。");
            window.useGenerated = true;
            window.generatedStorePath = Path.GetFullPath(storePath);
            window.generatedScriptId = scriptId;
            window.generatedRevisionId = revisionId;
            if (window.generatedSource == null) window.CreateGUI();
            else window.ShowSource(true);
            if (window.generatedDocument == null || window.generatedDocument.Script.ScriptId != scriptId ||
                (revisionId != null && window.generatedDocument.RevisionId != revisionId))
                throw new InvalidOperationException(string.IsNullOrEmpty(window.generatedNotice?.text)
                    ? $"找不到生成剧本 {scriptId} {revisionId}" : window.generatedNotice.text);
            return window;
        }

        public ShowcaseStorySession LoadGeneratedForPlayback(bool restoreProgress = false)
        {
            if (generatedDocument == null) throw new InvalidOperationException("请选择生成剧本版本。");
            if (dialogueEdits.Count != 0) throw new InvalidOperationException("请保存台词修改后再加载。");
            string revisionId = generatedDocument.RevisionId;
            string scriptId = generatedDocument.Script.ScriptId;
            IStoryScriptRepository repository = new GeneratedStoryRepository(generatedStorePath, revisionId);
            return LoadIntoSession(repository.Load(scriptId), restoreProgress, $"{scriptId}.{revisionId}", generatedDocument.Directory);
        }

        public string SaveGeneratedDialogue(string nodeId, string text)
        {
            var item = generatedDocument?.Script.Nodes.FirstOrDefault(candidate => candidate.NodeId == nodeId);
            if (item == null) throw new InvalidOperationException("生成剧本没有节点 " + nodeId);
            UpdateDialogueEdit(item, text);
            return SaveGeneratedRevision();
        }

        void InitializeGenerated(VisualElement root)
        {
            fixedSource = root.Q("fixedSource");
            generatedSource = root.Q("generatedSource");
            generatedDetails = root.Q("generatedDetails");
            generatedLines = root.Q("generatedLines");
            generatedStore = root.Q<Label>("generatedStore");
            generatedNotice = root.Q<Label>("generatedNotice");
            generatedTitle = root.Q<Label>("generatedTitle");
            generatedScene = root.Q<Label>("generatedScene");
            generatedOutline = root.Q<Foldout>("generatedOutline");
            generatedGlobalPerformance = root.Q<Foldout>("generatedGlobalPerformance");
            generatedStory = root.Q<DropdownField>("generatedStory");
            generatedRevision = root.Q<DropdownField>("generatedRevision");
            chooseGeneratedStore = root.Q<Button>("chooseGeneratedStore");
            refreshGenerated = root.Q<Button>("refreshGenerated");
            saveGenerated = root.Q<Button>("saveGenerated");
            discardGenerated = root.Q<Button>("discardGenerated");

            root.Q<Button>("showGenerated").clicked += () => ShowSource(true);
            refreshGenerated.clicked += RefreshGeneratedStore;
            chooseGeneratedStore.clicked += ChooseGeneratedStore;
            generatedStory.RegisterValueChangedCallback(eventData =>
            {
                generatedScriptId = eventData.newValue;
                generatedRevisionId = null;
                RefreshGeneratedStore();
            });
            generatedRevision.RegisterValueChangedCallback(eventData =>
            {
                generatedRevisionId = eventData.newValue;
                RefreshGeneratedStore();
            });
            saveGenerated.clicked += () =>
            {
                try { SaveGeneratedRevision(); }
                catch (Exception failure) { generatedNotice.text = failure.Message; }
            };
            discardGenerated.clicked += () =>
            {
                dialogueEdits.Clear();
                RefreshGeneratedStore();
            };
            InitializeRevisionActions(root);
            ShowSource(useGenerated);
        }

        void ShowSource(bool generated)
        {
            if (generated != useGenerated && preview is ScrollView scroll) scroll.scrollOffset = Vector2.zero;
            useGenerated = generated;
            loadError = null;
            fixedSource.EnableInClassList("is-hidden", generated);
            generatedSource.EnableInClassList("is-hidden", !generated);
            generatedDetails.EnableInClassList("is-hidden", !generated || generatedDocument == null);
            ShowAssets(false);
            if (generated && dialogueEdits.Count == 0) RefreshGeneratedStore();
            else if (generated && generatedLines.childCount == 0 && generatedDocument != null)
            {
                RenderGeneratedDocument();
                UpdateGeneratedActions();
            }
        }

        void ChooseGeneratedStore()
        {
            string selected = EditorUtility.OpenFolderPanel("选择包含 stories 的剧情仓库", generatedStorePath, "");
            if (string.IsNullOrEmpty(selected)) return;
            generatedStorePath = selected;
            generatedScriptId = null;
            generatedRevisionId = null;
            RefreshGeneratedStore();
        }

        void RefreshGeneratedStore()
        {
            if (string.IsNullOrEmpty(generatedStorePath))
                generatedStorePath = Path.GetFullPath(Path.Combine(Application.dataPath, "..", "..", "work", "story-system-phase3b"));
            generatedStore.text = generatedStore.tooltip = generatedStorePath;
            generatedDocument = null;
            loadError = null;
            generatedNotice.text = "";
            try
            {
                generatedRepository = new GeneratedStoryRepository(generatedStorePath);
                generatedScriptId = SelectOption(generatedStory, generatedRepository.ScriptIds(), generatedScriptId);
                generatedRevisionId = SelectOption(generatedRevision, generatedScriptId == null
                    ? new List<string>() : generatedRepository.RevisionIds(generatedScriptId), generatedRevisionId);
                if (generatedRevisionId != null)
                {
                    generatedDocument = generatedRepository.ReadRevision(generatedScriptId, generatedRevisionId);
                    RenderGeneratedDocument();
                }
                else generatedNotice.text = "仓库没有生成剧本。请选择生成命令的存储目录。";
            }
            catch (Exception failure)
            {
                generatedDocument = null;
                generatedNotice.text = failure.Message;
            }
            generatedDetails.EnableInClassList("is-hidden", !useGenerated || generatedDocument == null);
            UpdateGeneratedActions();
        }

        static string SelectOption(DropdownField field, List<string> options, string selected)
        {
            field.choices = options;
            string value = options.Contains(selected) ? selected : options.FirstOrDefault();
            field.SetValueWithoutNotify(value ?? "");
            return value;
        }

        void RenderGeneratedDocument()
        {
            var script = generatedDocument.Script;
            var generation = generatedDocument.Generation;
            revisionControls.Clear();
            previewAnimationControls.Clear();
            var outline = generation["outline"];
            generatedTitle.text = script.Title ?? script.ScriptId;
            generatedScene.text = $"场景  {script.Scene?.RuntimeSceneId ?? (string)outline?["scene"] ?? "—"}\n" +
                $"角色  {string.Join("  ·  ", script.Actors.Select(item => $"{item.CharacterId} ({item.OutfitId})"))}" +
                DescribeStage(generation["stage"]);
            RenderGeneratedCost(generation);
            generatedOutline.Clear();
            foreach (var beat in Objects(outline?["beats"]))
            {
                string arcs = string.Join("  ·  ", Objects(beat["emotionalArc"]).Select(item =>
                    $"{item["characterId"]} {item["transition"]}"));
                generatedOutline.Add(Detail($"{beat["purpose"]}  ·  {beat["beatId"]}\n{beat["description"]}" +
                    (arcs.Length == 0 ? "" : "\n情绪变化  " + arcs)));
                if (beat["choice"] is JObject choice)
                    generatedOutline.Add(Detail($"{choice["prompt"]}\n" + string.Join("\n",
                        Objects(choice["options"]).Select(option => $"{option["text"]} → {option["beatId"]}"))));
            }

            var intents = Objects(generation["performance"]?["intents"])
                .ToLookup(item => (string)item["timing"]?["dialogueNodeId"], StringComparer.Ordinal);
            var resolutions = Objects(generation["resolution"]?["resolutions"])
                .ToDictionary(item => (string)item["intentId"], StringComparer.Ordinal);
            var stageNodes = Objects(generation["dialogue"]?["nodes"])
                .ToDictionary(item => (string)item["nodeId"], StringComparer.Ordinal);
            var manualNodes = new HashSet<string>(generation["manualNodeIds"].Values<string>(), StringComparer.Ordinal);
            generatedGlobalPerformance.Clear();
            foreach (var track in script.Tracks)
                foreach (var performance in track.Events)
                    if (performance.Data?["narrativeIntentId"] == null && !string.IsNullOrEmpty(performance.RuntimeAssetId))
                        generatedGlobalPerformance.Add(Detail($"{track.Type}  ·  {performance.RuntimeAssetId}"));
            AddPerformance(generatedGlobalPerformance, intents[null], resolutions);
            generatedGlobalPerformance.EnableInClassList("is-hidden", generatedGlobalPerformance.contentContainer.childCount == 0);

            generatedLines.Clear();
            foreach (var line in script.Nodes.Where(item => stageNodes.ContainsKey(item.NodeId)))
            {
                var stage = stageNodes[line.NodeId];
                var card = new VisualElement();
                card.AddToClassList("story-glass");
                string speaker = line.OriginalSpeakerName ?? line.SpeakerSlotId ?? "旁白";
                card.Add(Detail($"{speaker}  ·  {line.NodeId}" + (manualNodes.Contains(line.NodeId) ? "  ·  人工修改" : "")));
                var text = new TextField { multiline = true, verticalScrollerVisibility = ScrollerVisibility.Auto };
                text.AddToClassList("story-generated-line");
                text.SetValueWithoutNotify(dialogueEdits.TryGetValue(line.NodeId, out string edit) ? edit : line.Text);
                text.RegisterValueChangedCallback(eventData => UpdateDialogueEdit(line, eventData.newValue));
                card.Add(text);
                if (line.Type == "dialogue")
                {
                    card.Add(Detail(DescribeVoice(line, generation["voice"]?["lines"]?[line.NodeId])));
                    card.Add(LineRevisionActions(line.NodeId));
                }
                var performance = new Foldout { text = "演出意图与资源", value = false };
                performance.Add(Detail($"台词意图  {stage["emotionIntent"]}  ·  {stage["dialoguePurpose"]}"));
                AddPerformance(performance, intents[line.NodeId], resolutions);
                card.Add(performance);
                generatedLines.Add(card);
            }
        }

        void AddPerformance(VisualElement container, IEnumerable<JObject> intents,
            IReadOnlyDictionary<string, JObject> resolutions)
        {
            foreach (var intent in intents)
            {
                resolutions.TryGetValue((string)intent["intentId"], out var resolution);
                var timing = intent["timing"];
                var lines = new List<string>
                {
                    $"{intent["actorSlotId"]}  ·  {intent["intentId"]}  ·  {(string)resolution?["resolutionStatus"] ?? "待解析"}",
                    $"时间  {timing["relation"]}  {timing["offsetSeconds"]} s"
                };
                if (intent["emotion"] is JObject emotion)
                    lines.Add($"情绪  {emotion["primary"]}  ·  强度 {emotion["intensity"]}");
                if (resolution?["reason"] != null) lines.Add("未解析  " + resolution["reason"]);
                if (intent["gaze"] is JObject gaze)
                    lines.Add($"视线  {gaze["targetActorSlotId"]}  ·  {gaze["targetBone"]}");
                if (intent["camera"] is JObject camera)
                    lines.Add($"镜头  {camera["intent"]}  ·  {camera["targetActorSlotId"]} {camera["otherActorSlotId"]}".TrimEnd());
                if (!Objects(resolution?["channels"]).Any())
                {
                    if (intent["body"] is JObject body) lines.Add($"身体  {body["actionIntent"]} {body["gestureIntent"]}".TrimEnd());
                    if (intent["face"] is JObject face) lines.Add($"表情  {face["expressionIntent"]}");
                }
                foreach (var channel in Objects(resolution?["channels"]))
                {
                    string requested = $"{channel["channel"]}  ·  {channel["requestedIntent"]}";
                    string assetId = (string)channel["selectedAssetId"];
                    if (!string.IsNullOrEmpty(assetId)) lines.Add($"{requested} → {assetId}");
                    else
                    {
                        var blockers = Objects(channel["candidates"]).SelectMany(candidate => candidate["blockers"].Values<string>())
                            .Distinct().OrderBy(item => item, StringComparer.Ordinal);
                        string reason = string.Join("  ·  ", new[] { (string)channel["reason"] }.Concat(blockers));
                        lines.Add($"{requested}  ·  未解析 {reason}");
                    }
                }
                container.Add(Detail(string.Join("\n", lines)));
                AddIntentControls(container, (string)intent["intentId"], resolution);
            }
        }

        static IEnumerable<JObject> Objects(JToken items) => items?.OfType<JObject>() ?? Enumerable.Empty<JObject>();

        static Label Detail(string value)
        {
            var label = new Label(value);
            label.AddToClassList("story-wrap");
            label.AddToClassList("story-generated-detail");
            return label;
        }

        void UpdateDialogueEdit(StoryNode line, string text)
        {
            if (text == line.Text) dialogueEdits.Remove(line.NodeId);
            else dialogueEdits[line.NodeId] = text;
            generatedNotice.text = dialogueEdits.Count == 0 ? "" : $"待保存 {dialogueEdits.Count} 处台词修改";
            UpdateGeneratedActions();
        }

        void UpdateGeneratedActions()
        {
            bool dirty = dialogueEdits.Count > 0;
            bool editing = revisionJob == null;
            chooseGeneratedStore.SetEnabled(editing && !dirty);
            refreshGenerated.SetEnabled(editing && !dirty);
            generatedStory.SetEnabled(editing && !dirty && generatedStory.choices.Count > 0);
            generatedRevision.SetEnabled(editing && !dirty && generatedRevision.choices.Count > 0);
            saveGenerated.SetEnabled(editing && dirty && generatedDocument != null);
            discardGenerated.SetEnabled(editing && dirty);
            generatedRevisionActions.SetEnabled(editing && !dirty);
            foreach (var control in revisionControls) control.SetEnabled(editing && !dirty);
            foreach (var field in generatedLines.Query<TextField>().ToList()) field.SetEnabled(editing);
            UpdateAnimationPreviewActions();
        }

        string SaveGeneratedRevision()
        {
            string revisionId = generatedRepository.SaveDialogue(generatedDocument, dialogueEdits);
            dialogueEdits.Clear();
            generatedRevisionId = revisionId;
            RefreshGeneratedStore();
            if (generatedDocument?.RevisionId == revisionId)
                generatedNotice.text = "已保存新版本。加载后可播放修改后的台词。";
            return revisionId;
        }
    }
}
