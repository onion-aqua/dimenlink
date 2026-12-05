using System;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.UI;

namespace Campus.Story
{
    sealed class StoryHistoryPanel
    {
        const float TickPitch = 18;
        const float PreviewWidth = 248;
        const float PreviewHeight = 126;
        static readonly Color Ink = new Color32(238, 241, 247, 255);
        static readonly Color MutedInk = new Color32(157, 169, 189, 255);
        static readonly Color ButtonFill = new Color32(34, 40, 50, 244);
        static readonly Color TickIdle = new Color32(93, 102, 118, 255);
        static readonly Color TickFocused = new Color32(247, 250, 255, 255);
        static readonly Color Rim = new Color32(218, 229, 247, 28);

        internal sealed class Conversation
        {
            public readonly string Id, Question;
            public readonly List<StoryNode> Replies = new();

            public Conversation(string id, string question)
            {
                Id = id;
                Question = question ?? "";
            }
        }

        sealed class Entry
        {
            public Conversation Conversation;
            public RectTransform Rect;
        }

        sealed class Tick
        {
            public RectTransform Marker;
            public Image Image;
            public float Width = 10;
            public float WidthVelocity;
            public float Brightness;
            public float BrightnessVelocity;
        }

        readonly RectTransform overlay, sheet, main, content, axisContent, bodyViewport, detail;
        readonly UnityEngine.UI.ScrollRect axisScroll, bodyScroll;
        readonly CanvasGroup previewGroup;
        readonly TMP_FontAsset font;
        readonly Material controlGlass;
        readonly TextMeshProUGUI playback, status, detailTitle, detailSummary, favoriteLabel;
        readonly UnityEngine.UI.Button favoriteButton;
        readonly List<Entry> entries = new();
        readonly List<Tick> ticks = new();
        readonly Vector3[] worldCorners = new Vector3[4];
        int focused = -1, hovered = -1, preview = -1;
        float pointerTick = -1;
        float previewVelocity;
        float targetBodyPosition = 1, bodyVelocity;
        float targetAxisPosition = 1, axisVelocity;
        float appliedBodyPosition = float.NaN, appliedAxisPosition = float.NaN;
        float hidePreviewAt = float.PositiveInfinity;
        float sheetWidth;
        bool applyingScroll, pinnedPreview, detailHover;
        string favoriteScope = "current";

        public bool IsOpen => overlay.gameObject.activeSelf;

