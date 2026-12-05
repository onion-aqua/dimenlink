using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Campus.Showcase;
using UnityEditor;
using UnityEditor.UIElements;
using UnityEngine;
using UnityEngine.UIElements;

namespace Campus.Story.Editor
{
    public sealed partial class StoryPreviewWindow : EditorWindow
    {
        const string TemplatePath = "Assets/StorySystem/Editor/StoryPreviewWindow.uxml";
        const string DefaultScriptId = "adv_dear_fktn_001";
        const string AnyType = "全部类型";
        const string AnyActor = "全部角色";
        const string AnyStatus = "全部状态";

        [SerializeField] TextAsset selectedScript;
        [SerializeField] string selectedScriptId = DefaultScriptId;

        ObjectField scriptAsset;
        TextField scriptId, diagnostics, assetSearch, assetDetails;
        Label status, error, actor, node, tracks, assetCount;
        VisualElement preview, assets, choiceButtons;
        Button load, play, pause, resume, stop, skip, save, restore;
        DropdownField assetType, assetActor, assetStatus;
        ListView assetList;
        IVisualElementScheduledItem refresh;

        StoryAssetRegistry registry;
        readonly List<StoryAsset> visibleAssets = new();
        readonly SortedDictionary<string, StoryScheduledEvent> lastEvents = new(StringComparer.Ordinal);
        ShowcaseStorySession session;
        StoryPlayer observedPlayer;
        StoryNode displayedChoice;
        int diagnosticCount = -1;
        string loadError;

        [MenuItem("Window/CampusShowcase/Story Preview")]
        public static void Open() => OpenPreviewWindow();

        static StoryPreviewWindow OpenPreviewWindow()
        {
            var window = GetWindow<StoryPreviewWindow>();
            window.titleContent = new GUIContent("Story Preview");
            window.minSize = new Vector2(460, 390);
            return window;
        }

