using System;
using System.Collections.Generic;
using Campus.Showcase;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.UI;
#if ENABLE_INPUT_SYSTEM
using UnityEngine.InputSystem.UI;
#endif

namespace Campus.Story
{
    sealed class StoryCaptionView : IDisposable
    {
        readonly ShowcaseStorySession session;
        readonly TMP_FontAsset font;
        readonly GameObject canvasObject;
        readonly GameObject events;
        readonly RectTransform safe;
        readonly RectTransform panel, nameplate, exitFullscreen;
        readonly CanvasGroup encounterFade;
        readonly RectTransform choices;
        readonly TextMeshProUGUI speaker, dialogue, status;
        readonly Material glass, historyGlass, nameGlass, controlGlass, toolbarGlass, selectionGlass;
        readonly Material historyPreviewGlass, historyControlGlass;
        readonly Image normalSpeed, fastSpeed, encounterPause;
        readonly RectTransform speedIndicator;
        readonly StoryHistoryPanel history;
        readonly Color controlInk, selectedInk, controlFill;
        readonly Func<string, string> characterForSlot;
        readonly Func<StoryPlayer> playerProvider;
        readonly Func<IReadOnlyList<StoryNode>> historyProvider;
        readonly Func<IReadOnlyList<StoryHistoryPanel.Conversation>> encounterHistory;
        readonly Func<string> encounterHistoryScope;
        readonly Action playbackToggle, playbackSkip, exitAction;
        readonly Action<float> playbackSpeed;
        readonly Func<bool> saveProgress;
        readonly string historyScope;
        bool fullscreen, resumeAfterHistory;
        bool encounterCaptionVisible;
        readonly Canvas canvas;
        Rect area;
        Vector2Int screenSize;
        StoryNode lastNode;
        StoryPlayerState lastState = StoryPlayerState.Idle;
        bool wasBuffering;
        float speedIndicatorIndex = 3, speedIndicatorTarget = 3, speedIndicatorVelocity, speedPress;
        bool speedHeld;