        public StoryHistoryPanel(RectTransform safeArea, TMP_FontAsset font, Material glass, Material controlGlass,
            bool dark, Material previewGlass,
            Action close, Action togglePlayback, Action save, Action exit)
        {
            this.font = font;
            this.controlGlass = controlGlass;
            overlay = CreateRect("Story History", safeArea);
            Stretch(overlay);
            var shade = overlay.gameObject.AddComponent<UnityEngine.UI.Image>();
            shade.color = new Color(0, 0, 0, dark ? .56f : .48f);

            sheet = CreateRect("History Sheet", overlay);
            sheet.anchorMin = new Vector2(.5f, 0);
            sheet.anchorMax = new Vector2(.5f, 1);
            sheet.offsetMin = new Vector2(0, DesignSystemMetrics.BottomPadding + 8);
            float topInset = Application.platform == RuntimePlatform.Android ? 90 : 12;
            sheet.offsetMax = new Vector2(0, -topInset);
            Surface(sheet, glass, new Color32(20, 24, 31, 250), 32, false);

            var layout = Column(sheet, 10);
            layout.padding = new RectOffset(16, 16, 12, 12);

            var header = CreateRect("History Header", sheet);
            Row(header, false);
            var title = Label(header, "历史记录", DesignTextRole.Heading, Ink);
            title.gameObject.AddComponent<UnityEngine.UI.LayoutElement>().flexibleWidth = 1;
            Button(header, "关闭", close, 72);

            main = CreateRect("History Main", sheet);
            main.gameObject.AddComponent<UnityEngine.UI.LayoutElement>().flexibleHeight = 1;
            var mainLayout = main.gameObject.AddComponent<UnityEngine.UI.HorizontalLayoutGroup>();
            mainLayout.spacing = 8;
            mainLayout.childControlWidth = true;
            mainLayout.childControlHeight = true;
            mainLayout.childForceExpandWidth = false;
            mainLayout.childForceExpandHeight = true;

            var axis = CreateRect("History Axis", main);
            var axisSize = axis.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            axisSize.preferredWidth = DesignSystemMetrics.TouchSize;
            axisSize.minWidth = DesignSystemMetrics.TouchSize;
            axisScroll = axis.gameObject.AddComponent<UnityEngine.UI.ScrollRect>();
            axisScroll.horizontal = false;
            axisScroll.vertical = true;
            axisScroll.movementType = UnityEngine.UI.ScrollRect.MovementType.Clamped;
            axisScroll.scrollSensitivity = 34;
            var axisViewport = CreateRect("Axis Viewport", axis);
            Stretch(axisViewport);
            axisViewport.gameObject.AddComponent<RectMask2D>();
            axisViewport.gameObject.AddComponent<Image>().color = Color.clear;
            axisViewport.gameObject.AddComponent<StoryHistoryRailInput>().Bind(
                UpdatePointer, LeaveRail, SelectTick);
            axisContent = CreateRect("Axis Content", axisViewport);
            axisContent.anchorMin = new Vector2(0, 1);
            axisContent.anchorMax = new Vector2(1, 1);
            axisContent.pivot = new Vector2(.5f, 1);
            axisContent.sizeDelta = Vector2.zero;
            var axisColumn = Column(axisContent, 0);
            axisColumn.childForceExpandHeight = false;
            axisContent.gameObject.AddComponent<UnityEngine.UI.ContentSizeFitter>().verticalFit =
                UnityEngine.UI.ContentSizeFitter.FitMode.PreferredSize;
            axisScroll.viewport = axisViewport;
            axisScroll.content = axisContent;
            axisScroll.onValueChanged.AddListener(position =>
            {
                if (applyingScroll || Mathf.Approximately(position.y, appliedAxisPosition)) return;
                targetAxisPosition = position.y;
                axisVelocity = 0;
                LeaveRail();
            });

            var bodyArea = CreateRect("History Body Area", main);
            var bodySize = bodyArea.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            bodySize.flexibleWidth = 1;
            bodyScroll = bodyArea.gameObject.AddComponent<UnityEngine.UI.ScrollRect>();
            bodyScroll.horizontal = false;
            bodyScroll.vertical = true;
            bodyScroll.movementType = UnityEngine.UI.ScrollRect.MovementType.Clamped;
            bodyScroll.scrollSensitivity = 30;
            bodyViewport = CreateRect("Body Viewport", bodyArea);
            Stretch(bodyViewport);
            bodyViewport.gameObject.AddComponent<RectMask2D>();
            bodyViewport.gameObject.AddComponent<Image>().color = Color.clear;
            content = CreateRect("History Entries", bodyViewport);
            content.anchorMin = new Vector2(0, 1);
            content.anchorMax = Vector2.one;
            content.pivot = new Vector2(.5f, 1);
            content.sizeDelta = Vector2.zero;
            var bodyColumn = Column(content, 20);
            bodyColumn.padding = new RectOffset(0, 8, 3, 10);
            bodyColumn.childForceExpandHeight = false;
            content.gameObject.AddComponent<UnityEngine.UI.ContentSizeFitter>().verticalFit =
                UnityEngine.UI.ContentSizeFitter.FitMode.PreferredSize;
            bodyScroll.viewport = bodyViewport;
            bodyScroll.content = content;
            bodyScroll.onValueChanged.AddListener(position =>
            {
                if (applyingScroll || Mathf.Approximately(position.y, appliedBodyPosition)) return;
                targetBodyPosition = position.y;
                bodyVelocity = 0;
                if (hovered < 0 && !detailHover) HidePreview();
                UpdateFocusFromBody();
            });

            detail = CreateRect("History Detail Card", main);
            detail.anchorMin = detail.anchorMax = new Vector2(0, 1);
            detail.pivot = new Vector2(0, 1);
            detail.sizeDelta = new Vector2(PreviewWidth, PreviewHeight);
            detail.gameObject.AddComponent<UnityEngine.UI.LayoutElement>().ignoreLayout = true;
            var shadow = CreateRect("Preview Shadow", detail);
            Stretch(shadow);
            shadow.offsetMin = new Vector2(1, -5);
            shadow.offsetMax = new Vector2(-1, -5);
            shadow.gameObject.AddComponent<LayoutElement>().ignoreLayout = true;
            DesignSurfaceBinding.CreateSurface(shadow).SetAppearance(new Color(0, 0, 0, .28f), Color.clear,
                26, Color.clear, Color.clear, false, false);
            Surface(detail, previewGlass, new Color32(35, 41, 52, 250), 26, true);
            shadow.SetAsFirstSibling();
            previewGroup = detail.gameObject.AddComponent<CanvasGroup>();
            detail.gameObject.AddComponent<StoryHistoryHoverInput>().Bind(active =>
            {
                detailHover = active;
                if (active) hidePreviewAt = float.PositiveInfinity;
                else SchedulePreviewHide();
            });
            var detailLayout = Column(detail, 4);
            detailLayout.padding = new RectOffset(14, 9, 8, 11);
            var detailHeader = CreateRect("Detail Header", detail);
            Row(detailHeader, false);
            detailTitle = Label(detailHeader, "", DesignTextRole.Label, Ink);
            detailTitle.textWrappingMode = TextWrappingModes.NoWrap;
            detailTitle.overflowMode = TextOverflowModes.Ellipsis;
            var titleSize = detailTitle.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            titleSize.preferredWidth = 0;
            titleSize.flexibleWidth = 1;
            favoriteButton = CreateFavoriteButton(detailHeader);
            favoriteLabel = favoriteButton.GetComponentInChildren<TextMeshProUGUI>();
            detailSummary = Label(detail, "", DesignTextRole.Muted, Ink);
            detailSummary.overflowMode = TextOverflowModes.Ellipsis;
            detailSummary.alignment = TextAlignmentOptions.TopLeft;
            detailSummary.gameObject.AddComponent<LayoutElement>().preferredHeight =
                detailSummary.font != null && detailSummary.font.faceInfo.pointSize > 0
                    ? 3 * detailSummary.fontSize * detailSummary.font.faceInfo.lineHeight /
                        detailSummary.font.faceInfo.pointSize + 1
                    : 48;
            detail.gameObject.SetActive(false);

            status = Label(sheet, "", DesignTextRole.Muted, MutedInk);
            var actions = CreateRect("History Controls", sheet);
            Row(actions, true);
            playback = Button(actions, "继续播放", togglePlayback, 104);
            if (save != null) Button(actions, "保存进度", save, 104);
            Button(actions, save != null ? "退出剧情" : "结束搭话", exit, 104);
            Hide();
        }