        public void CreateGUI()
        {
            var root = rootVisualElement;
            root.Clear();
            var template = AssetDatabase.LoadAssetAtPath<VisualTreeAsset>(TemplatePath);
            if (template == null)
            {
                root.Add(new HelpBox("找不到 Story Preview 布局。", HelpBoxMessageType.Error));
                return;
            }
            template.CloneTree(root);
            root.EnableInClassList("story-light", !EditorGUIUtility.isProSkin);
            preview = root.Q("preview");
            assets = root.Q("assets");
            status = root.Q<Label>("status");
            error = root.Q<Label>("error");
            actor = root.Q<Label>("actor");
            node = root.Q<Label>("node");
            tracks = root.Q<Label>("tracks");
            choiceButtons = root.Q("choices");
            diagnostics = root.Q<TextField>("diagnostics");
            diagnostics.isReadOnly = true;
            diagnostics.verticalScrollerVisibility = ScrollerVisibility.Auto;

            scriptAsset = root.Q<ObjectField>("scriptAsset");
            scriptAsset.objectType = typeof(TextAsset);
            scriptAsset.allowSceneObjects = false;
            scriptAsset.SetValueWithoutNotify(selectedScript);
            scriptAsset.RegisterValueChangedCallback(evt =>
            {
                selectedScript = evt.newValue as TextAsset;
                scriptId.SetEnabled(selectedScript == null);
                loadError = null;
            });
            scriptId = root.Q<TextField>("scriptId");
            scriptId.SetValueWithoutNotify(selectedScriptId);
            scriptId.SetEnabled(selectedScript == null);
            scriptId.RegisterValueChangedCallback(evt =>
            {
                selectedScriptId = evt.newValue.Trim();
                loadError = null;
            });

            Bind("showPreview", () => ShowSource(false));
            Bind("showAssets", () => ShowAssets(true));
            Bind("openRelationships", OpenCharacterRelationships);
            load = Bind("load", () => Load(false));
            restore = Bind("restore", () => Load(true));
            play = Bind("play", () => observedPlayer?.Play());
            pause = Bind("pause", () => observedPlayer?.Pause());
            resume = Bind("resume", () => observedPlayer?.Resume());
            stop = Bind("stop", () => observedPlayer?.Stop());
            skip = Bind("skip", () => observedPlayer?.Skip());
            save = Bind("save", () =>
            {
                if (observedPlayer?.SaveProgress() == true) ShowNotification(new GUIContent("已保存剧情进度"));
            });
            InitializeGenerated(root);

            assetSearch = root.Q<TextField>("assetSearch");
            assetType = root.Q<DropdownField>("assetType");
            assetActor = root.Q<DropdownField>("assetActor");
            assetStatus = root.Q<DropdownField>("assetStatus");
            assetCount = root.Q<Label>("assetCount");
            assetDetails = root.Q<TextField>("assetDetails");
            assetDetails.isReadOnly = true;
            assetDetails.verticalScrollerVisibility = ScrollerVisibility.Auto;
            assetList = root.Q<ListView>("assetList");
            assetList.itemsSource = visibleAssets;
            assetList.fixedItemHeight = 23;
            assetList.selectionType = SelectionType.Single;
            assetList.makeItem = () =>
            {
                var row = new Label();
                row.AddToClassList("story-asset-row");
                return row;
            };
            assetList.bindItem = (element, index) =>
            {
                var item = visibleAssets[index];
                var row = (Label)element;
                row.text = $"{item.Type}  ·  {item.StatusId}  ·  {item.SourceId ?? "—"} → {item.AssetId}";
                row.tooltip = Describe(item);
            };
            assetList.selectionChanged += selection =>
                assetDetails.SetValueWithoutNotify(selection.FirstOrDefault() is StoryAsset item ? Describe(item) : "");
            assetSearch.RegisterValueChangedCallback(_ => FilterAssets());
            assetType.RegisterValueChangedCallback(_ => FilterAssets());
            assetActor.RegisterValueChangedCallback(_ => FilterAssets());
            assetStatus.RegisterValueChangedCallback(_ => FilterAssets());
            Bind("refreshAssets", RefreshRegistry);

            refresh?.Pause();
            Observe(null);
            RefreshPlayback();
            refresh = root.schedule.Execute(RefreshPlayback).Every(200);

            Button Bind(string elementName, Action callback)
            {
                var button = root.Q<Button>(elementName);
                button.clicked += callback;
                return button;
            }
        }

        void OnDisable()
        {
            refresh?.Pause();
            if (observedPlayer != null) observedPlayer.EventDispatched -= ShowTrackEvent;
            observedPlayer = null;
        }

        void ShowAssets(bool showing)
        {
            preview.EnableInClassList("is-hidden", showing);
            assets.EnableInClassList("is-hidden", !showing);
            rootVisualElement.Q<Button>("showAssets").EnableInClassList("story-selected-tab", showing);
            rootVisualElement.Q<Button>("showPreview").EnableInClassList("story-selected-tab", !showing && !useGenerated);
            rootVisualElement.Q<Button>("showGenerated").EnableInClassList("story-selected-tab", !showing && useGenerated);
            if (showing) RefreshRegistry();
        }

        void Load(bool restoreProgress)
        {
            loadError = null;
            try
            {
                if (useGenerated) LoadGeneratedForPlayback(restoreProgress);
                else LoadIntoSession(selectedScript != null
                    ? UnityStoryRepository.Read(selectedScript)
                    : UnityStoryRepository.Load(selectedScriptId), restoreProgress);
            }
            catch (Exception failure)
            {
                loadError = failure.Message;
            }
            RefreshPlayback();
        }

        ShowcaseStorySession LoadIntoSession(StoryScript script, bool restoreProgress, string instanceId = null,
            string revisionDirectory = null)
        {
            var app = UnityEngine.Object.FindAnyObjectByType<ShowcaseApp>();
            if (!EditorApplication.isPlaying || app == null)
                throw new InvalidOperationException("请在 Showcase 场景中进入 Play Mode。");
            session = app.GetComponent<ShowcaseStorySession>();
            if (session == null) session = app.gameObject.AddComponent<ShowcaseStorySession>();
            session.Load(script, instanceId ?? script.ScriptId, restoreProgress, revisionDirectory);
            return session;
        }