        public StoryCaptionView(ShowcaseStorySession session, TMP_FontAsset font, Camera camera, bool liquidGlass, bool dark,
            bool liquidControls, Func<string, string> characterForSlot = null, StoryGlassSettings glassSettings = null,
            Func<StoryPlayer> playerProvider = null, Func<IReadOnlyList<StoryNode>> historyProvider = null,
            Action playbackToggle = null, Action playbackSkip = null, Action<float> playbackSpeed = null,
            Func<bool> saveProgress = null, Action exitAction = null, string historyScope = null,
            Func<IReadOnlyList<StoryHistoryPanel.Conversation>> encounterHistory = null,
            Func<string> encounterHistoryScope = null)
        {
            this.session = session;
            this.font = font;
            this.characterForSlot = characterForSlot;
            this.playerProvider = playerProvider ?? (() => this.session?.Player);
            this.historyProvider = historyProvider ?? (() => this.session?.Player?.VisitedNodes);
            this.encounterHistory = encounterHistory;
            this.encounterHistoryScope = encounterHistoryScope;
            this.playbackToggle = playbackToggle;
            this.playbackSkip = playbackSkip ?? (() => this.session?.Player?.Skip());
            this.playbackSpeed = playbackSpeed ?? (speed => this.session?.SetPlaybackSpeed(speed));
            this.saveProgress = saveProgress ?? (() => this.session?.Player?.SaveProgress() == true);
            this.exitAction = exitAction ?? (() => this.session?.Exit());
            this.historyScope = historyScope;
            glassSettings ??= new StoryGlassSettings();
            controlInk = dark ? new Color32(245, 248, 252, 255) : new Color32(30, 39, 54, 255);
            selectedInk = liquidControls
                ? dark ? new Color32(226, 242, 255, 255) : new Color32(5, 38, 73, 255)
                : dark ? new Color32(223, 234, 255, 255) : new Color32(29, 57, 113, 255);
            controlFill = dark ? new Color32(30, 33, 40, 238) : new Color32(255, 255, 255, 235);
            canvasObject = new GameObject("Story UI", typeof(RectTransform), typeof(Canvas),
                typeof(UnityEngine.UI.CanvasScaler), typeof(UnityEngine.UI.GraphicRaycaster));
            canvas = canvasObject.GetComponent<Canvas>();
            canvas.renderMode = RenderMode.ScreenSpaceOverlay;
            canvas.sortingOrder = 45;
            DesignSystemMetrics.ConfigureCanvas(canvas);
            if (EventSystem.current == null)
            {
                events = new GameObject("Story Events", typeof(EventSystem));
#if ENABLE_INPUT_SYSTEM
                events.AddComponent<InputSystemUIInputModule>();
#else
                events.AddComponent<StandaloneInputModule>();
#endif
            }
            safe = Rect("Safe Area", canvas.transform);
            panel = Rect("Story Captions", safe);
            if (session == null)
            {
                encounterFade = panel.gameObject.AddComponent<CanvasGroup>();
                encounterFade.alpha = 0;
                encounterFade.interactable = encounterFade.blocksRaycasts = false;
                panel.gameObject.SetActive(false);
            }
            panel.anchorMin = new Vector2(0, 0);
            panel.anchorMax = new Vector2(1, 0);
            panel.pivot = new Vector2(.5f, 0);
            var stack = Stack(panel, 8);
            stack.childControlWidth = true;
            var fit = panel.gameObject.AddComponent<ContentSizeFitter>();
            fit.verticalFit = ContentSizeFitter.FitMode.PreferredSize;

            var nameRow = Rect("Speaker Row", panel);
            var nameLayout = nameRow.gameObject.AddComponent<HorizontalLayoutGroup>();
            nameLayout.childForceExpandWidth = false;
            nameLayout.childForceExpandHeight = false;
            nameLayout.childControlWidth = true;
            nameLayout.childControlHeight = true;
            nameplate = Rect("Speaker Nameplate", nameRow);
            var nameSize = nameplate.gameObject.AddComponent<LayoutElement>();
            nameSize.minHeight = 27;
            nameGlass = StoryCaptionGlass.CreateNameplate(liquidGlass, dark);
            Surface(nameplate, nameGlass, new Color32(231, 236, 248, 255), 13);
            var namePadding = nameplate.gameObject.AddComponent<HorizontalLayoutGroup>();
            namePadding.padding = new RectOffset(11, 13, 3, 3);
            namePadding.childControlWidth = true;
            namePadding.childControlHeight = true;
            namePadding.childForceExpandWidth = false;
            namePadding.childAlignment = TextAnchor.MiddleLeft;
            speaker = Label("Speaker", nameplate, DesignTextRole.Muted);
            speaker.textWrappingMode = TextWrappingModes.NoWrap;
            speaker.overflowMode = TextOverflowModes.Ellipsis;
            speaker.fontStyle = FontStyles.Bold;
            speaker.GetComponent<DesignTextBinding>().SetColorOverride(new Color32(23, 31, 48, 255));
            nameRow.gameObject.SetActive(false);

            var card = Rect("Dialogue Card", panel);
            glass = StoryCaptionGlass.CreateDialogue(liquidGlass, dark);
            StoryCaptionGlass.ApplySurfaceSettings(glass, glassSettings);
            Surface(card, glass, controlFill, StoryCaptionGlass.DialogueCorner);
            if (glass != null) StoryCaptionGlass.SetCamera(camera, glassSettings.blur);
            var cardLayout = Stack(card, 9);
            cardLayout.padding = liquidGlass ? new RectOffset(24, 24, 15, 16) : new RectOffset(17, 17, 13, 14);
            cardLayout.childControlWidth = true;
            dialogue = Label("Dialogue", card, DesignTextRole.Body);
            dialogue.textWrappingMode = TextWrappingModes.Normal;
            dialogue.alignment = TextAlignmentOptions.TopLeft;
            dialogue.lineSpacing = 6;
            dialogue.GetComponent<DesignTextBinding>().SetColorOverride(controlInk);
            dialogue.gameObject.AddComponent<LayoutElement>().minHeight = 24;
            status = Label("Status", card, DesignTextRole.Muted);
            status.GetComponent<DesignTextBinding>().SetColorOverride(
                dark ? new Color32(209, 221, 240, 255) : new Color32(63, 79, 105, 255));
            status.gameObject.SetActive(false);

            choices = Rect("Choices", panel);
            Stack(choices, 6).childControlWidth = true;
            choices.gameObject.SetActive(false);
            var actions = Rect("Controls", panel);
            toolbarGlass = StoryCaptionGlass.CreateToolbar(liquidControls, dark);
            StoryCaptionGlass.ApplySurfaceSettings(toolbarGlass, glassSettings);
            Surface(actions, toolbarGlass, controlFill, 17);
            var buttons = actions.gameObject.AddComponent<HorizontalLayoutGroup>();
            buttons.padding = new RectOffset(4, 4, 4, 4);
            buttons.spacing = liquidControls ? 0 : 3;
            buttons.childControlWidth = true;
            buttons.childControlHeight = true;
            buttons.childForceExpandWidth = true;
            controlGlass = StoryCaptionGlass.CreateControl(liquidControls, dark, selected: false);
            StoryCaptionGlass.ApplySurfaceSettings(controlGlass, glassSettings);
            selectionGlass = StoryCaptionGlass.CreateSelection(dark, liquidControls);
            if (liquidControls && selectionGlass != null)
            {
                var track = Rect("Speed Indicator Track", actions);
                track.gameObject.AddComponent<LayoutElement>().ignoreLayout = true;
                track.anchorMin = Vector2.zero;
                track.anchorMax = Vector2.one;
                track.offsetMin = new Vector2(4, 4);
                track.offsetMax = new Vector2(-4, -4);
                speedIndicator = Rect("Speed Indicator", track);
                Surface(speedIndicator, selectionGlass, Color.clear, 28);
                PositionSpeedIndicator();
            }
            Control(actions, "全屏", StoryControlIcon.Kind.Fullscreen, () => SetFullscreen(true));
            Control(actions, "跳过", StoryControlIcon.Kind.Skip, () => playbackSkip?.Invoke());
            if (encounterHistory != null && Application.platform == RuntimePlatform.Android)
                encounterPause = Control(actions, "暂停", StoryControlIcon.Kind.Pause, playbackToggle);
            else Control(actions, "历史记录", StoryControlIcon.Kind.History, OpenHistory);
            normalSpeed = Control(actions, "1×", StoryControlIcon.Kind.Play, () => SetSpeed(1));
            fastSpeed = Control(actions, "快进 3×", StoryControlIcon.Kind.Fast, () => SetSpeed(3));
            if (speedIndicator != null)
            {
                BindSpeedPress(normalSpeed, 3);
                BindSpeedPress(fastSpeed, 4);
            }
            RefreshSpeed();

            exitFullscreen = Control(safe, "退出全屏", StoryControlIcon.Kind.Restore, () => SetFullscreen(false),
                standalone: true).transform.parent.GetComponent<RectTransform>();
            exitFullscreen.anchorMin = exitFullscreen.anchorMax = Vector2.zero;
            exitFullscreen.pivot = Vector2.zero;
            exitFullscreen.anchoredPosition = new Vector2(16, DesignSystemMetrics.BottomPadding);
            exitFullscreen.sizeDelta = new Vector2(86, 52);
            exitFullscreen.gameObject.SetActive(false);
            historyGlass = StoryCaptionGlass.CreateHistorySurface(liquidGlass, preview: false, glassSettings);
            historyPreviewGlass = StoryCaptionGlass.CreateHistorySurface(liquidGlass, preview: true, glassSettings);
            historyControlGlass = StoryCaptionGlass.CreateHistoryControl(liquidControls);
            history = new StoryHistoryPanel(safe, font, historyGlass, historyControlGlass, dark, historyPreviewGlass,
                CloseHistory, ToggleFromHistory, session == null ? null : SaveFromHistory, exitAction);
            FitSafeArea();
        }