        UnityEngine.UI.Button CreateFavoriteButton(RectTransform parent)
        {
            var rect = CreateRect("Favorite", parent);
            var size = rect.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            size.minHeight = DesignSystemMetrics.TouchSize;
            size.minWidth = DesignSystemMetrics.TouchSize;
            size.preferredWidth = DesignSystemMetrics.TouchSize;
            var button = StoryCaptionGlass.AddButton(rect, controlGlass, ButtonFill);
            var label = Label(rect, "☆", DesignTextRole.Label, Ink);
            Stretch(label.rectTransform);
            label.alignment = TextAlignmentOptions.Center;
            label.fontSize *= 1.2f;
            button.targetGraphic = label;
            button.onClick.AddListener(ToggleFavorite);
            return button;
        }

        public void Show(IReadOnlyList<StoryNode> nodes, StoryPlayerState state, string scope = null,
            bool playbackEnabled = true)
        {
            var conversations = new List<Conversation>(nodes.Count);
            foreach (var node in nodes)
            {
                if (node == null || string.IsNullOrWhiteSpace(node.Text)) continue;
                var line = new Conversation(node.NodeId, "");
                line.Replies.Add(node);
                conversations.Add(line);
            }
            Show(conversations, state, scope, playbackEnabled);
        }

        public void Show(IReadOnlyList<Conversation> conversations, StoryPlayerState state, string scope,
            bool playbackEnabled)
        {
            favoriteScope = string.IsNullOrWhiteSpace(scope) ? "current" : scope;
            ClearEntries();
            foreach (var conversation in conversations)
            {
                if (conversation.Replies.Count == 0 && string.IsNullOrWhiteSpace(conversation.Question)) continue;
                var entry = new Entry { Conversation = conversation, Rect = CreateRect("History Entry", content) };
                var background = entry.Rect.gameObject.AddComponent<UnityEngine.UI.Image>();
                background.color = Color.clear;
                var button = entry.Rect.gameObject.AddComponent<UnityEngine.UI.Button>();
                button.transition = Selectable.Transition.None;
                var column = Column(entry.Rect, 4);
                column.padding = new RectOffset(0, 0, 0, 11);
                if (!string.IsNullOrWhiteSpace(conversation.Question))
                {
                    Label(entry.Rect, "制作人", DesignTextRole.Label, MutedInk);
                    Label(entry.Rect, conversation.Question, DesignTextRole.Body, Ink);
                }
                string lastSpeaker = null;
                foreach (var reply in conversation.Replies)
                {
                    string speaker = Speaker(reply);
                    if (!string.IsNullOrWhiteSpace(speaker) && speaker != lastSpeaker)
                        Label(entry.Rect, speaker, DesignTextRole.Label, MutedInk);
                    Label(entry.Rect, reply.Text, DesignTextRole.Body, Ink);
                    lastSpeaker = speaker;
                }
                int target = entries.Count;
                button.onClick.AddListener(() => { HidePreview(); Focus(target, true); });
                entries.Add(entry);
                ticks.Add(CreateTick());
            }

            if (entries.Count == 0)
                Label(content, "暂无对白记录", DesignTextRole.Body, MutedInk);

            playback.text = state switch
            {
                StoryPlayerState.Paused => "继续播放",
                StoryPlayerState.Completed => "重播",
                _ => "播放"
            };
            var playbackButton = playback.GetComponentInParent<UnityEngine.UI.Button>(true);
            playbackButton.interactable = playbackEnabled && (state is StoryPlayerState.Paused or StoryPlayerState.Ready or
                StoryPlayerState.Stopped or StoryPlayerState.Completed);
            playbackButton.gameObject.SetActive(playbackEnabled);
            SetStatus("");
            overlay.SetAsLastSibling();
            overlay.gameObject.SetActive(true);
            FitSheet();
            Canvas.ForceUpdateCanvases();
            focused = entries.Count == 0 ? -1 : entries.Count - 1;
            Focus(focused, true);
            if (focused >= 0)
                targetAxisPosition = NormalizedPosition(axisScroll.viewport, axisContent,
                    (RectTransform)ticks[focused].Marker.parent);
            bodyScroll.StopMovement();
            axisScroll.StopMovement();
            applyingScroll = true;
            bodyScroll.verticalNormalizedPosition = targetBodyPosition;
            axisScroll.verticalNormalizedPosition = targetAxisPosition;
            applyingScroll = false;
        }