        void RefreshPlayback()
        {
            PollRevision();
            if (!EditorApplication.isPlaying) session = null;
            else if (session == null) session = UnityEngine.Object.FindAnyObjectByType<ShowcaseStorySession>();
            Observe(session != null ? session.Player : null);

            var player = observedPlayer;
            bool loading = session != null && session.IsLoading;
            var state = loading ? StoryPlayerState.Loading : player?.State ?? StoryPlayerState.Idle;
            var currentNode = player?.CurrentNode;
            string script = player?.Script == null ? "" : $"  ·  {player.Script.Title ?? player.Script.ScriptId}";
            status.text = EditorApplication.isPlaying
                ? $"{state}{script}  ·  {player?.CurrentTimeSeconds ?? 0:F3} s  ·  待完成语音 {player?.PendingVoiceCount ?? 0}"
                : "在 Showcase 场景进入 Play Mode 后可加载剧本。";
            error.text = loadError ?? (session != null ? session.Error : null);
            error.EnableInClassList("is-hidden", string.IsNullOrEmpty(error.text));
            actor.text = session != null ? session.ActorStatus : "";
            actor.EnableInClassList("is-hidden", string.IsNullOrEmpty(actor.text));
            node.text = currentNode == null ? "等待剧情节点" : DisplayNode(currentNode);
            bool canLoad = EditorApplication.isPlaying && !loading &&
                (!useGenerated || (generatedDocument != null && dialogueEdits.Count == 0));
            load.SetEnabled(canLoad);
            restore.SetEnabled(canLoad);
            play.SetEnabled(state is StoryPlayerState.Ready or StoryPlayerState.Stopped or StoryPlayerState.Completed);
            pause.SetEnabled(state == StoryPlayerState.Playing);
            resume.SetEnabled(state == StoryPlayerState.Paused);
            stop.SetEnabled(state is StoryPlayerState.Ready or StoryPlayerState.Playing or StoryPlayerState.Paused
                or StoryPlayerState.WaitingForChoice);
            skip.SetEnabled(state is StoryPlayerState.Playing or StoryPlayerState.Paused);
            save.SetEnabled(player?.Script != null && state != StoryPlayerState.Failed);
            UpdateAnimationPreviewActions();

            var choiceNode = state == StoryPlayerState.WaitingForChoice ? currentNode : null;
            if (choiceNode != displayedChoice)
            {
                displayedChoice = choiceNode;
                choiceButtons.Clear();
                choiceButtons.EnableInClassList("is-hidden", choiceNode == null);
                if (choiceNode != null)
                {
                    foreach (var option in player.CurrentChoices)
                    {
                        var button = new Button(() => player.Choose(option.ChoiceId)) { text = option.Text ?? option.ChoiceId };
                        bool resolved = player.CanChoose(option.ChoiceId);
                        button.SetEnabled(resolved);
                        if (!resolved) button.tooltip = "分支映射待确认";
                        choiceButtons.Add(button);
                    }
                }
            }

            if (diagnosticCount == (player?.Diagnostics.Count ?? 0)) return;
            diagnosticCount = player?.Diagnostics.Count ?? 0;
            diagnostics.SetValueWithoutNotify(player == null ? "" : string.Join("\n", player.Diagnostics.Select(item =>
                $"{item.Severity}  {item.Code}  {item.Message}{SourceLocation(item.Source)}")));
        }

        void Observe(StoryPlayer player)
        {
            if (player == observedPlayer) return;
            if (observedPlayer != null) observedPlayer.EventDispatched -= ShowTrackEvent;
            observedPlayer = player;
            lastEvents.Clear();
            tracks.text = "";
            diagnosticCount = -1;
            if (player == null) return;
            player.EventDispatched += ShowTrackEvent;
            if (player.CurrentEvent != null) ShowTrackEvent(player.CurrentEvent);
        }