        public void ShowNode(StoryNode node)
        {
            if (node.Type is not ("dialogue" or "narration" or "choice")) return;
            if (session == null)
                ShowEncounterCaption();
            speaker.text = node.HasOffstageSpeaker() ? "制作人" : node.OriginalSpeakerName ?? "";
            bool named = !string.IsNullOrWhiteSpace(speaker.text);
            nameplate.parent.gameObject.SetActive(named);
            if (named)
            {
                string characterId = characterForSlot?.Invoke(node.SpeakerSlotId);
                if (characterId == null && session != null && session.TryGetActor(node.SpeakerSlotId, out var actor))
                    characterId = actor.CharacterId;
                var accent = StorySpeakerColors.Get(characterId ?? node.SpeakerSlotId, node.OriginalSpeakerName);
                StoryCaptionGlass.SetNameplateAccent(nameGlass, accent);
            }
            dialogue.text = node.Text ?? "";
        }

        internal void ShowEncounterReplyStatus(string message)
        {
            if (string.IsNullOrWhiteSpace(message)) return;
            nameplate.parent.gameObject.SetActive(false);
            SetStatus("");
            dialogue.text = message;
            ShowEncounterCaption();
        }

        void ShowEncounterCaption()
        {
            if (Screen.safeArea != area || Screen.width != screenSize.x || Screen.height != screenSize.y)
                FitSafeArea();
            encounterCaptionVisible = true;
            if (!fullscreen && !history.IsOpen) panel.gameObject.SetActive(true);
        }