        public void Hide()
        {
            HidePreview(immediate: true);
            overlay.gameObject.SetActive(false);
        }

        public void SetStatus(string message)
        {
            status.text = message;
            status.gameObject.SetActive(!string.IsNullOrEmpty(message));
        }

        void ClearEntries()
        {
            foreach (Transform child in content)
            {
                child.gameObject.SetActive(false);
                UnityEngine.Object.Destroy(child.gameObject);
            }
            foreach (Transform child in axisContent)
            {
                child.gameObject.SetActive(false);
                UnityEngine.Object.Destroy(child.gameObject);
            }
            entries.Clear();
            ticks.Clear();
            focused = hovered = -1;
            pointerTick = -1;
            targetAxisPosition = targetBodyPosition = 1;
            bodyVelocity = axisVelocity = 0;
            HidePreview(immediate: true);
        }

        Tick CreateTick()
        {
            var row = CreateRect("History Tick", axisContent);
            row.gameObject.AddComponent<UnityEngine.UI.LayoutElement>().preferredHeight = TickPitch;
            var marker = CreateRect("Axis Marker", row);
            marker.anchorMin = marker.anchorMax = new Vector2(.5f, .5f);
            marker.sizeDelta = new Vector2(10, 1.5f);
            var markerImage = marker.gameObject.AddComponent<UnityEngine.UI.Image>();
            markerImage.color = TickIdle;
            markerImage.raycastTarget = false;
            return new Tick { Marker = marker, Image = markerImage };
        }