        void ShowTrackEvent(StoryScheduledEvent scheduled)
        {
            lastEvents[scheduled.Track.TrackId] = scheduled;
            tracks.text = string.Join("\n", lastEvents.Values.Select(item =>
            {
                var performance = item.Event;
                string asset = performance.SourceAssetId ?? performance.RuntimeAssetId ?? performance.Operation;
                return $"{item.Track.TrackId}  ·  {performance.StartSeconds:F3} s  ·  {asset}{SourceLocation(performance.Source)}";
            }));
        }

        void RefreshRegistry()
        {
            registry = StoryAssetRegistry.LoadDefault();
            var entries = registry != null ? registry.Entries : Array.Empty<StoryAsset>();
            SetOptions(assetType, AnyType, entries.Select(item => item.Type));
            SetOptions(assetActor, AnyActor, entries.Select(item => item.CharacterId));
            SetOptions(assetStatus, AnyStatus, entries.Select(item => item.StatusId));
            FilterAssets();
        }

        void FilterAssets()
        {
            assetList.ClearSelection();
            visibleAssets.Clear();
            assetDetails.SetValueWithoutNotify("");
            if (registry == null) assetCount.text = "项目尚未生成 Asset Registry。";
            else
            {
                string search = assetSearch.value?.Trim();
                visibleAssets.AddRange(registry.Entries.Where(item =>
                    MatchesFilter(assetType.value, AnyType, item.Type) &&
                    MatchesFilter(assetActor.value, AnyActor, item.CharacterId) &&
                    MatchesFilter(assetStatus.value, AnyStatus, item.StatusId) &&
                    (string.IsNullOrEmpty(search) || Contains(item.SourceId, search) || Contains(item.AssetId, search) ||
                     Contains(item.RuntimePath, search) || Contains(item.SourceClipName, search))));
                assetCount.text = $"{visibleAssets.Count} / {registry.Entries.Count} 项";
            }
            assetList.Rebuild();
        }

        static void SetOptions(DropdownField field, string initial, IEnumerable<string> values)
        {
            string value = field.value;
            field.choices = new[] { initial }.Concat(values.Where(item => !string.IsNullOrEmpty(item))
                .Distinct().OrderBy(item => item, StringComparer.Ordinal)).ToList();
            field.SetValueWithoutNotify(field.choices.Contains(value) ? value : initial);
        }

        static bool MatchesFilter(string filter, string all, string value) => filter == all || filter == value;

        static bool Contains(string value, string search) =>
            value?.IndexOf(search, StringComparison.OrdinalIgnoreCase) >= 0;

        static string DisplayNode(StoryNode current) =>
            $"{current.Type}  ·  {current.NodeId}  ·  {current.BranchScope}{SourceLocation(current.Source)}\n" +
            $"{current.OriginalSpeakerName ?? current.SpeakerSlotId}  {current.Text}";

        static string SourceLocation(StorySourceReference source) =>
            source == null ? "" : $"  ·  {source.File}:{source.Line}";

        static string Describe(StoryAsset item)
        {
            return $"{item.Type}  ·  {item.StatusId}\n" +
                $"原作  {item.SourceId}\n运行时  {item.AssetId}  {item.RuntimeKind}  {item.RuntimeKey}\n" +
                $"角色  {item.CharacterId}  {string.Join(", ", item.OutfitIds)}\n" +
                $"路径  {item.RuntimePath ?? item.ResourcesPath}\nGUID  {item.Guid}\n" +
                $"来源  {item.SourceBundle}  {item.SourcePathId}  {item.SourceClipName}\n" +
                $"证据  {item.VerifiedBy}";
        }

        void OpenCharacterRelationships()
        {
            var graph = Path.GetFullPath(Path.Combine(Application.dataPath, "..", "..", "outputs",
                "人物关系网络图_20261126", "关系网络交互图.html"));
            if (File.Exists(graph)) EditorUtility.OpenWithDefaultApp(graph);
            else ShowNotification(new GUIContent("找不到工作区中的人物关系网络图。"));
        }
    }
}