        public void HideEncounterCaption()
        {
            encounterCaptionVisible = false;
            if (fullscreen) SetFullscreen(false);
            if (encounterFade != null)
                encounterFade.interactable = encounterFade.blocksRaycasts = false;
        }

        public void Refresh(StoryPlayer player)
        {
            TickVisuals();
            if (lastState == player.State && lastNode == player.CurrentNode && wasBuffering == player.Buffering) return;
            lastState = player.State;
            if (encounterPause != null) {
                bool paused = lastState == StoryPlayerState.Paused;
                var toolbarButton = encounterPause.transform.parent;
                var glyph = toolbarButton.GetComponentInChildren<StoryControlIcon>();
                glyph.Shape = paused ? StoryControlIcon.Kind.Play : StoryControlIcon.Kind.Pause;
                glyph.SetVerticesDirty();
                toolbarButton.GetComponentInChildren<TextMeshProUGUI>().text = paused ? "继续" : "暂停";
            }
            lastNode = player.CurrentNode;
            wasBuffering = player.Buffering;
            if (fullscreen && player.State is (StoryPlayerState.WaitingForChoice or StoryPlayerState.Completed or StoryPlayerState.Failed))
                SetFullscreen(false);
            string message = session?.ProgressNotice ?? (player.State switch
            {
                StoryPlayerState.Completed => "剧情结束",
                StoryPlayerState.WaitingForChoice => "请选择",
                StoryPlayerState.Failed => "剧情无法继续",
                StoryPlayerState.Paused => "已暂停",
                StoryPlayerState.Playing when player.Buffering => "正在缓冲后续剧情…",
                _ => ""
            });
            if (player.State == StoryPlayerState.Playing && player.Diagnostics.Count > 0)
            {
                var evidence = player.Diagnostics[player.Diagnostics.Count - 1];
                if (evidence.Code == "event_skipped" && (evidence.Source?.RawCommand?.StartsWith("[voice ") ?? false))
                    message = "此段原声尚未验证";
            }
            SetStatus(message);
            foreach (Transform child in choices) UnityEngine.Object.Destroy(child.gameObject);
            bool waiting = player.State == StoryPlayerState.WaitingForChoice;
            choices.gameObject.SetActive(waiting);
            if (waiting)
                foreach (var option in player.CurrentChoices)
                {
                    var label = Button(choices, option.Text, () => player.Choose(option.ChoiceId));
                    label.transform.parent.GetComponent<UnityEngine.UI.Button>().interactable = player.CanChoose(option.ChoiceId);
                }
        }