        void UpdatePointer(PointerEventData pointer)
        {
            if (ticks.Count == 0 || !RectTransformUtility.ScreenPointToLocalPointInRectangle(
                    axisContent, pointer.position, pointer.enterEventCamera, out var local)) return;
            pointerTick = Mathf.Clamp((axisContent.rect.yMax - local.y) / TickPitch - .5f, 0, ticks.Count - 1);
            int index = Mathf.RoundToInt(pointerTick);
            if (hovered == index) return;
            hovered = index;
            ShowPreview(index, false);
        }

        void LeaveRail()
        {
            pointerTick = -1;
            hovered = -1;
            SchedulePreviewHide();
        }

        void SelectTick(PointerEventData pointer)
        {
            UpdatePointer(pointer);
            if (hovered < 0) return;
            Focus(hovered, true);
            ShowPreview(hovered, true);
        }

        void ShowPreview(int index, bool pinned)
        {
            preview = index;
            pinnedPreview = pinned;
            hidePreviewAt = float.PositiveInfinity;
            var conversation = entries[index].Conversation;
            string title = conversation.Question;
            if (string.IsNullOrWhiteSpace(title))
                title = conversation.Replies.Count > 0 ? Speaker(conversation.Replies[0]) : null;
            detailTitle.text = string.IsNullOrWhiteSpace(title) ? "对白" : title;
            detailSummary.text = string.Join(" ", conversation.Replies.Select(reply => reply.Text));
            detailSummary.maxVisibleLines = 3;
            detail.gameObject.SetActive(true);
            previewGroup.blocksRaycasts = true;
            MovePreview();
            UpdateFavoriteLabel();
        }

        void MovePreview()
        {
            if (preview < 0 || preview >= ticks.Count) return;
            var tick = main.InverseTransformPoint(ticks[preview].Marker.position);
            var axisRight = axisScroll.viewport;
            var edge = main.InverseTransformPoint(axisRight.TransformPoint(new Vector3(axisRight.rect.xMax, 0)));
            float x = edge.x - main.rect.xMin + 4;
            float y = main.rect.yMax - tick.y - detail.rect.height * .5f;
            detail.sizeDelta = new Vector2(Mathf.Max(1, Mathf.Min(PreviewWidth, main.rect.width - x - 3)), PreviewHeight);
            detail.anchoredPosition = new Vector2(x,
                -Mathf.Clamp(y, 0, Mathf.Max(0, main.rect.height - detail.rect.height - 5)));
        }

        void SchedulePreviewHide()
        {
            if (!pinnedPreview && !detailHover) hidePreviewAt = Time.unscaledTime + .25f;
        }

        void HidePreview(bool immediate = false)
        {
            preview = -1;
            pinnedPreview = detailHover = false;
            hidePreviewAt = float.PositiveInfinity;
            previewGroup.blocksRaycasts = false;
            if (immediate)
            {
                previewGroup.alpha = previewVelocity = 0;
                detail.gameObject.SetActive(false);
            }
        }

        static string Speaker(StoryNode node) => node.HasOffstageSpeaker() ? "制作人" : node.OriginalSpeakerName;

        void Focus(int index, bool moveBody)
        {
            if (index < 0 || index >= entries.Count) return;
            focused = index;
            if (moveBody)
            {
                bodyScroll.StopMovement();
                targetBodyPosition = NormalizedPosition(bodyViewport, content, entries[index].Rect);
            }
            axisScroll.StopMovement();
            var row = (RectTransform)ticks[index].Marker.parent;
            if (!moveBody || !RectTransformUtility.RectangleContainsScreenPoint(axisScroll.viewport,
                    RectTransformUtility.WorldToScreenPoint(null, row.position)))
                targetAxisPosition = NormalizedPosition(axisScroll.viewport, axisContent, row);
        }

        public void Advance()
        {
            if (!IsOpen) return;
            FitSheet();
            float delta = Time.unscaledDeltaTime;
            float center = pointerTick >= 0 ? pointerTick : focused;
            for (int index = 0; index < ticks.Count; index++)
            {
                float distance = index - center;
                float influence = center < 0 ? 0 : Mathf.Exp(-distance * distance * .33f);
                var tick = ticks[index];
                tick.Width = Mathf.SmoothDamp(tick.Width, Mathf.Lerp(10, 34, influence),
                    ref tick.WidthVelocity, .12f, Mathf.Infinity, delta);
                tick.Brightness = Mathf.SmoothDamp(tick.Brightness, influence,
                    ref tick.BrightnessVelocity, .12f, Mathf.Infinity, delta);
                tick.Marker.sizeDelta = new Vector2(tick.Width, Mathf.Lerp(1.5f, 2.5f, tick.Brightness));
                tick.Image.color = Color.Lerp(TickIdle, TickFocused, tick.Brightness);
            }
            applyingScroll = true;
            bodyScroll.verticalNormalizedPosition = Mathf.SmoothDamp(bodyScroll.verticalNormalizedPosition,
                targetBodyPosition, ref bodyVelocity, .16f, Mathf.Infinity, delta);
            axisScroll.verticalNormalizedPosition = Mathf.SmoothDamp(axisScroll.verticalNormalizedPosition,
                targetAxisPosition, ref axisVelocity, .16f, Mathf.Infinity, delta);
            appliedBodyPosition = bodyScroll.verticalNormalizedPosition;
            appliedAxisPosition = axisScroll.verticalNormalizedPosition;
            applyingScroll = false;
            if (Time.unscaledTime >= hidePreviewAt) HidePreview();
            else if (preview >= 0) MovePreview();
            if (detail.gameObject.activeSelf)
            {
                previewGroup.alpha = Mathf.SmoothDamp(previewGroup.alpha, preview >= 0 ? 1 : 0,
                    ref previewVelocity, .085f, Mathf.Infinity, delta);
                if (preview < 0 && previewGroup.alpha < .01f) detail.gameObject.SetActive(false);
            }
        }

        void FitSheet()
        {
            float width = Mathf.Clamp(overlay.rect.width - 24, 0, 760);
            if (Mathf.Approximately(width, sheetWidth)) return;
            sheetWidth = width;
            sheet.SetSizeWithCurrentAnchors(RectTransform.Axis.Horizontal, width);
        }

        void UpdateFocusFromBody()
        {
            if (entries.Count == 0 || bodyViewport == null) return;
            bodyViewport.GetWorldCorners(worldCorners);
            float viewportCenter = (worldCorners[1].y + worldCorners[0].y) * .5f;
            int nearest = focused;
            float distance = float.PositiveInfinity;
            for (int index = 0; index < entries.Count; index++)
            {
                entries[index].Rect.GetWorldCorners(worldCorners);
                float current = Mathf.Abs((worldCorners[1].y + worldCorners[0].y) * .5f - viewportCenter);
                if (current >= distance) continue;
                distance = current;
                nearest = index;
            }
            if (nearest != focused) Focus(nearest, false);
        }

        void ToggleFavorite()
        {
            if (preview < 0 || preview >= entries.Count) return;
            string key = FavoriteKey(entries[preview].Conversation);
            int next = PlayerPrefs.GetInt(key, 0) == 0 ? 1 : 0;
            PlayerPrefs.SetInt(key, next);
            PlayerPrefs.Save();
            UpdateFavoriteLabel();
        }

        void UpdateFavoriteLabel()
        {
            if (favoriteLabel == null || preview < 0 || preview >= entries.Count) return;
            favoriteLabel.text = PlayerPrefs.GetInt(FavoriteKey(entries[preview].Conversation), 0) == 0 ? "☆" : "★";
            favoriteButton.interactable = true;
        }

        string FavoriteKey(Conversation conversation) => "Campus.Story.HistoryFavorite." + favoriteScope + "." + conversation.Id;

        static float NormalizedPosition(RectTransform viewport, RectTransform parent, RectTransform target)
        {
            float max = parent.rect.height - viewport.rect.height;
            if (max <= 0) return 1;
            var topEdge = target.TransformPoint(new Vector3(0, target.rect.yMax));
            float top = parent.rect.yMax - parent.InverseTransformPoint(topEdge).y;
            return 1 - Mathf.Clamp01(top / max);
        }