        internal void TickVisuals()
        {
            if (Screen.safeArea != area || Screen.width != screenSize.x || Screen.height != screenSize.y) FitSafeArea();
            if (encounterFade != null && panel.gameObject.activeSelf)
            {
                float target = encounterCaptionVisible ? 1 : 0;
                encounterFade.alpha = Mathf.MoveTowards(encounterFade.alpha, target, 6 * Time.unscaledDeltaTime);
                encounterFade.interactable = encounterFade.blocksRaycasts = encounterCaptionVisible && encounterFade.alpha > .5f;
                if (target == 0 && encounterFade.alpha == 0) panel.gameObject.SetActive(false);
            }
            history?.Advance();
            UpdateSpeedIndicator();
        }

        void SetStatus(string message)
        {
            status.text = message;
            status.gameObject.SetActive(!string.IsNullOrEmpty(message));
        }

        void SetFullscreen(bool value)
        {
            fullscreen = value;
            panel.gameObject.SetActive(!value && (session != null || encounterCaptionVisible));
            exitFullscreen.gameObject.SetActive(value);
        }

        void SetSpeed(float speed)
        {
            playbackSpeed?.Invoke(speed);
            RefreshSpeed();
        }

        void RefreshSpeed()
        {
            bool fast = (playerProvider?.Invoke()?.PlaybackSpeed ?? 1) > 1;
            speedIndicatorTarget = fast ? 4 : 3;
            StyleControl(normalSpeed, !fast);
            StyleControl(fastSpeed, fast);
        }

        void StyleControl(Image image, bool selected)
        {
            image.enabled = selected && speedIndicator == null;
            image.color = !selected ? Color.clear : selectionGlass != null ? Color.white : new Color(.4f, .55f, .90f, .24f);
            SetControlInk(image.transform.parent, selected ? selectedInk : controlInk);
        }

        void BindSpeedPress(Image image, int index)
        {
            var events = image.transform.parent.gameObject.AddComponent<EventTrigger>();
            var down = new EventTrigger.Entry { eventID = EventTriggerType.PointerDown };
            down.callback.AddListener(data =>
            {
                if (data is PointerEventData { button: PointerEventData.InputButton.Left })
                    speedHeld = speedIndicatorTarget == index;
            });
            var up = new EventTrigger.Entry { eventID = EventTriggerType.PointerUp };
            up.callback.AddListener(_ => speedHeld = false);
            events.triggers.Add(down);
            events.triggers.Add(up);
        }

        void UpdateSpeedIndicator()
        {
            if (speedIndicator == null) return;
            float frameTime = Time.unscaledDeltaTime;
            if (!Mathf.Approximately(speedIndicatorIndex, speedIndicatorTarget))
            {
                speedIndicatorIndex = Mathf.SmoothDamp(speedIndicatorIndex, speedIndicatorTarget,
                    ref speedIndicatorVelocity, .10f, Mathf.Infinity, frameTime);
                if (Mathf.Abs(speedIndicatorIndex - speedIndicatorTarget) < .002f)
                {
                    speedIndicatorIndex = speedIndicatorTarget;
                    speedIndicatorVelocity = 0;
                }
                PositionSpeedIndicator();
            }
            float press = Mathf.MoveTowards(speedPress, speedHeld ? 1 : 0, frameTime * 10);
            if (press == speedPress) return;
            speedPress = press;
            StoryCaptionGlass.SetSelectionPress(selectionGlass, press);
        }

        void PositionSpeedIndicator()
        {
            const float controlCount = 5;
            speedIndicator.anchorMin = new Vector2(speedIndicatorIndex / controlCount, 0);
            speedIndicator.anchorMax = new Vector2((speedIndicatorIndex + 1) / controlCount, 1);
            speedIndicator.offsetMin = new Vector2(1, 0);
            speedIndicator.offsetMax = new Vector2(-1, 0);
        }

        static void SetControlInk(Transform control, Color ink)
        {
            control.GetComponentInChildren<StoryControlIcon>().color = ink;
            control.GetComponentInChildren<DesignTextBinding>().SetColorOverride(ink);
        }

        void OpenHistory()
        {
            var player = playerProvider?.Invoke();
            var nodes = historyProvider?.Invoke();
            var turns = encounterHistory?.Invoke();
            if (player == null && (nodes == null || nodes.Count == 0) && (turns == null || turns.Count == 0)) return;
            resumeAfterHistory = player != null && player.State == StoryPlayerState.Playing && player.Pause();
            panel.gameObject.SetActive(false);
            var state = player?.State ?? StoryPlayerState.Stopped;
            var scope = historyScope ?? (player?.Script == null ? "current" : player.Script.ScriptId + "." + player.ScriptRevision);
            if (turns != null) history.Show(turns, state, encounterHistoryScope?.Invoke() ?? scope, player != null);
            else history.Show(nodes ?? player.VisitedNodes, state, scope, player != null);
        }

        void CloseHistory()
        {
            history.Hide();
            panel.gameObject.SetActive(session != null || encounterCaptionVisible);
            if (resumeAfterHistory && Application.isFocused) playerProvider?.Invoke()?.Resume();
            resumeAfterHistory = false;
        }

        void ToggleFromHistory()
        {
            history.Hide();
            panel.gameObject.SetActive(session != null || encounterCaptionVisible);
            resumeAfterHistory = false;
            if (playbackToggle != null) playbackToggle();
            else Toggle();
        }

        void SaveFromHistory()
        {
            if (saveProgress?.Invoke() == true) history.SetStatus("进度已保存");
        }

        void Toggle()
        {
            switch (playerProvider?.Invoke()?.State)
            {
                case StoryPlayerState.Playing: playerProvider().Pause(); break;
                case StoryPlayerState.Paused: playerProvider().Resume(); break;
                default: playerProvider()?.Play(); break;
            }
        }

        void FitSafeArea()
        {
            area = Screen.safeArea;
            screenSize = new Vector2Int(Screen.width, Screen.height);
            DesignSystemMetrics.ConfigureCanvas(canvas);
            StoryCaptionGlass.SetDisplayScale(screenSize.x / DesignSystemMetrics.LogicalWidth);
            DesignSystemMetrics.ApplySafeArea(safe);
            float logicalSafeWidth = area.width * DesignSystemMetrics.LogicalWidth / Mathf.Max(1, screenSize.x);
            float inset = Mathf.Max(16, (logicalSafeWidth - 660) * .5f);
            float bottom = DesignSystemMetrics.BottomPadding;
            panel.offsetMin = new Vector2(inset, bottom);
            panel.offsetMax = new Vector2(-inset, bottom);
        }

        static VerticalLayoutGroup Stack(RectTransform rect, float spacing)
        {
            var stack = rect.gameObject.AddComponent<VerticalLayoutGroup>();
            stack.spacing = spacing;
            stack.childControlHeight = true;
            stack.childForceExpandHeight = false;
            return stack;
        }

        Image Control(Transform parent, string text, StoryControlIcon.Kind kind, Action invoked, bool standalone = false)
        {
            bool glassToolbar = speedIndicator != null && !standalone;
            var rect = Rect(text, parent);
            var size = rect.gameObject.AddComponent<LayoutElement>();
            size.minHeight = DesignSystemMetrics.TouchSize;
            size.minWidth = DesignSystemMetrics.TouchSize;
            if (glassToolbar) size.preferredHeight = 56;
            size.flexibleWidth = 1;
            var hitArea = rect.gameObject.AddComponent<Image>();
            hitArea.color = Color.clear;
            var background = Rect("Button Surface", rect);
            background.anchorMin = Vector2.zero;
            background.anchorMax = Vector2.one;
            background.offsetMin = background.offsetMax = Vector2.zero;
            var material = standalone ? controlGlass : selectionGlass;
            var image = background.gameObject.AddComponent<Image>();
            image.material = material;
            image.color = material != null ? Color.white : controlFill;
            image.raycastTarget = false;
            image.enabled = standalone;
            if (standalone && material == null)
            {
                image.enabled = false;
                Surface(background, null, controlFill, 16);
            }
            var button = rect.gameObject.AddComponent<UnityEngine.UI.Button>();
            button.onClick.AddListener(() => invoked());

            var glyph = Rect("Icon", rect);
            glyph.anchorMin = glyph.anchorMax = new Vector2(.5f, .5f);
            glyph.anchoredPosition = new Vector2(0, 8);
            glyph.sizeDelta = glassToolbar ? new Vector2(20, 20) : new Vector2(22, 21);
            var icon = glyph.gameObject.AddComponent<StoryControlIcon>();
            icon.Shape = kind;
            icon.raycastTarget = false;
            var label = Label("Label", rect, DesignTextRole.Muted);
            label.text = kind switch
            {
                StoryControlIcon.Kind.Fast => "3× 快进",
                StoryControlIcon.Kind.Play => "1× 速度",
                _ => text
            };
            label.alignment = TextAlignmentOptions.Center;
            label.textWrappingMode = TextWrappingModes.NoWrap;
            label.overflowMode = TextOverflowModes.Overflow;
            label.rectTransform.anchorMin = new Vector2(0, .5f);
            label.rectTransform.anchorMax = new Vector2(1, .5f);
            label.rectTransform.offsetMin = new Vector2(1, glassToolbar ? -18 : -20);
            label.rectTransform.offsetMax = new Vector2(-1, glassToolbar ? -5 : -4);
            button.targetGraphic = label;
            var colors = button.colors;
            colors.pressedColor = new Color(1f, 1f, 1f, .52f);
            button.colors = colors;
            SetControlInk(rect, controlInk);
            return image;
        }