        TextMeshProUGUI Button(RectTransform parent, string text, Action invoke, int width)
        {
            var rect = CreateRect(text, parent);
            var size = rect.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            size.minHeight = DesignSystemMetrics.TouchSize;
            size.minWidth = width;
            size.preferredWidth = width;
            size.flexibleWidth = 1;
            var button = StoryCaptionGlass.AddButton(rect, controlGlass, ButtonFill);
            button.onClick.AddListener(() => invoke());
            var label = Label(rect, text, DesignTextRole.Label, Ink);
            Stretch(label.rectTransform);
            label.alignment = TextAlignmentOptions.Center;
            label.textWrappingMode = TextWrappingModes.NoWrap;
            return label;
        }

        static void Surface(RectTransform rect, Material material, Color fill, float corner, bool interactive)
        {
            var image = rect.gameObject.AddComponent<Image>();
            image.raycastTarget = interactive;
            if (material != null)
            {
                image.material = material;
                return;
            }
            image.color = Color.clear;
            DesignSurfaceBinding.CreateSurface(rect).SetAppearance(fill, Rim, corner, Color.clear, Color.clear,
                false, false);
        }

        TextMeshProUGUI Label(Transform parent, string text, DesignTextRole role, Color color)
        {
            var label = CreateRect("Text", parent).gameObject.AddComponent<TextMeshProUGUI>();
            if (font != null) label.font = font;
            label.text = text;
            label.richText = false;
            label.raycastTarget = false;
            label.textWrappingMode = TextWrappingModes.Normal;
            label.alignment = TextAlignmentOptions.MidlineLeft;
            DesignSystemTheme.BindText(label, role);
            label.GetComponent<DesignTextBinding>().SetColorOverride(color);
            return label;
        }

        static UnityEngine.UI.VerticalLayoutGroup Column(RectTransform rect, float spacing)
        {
            var layout = rect.gameObject.AddComponent<UnityEngine.UI.VerticalLayoutGroup>();
            layout.childControlWidth = true;
            layout.childControlHeight = true;
            layout.childForceExpandHeight = false;
            layout.spacing = spacing;
            return layout;
        }

        static void Row(RectTransform rect, bool equalWidths)
        {
            var layout = rect.gameObject.AddComponent<UnityEngine.UI.HorizontalLayoutGroup>();
            layout.childControlWidth = true;
            layout.childControlHeight = true;
            layout.childForceExpandWidth = equalWidths;
            layout.childForceExpandHeight = false;
            layout.spacing = 8;
        }

        static RectTransform CreateRect(string name, Transform parent)
        {
            var rect = (RectTransform)new GameObject(name, typeof(RectTransform)).transform;
            rect.SetParent(parent, false);
            return rect;
        }

        static void Stretch(RectTransform rect)
        {
            rect.anchorMin = Vector2.zero;
            rect.anchorMax = Vector2.one;
            rect.offsetMin = rect.offsetMax = Vector2.zero;
        }
    }

    sealed class StoryHistoryHoverInput : MonoBehaviour, IPointerEnterHandler, IPointerExitHandler
    {
        Action<bool> changed;

        internal void Bind(Action<bool> changed) => this.changed = changed;
        public void OnPointerEnter(PointerEventData eventData) => changed?.Invoke(true);
        public void OnPointerExit(PointerEventData eventData) => changed?.Invoke(false);
    }

    sealed class StoryHistoryRailInput : MonoBehaviour, IPointerEnterHandler, IPointerMoveHandler, IPointerExitHandler,
        IPointerDownHandler, IPointerClickHandler
    {
        Action<PointerEventData> moved, selected;
        Action exited;

        internal void Bind(Action<PointerEventData> moved, Action exited, Action<PointerEventData> selected)
        {
            this.moved = moved;
            this.exited = exited;
            this.selected = selected;
        }

        public void OnPointerEnter(PointerEventData input) => moved?.Invoke(input);
        public void OnPointerMove(PointerEventData input) => moved?.Invoke(input);
        public void OnPointerExit(PointerEventData input) => exited?.Invoke();
        public void OnPointerDown(PointerEventData input) => moved?.Invoke(input);
        public void OnPointerClick(PointerEventData input)
        {
            if (input.button == PointerEventData.InputButton.Left) selected?.Invoke(input);
        }
    }
}