        TextMeshProUGUI Button(Transform parent, string text, Action invoked)
        {
            var rect = Rect(text, parent);
            var element = rect.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            element.minHeight = 48;
            element.flexibleWidth = 1;
            var button = StoryCaptionGlass.AddButton(rect, controlGlass, controlFill);
            button.onClick.AddListener(() => invoked());
            var caption = Label("Label", rect, DesignTextRole.Label);
            caption.text = text;
            caption.alignment = TextAlignmentOptions.Center;
            caption.rectTransform.anchorMin = Vector2.zero;
            caption.rectTransform.anchorMax = Vector2.one;
            caption.rectTransform.offsetMin = new Vector2(4, 0);
            caption.rectTransform.offsetMax = new Vector2(-4, 0);
            caption.GetComponent<DesignTextBinding>().SetColorOverride(controlInk);
            DesignSystemMetrics.EnsureTouchTarget(button);
            return caption;
        }

        TextMeshProUGUI Label(string name, Transform parent, DesignTextRole role)
        {
            var rect = Rect(name, parent);
            var label = rect.gameObject.AddComponent<TextMeshProUGUI>();
            if (font != null) label.font = font;
            label.alignment = TextAlignmentOptions.MidlineLeft;
            label.raycastTarget = false;
            label.richText = false;
            DesignSystemTheme.BindText(label, role);
            return label;
        }

        static RectTransform Rect(string name, Transform parent)
        {
            var rect = (RectTransform)new GameObject(name, typeof(RectTransform)).transform;
            rect.SetParent(parent, false);
            return rect;
        }

        static void Surface(RectTransform rect, Material material, Color fallback, float radius)
        {
            if (material != null)
            {
                var image = rect.gameObject.AddComponent<Image>();
                image.material = material;
                image.raycastTarget = false;
                return;
            }
            var surface = DesignSurfaceBinding.CreateSurface(rect);
            surface.raycastTarget = false;
            surface.SetAppearance(fallback, Color.clear, radius, Color.clear, Color.clear, false, false);
        }

        public void Dispose()
        {
            if (glass != null)
            {
                StoryCaptionGlass.SetCamera(null);
                UnityEngine.Object.Destroy(glass);
            }
            if (historyGlass != null) UnityEngine.Object.Destroy(historyGlass);
            if (historyPreviewGlass != null) UnityEngine.Object.Destroy(historyPreviewGlass);
            if (historyControlGlass != null) UnityEngine.Object.Destroy(historyControlGlass);
            if (controlGlass != null) UnityEngine.Object.Destroy(controlGlass);
            if (toolbarGlass != null) UnityEngine.Object.Destroy(toolbarGlass);
            if (selectionGlass != null) UnityEngine.Object.Destroy(selectionGlass);
            if (nameGlass != null) UnityEngine.Object.Destroy(nameGlass);
            UnityEngine.Object.Destroy(canvasObject);
            if (events != null) UnityEngine.Object.Destroy(events);
        }
    }
}
