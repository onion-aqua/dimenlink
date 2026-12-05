using System;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
#if ENABLE_INPUT_SYSTEM
using UnityEngine.InputSystem.UI;
#endif

namespace Campus.Showcase
{
    /// <summary>Logical-dp stage chrome and a modal settings sheet; the stage centre never receives a UI raycast layer.</summary>
    public sealed class ShowcaseOverlay : IDisposable
    {
        readonly ShowcaseApp app;
        readonly TMP_FontAsset font;
        readonly GameObject canvasObject;
        readonly Canvas canvas;
        readonly RectTransform safeRect, headerRect, footerRect, modalRoot, sheetRect, sheetContent;
        readonly CanvasGroup sheetGroup;
        readonly UnityEngine.UI.GridLayoutGroup settingsGrid;
        readonly TextMeshProUGUI title, outfit, counter, status, sheetTitle;
        readonly ButtonView previous, reset, next, settings, theme, full, close, sunset, outline, rotate, reactionVoice, reduceMotion, done;
        readonly RectTransform headerRule, footerRule, dragHandle;
        readonly RectTransform[] latticeDots;
        readonly ShowcaseOverlayLayoutDriver layoutDriver;
        readonly ShowcaseOverlaySheetDrag sheetDrag;
        readonly Vector3[] corners = new Vector3[4];
        internal void SetVisible(bool visible) => canvasObject.SetActive(visible);
        Vector2Int lastSize;
        Rect lastSafeArea;
        bool wide, opened, closing, disposed, reframing, dragging, lastMinimal;
        float sheetBaseY, dragDistance;

        sealed class ButtonView
        {
            public RectTransform rect;
            public UnityEngine.UI.Button button;
            public TextMeshProUGUI label;
        }

        public ShowcaseOverlay(ShowcaseApp owner, TMP_FontAsset uiFont)
        {
            app = owner;
            font = uiFont;
            canvasObject = new GameObject("ShowcaseUI", typeof(RectTransform), typeof(Canvas),
                typeof(UnityEngine.UI.CanvasScaler), typeof(UnityEngine.UI.GraphicRaycaster));
            canvas = canvasObject.GetComponent<Canvas>();
            canvas.renderMode = RenderMode.ScreenSpaceOverlay;
            canvas.sortingOrder = 20;
            DesignSystemMetrics.ConfigureCanvas(canvas);
            safeRect = Rect("SafeArea", canvasObject.transform);
            Stretch(safeRect);
            safeRect.gameObject.AddComponent<ShowcaseSafeArea>();

            headerRect = Panel("Header", safeRect, DesignSurfaceRole.Panel, true);
            headerRect.anchorMin = new Vector2(0, 1);
            headerRect.anchorMax = Vector2.one;
            headerRect.pivot = new Vector2(.5f, 1);
            // The character name is the actual page title; no decorative eyebrow competes with it.
            title = Text("CharacterName", headerRect, "准备角色", DesignTypeSize.Heading, DesignTextRole.Heading);
            outfit = Text("Outfit", headerRect, "人物展示", DesignTypeSize.Caption, DesignTextRole.Muted);
            counter = Text("Counter", headerRect, "— / —", DesignTypeSize.Caption, DesignTextRole.Accent);
            counter.alignment = TextAlignmentOptions.MidlineRight;
            counter.isRightToLeftText = false;
            counter.characterSpacing = 1;
            theme = AddButton(headerRect, "Theme", "Overture", () => DesignSystemTheme.Cycle(), "ghost");

            footerRect = Panel("Controls", safeRect, DesignSurfaceRole.Panel, true);
            footerRect.anchorMin = Vector2.zero;
            footerRect.anchorMax = new Vector2(1, 0);
            footerRect.pivot = new Vector2(.5f, 0);
            var navigation = Rect("CharacterNavigation", footerRect);
            Stretch(navigation);
            navigation.offsetMin = new Vector2(16, 16);
            navigation.offsetMax = new Vector2(-16, -16);
            var navLayout = navigation.gameObject.AddComponent<UnityEngine.UI.HorizontalLayoutGroup>();
            navLayout.spacing = 8;
            navLayout.childControlWidth = navLayout.childControlHeight = true;
            navLayout.childForceExpandWidth = navLayout.childForceExpandHeight = true;
            previous = AddButton(navigation, "PreviousCharacter", "上一位", () => app.NextCharacter(-1));
            reset = AddButton(navigation, "ResetView", "重置", app.ResetView);
            next = AddButton(navigation, "NextCharacter", "下一位", () => app.NextCharacter(1));
            settings = AddButton(navigation, "DisplaySettings", "设置", OpenSettings);

            headerRule = Rule("HeaderRule", headerRect);
            footerRule = Rule("FooterRule", footerRect);
            latticeDots = new RectTransform[7];
            for (int i = 0; i < latticeDots.Length; i++) latticeDots[i] = Panel("LatticePoint" + i, headerRect, DesignSurfaceRole.Accent);
            var statusRect = Rect("LoadingStatus", safeRect);
            statusRect.anchorMin = new Vector2(0, .50f);
            statusRect.anchorMax = new Vector2(1, .50f);
            statusRect.sizeDelta = new Vector2(-32, 80);
            status = Text("Message", statusRect, "", DesignTypeSize.Body, DesignTextRole.Body);
            Stretch(status.rectTransform);
            status.alignment = TextAlignmentOptions.Center;
            status.textWrappingMode = TextWrappingModes.Normal;

            // A modal mask blocks stage gestures throughout the opening and closing animation. It has no dismiss callback.
            modalRoot = Rect("DisplaySettingsModal", canvasObject.transform);
            Stretch(modalRoot);
            var mask = modalRoot.gameObject.AddComponent<UnityEngine.UI.Image>();
            mask.color = new Color(0, 0, 0, .30f);
            mask.raycastTarget = true;
            var modalSafe = Rect("SafeArea", modalRoot);
            Stretch(modalSafe);
            modalSafe.gameObject.AddComponent<ShowcaseSafeArea>();
            sheetRect = Panel("DisplaySettingsSheet", modalSafe, DesignSurfaceRole.Panel, true);
            sheetRect.pivot = new Vector2(.5f, 0);
            sheetGroup = sheetRect.gameObject.AddComponent<CanvasGroup>();
            sheetGroup.alpha = 0;
            var dragArea = Rect("DragArea", sheetRect);
            dragArea.anchorMin = new Vector2(0, 1);
            dragArea.anchorMax = Vector2.one;
            dragArea.pivot = new Vector2(.5f, 1);
            dragArea.sizeDelta = new Vector2(0, 48);
            var dragImage = dragArea.gameObject.AddComponent<UnityEngine.UI.Image>();
            dragImage.color = Color.clear;
            dragImage.raycastTarget = true;
            sheetDrag = dragArea.gameObject.AddComponent<ShowcaseOverlaySheetDrag>();
            sheetDrag.Begin = BeginSheetDrag;
            sheetDrag.Drag = DragSheet;
            sheetDrag.End = EndSheetDrag;
            dragHandle = Panel("DragHandle", dragArea, DesignSurfaceRole.Divider);
            dragHandle.anchorMin = dragHandle.anchorMax = new Vector2(.5f, .5f);
            dragHandle.sizeDelta = new Vector2(36, 4);
            sheetTitle = Text("SettingsTitle", sheetRect, "展示设置", DesignTypeSize.Heading, DesignTextRole.Heading);
            done = AddButton(sheetRect, "CloseSettings", "完成", CloseSettings, "ghost");
            sheetContent = Rect("SettingsGrid", sheetRect);
            settingsGrid = sheetContent.gameObject.AddComponent<UnityEngine.UI.GridLayoutGroup>();
            settingsGrid.spacing = new Vector2(8, 8);
            settingsGrid.constraint = UnityEngine.UI.GridLayoutGroup.Constraint.FixedColumnCount;
            full = AddButton(sheetContent, "FullView", "全身", () => app.SetCloseView(false));
            close = AddButton(sheetContent, "CloseView", "近景", () => app.SetCloseView(true));
            sunset = AddButton(sheetContent, "Lighting", "夕阳光", () => app.SetSunset(!app.IsSunset));
            outline = AddButton(sheetContent, "Outlines", "描边 · 开", () => app.SetOutline(!app.IsOutlineEnabled));
            rotate = AddButton(sheetContent, "AutoRotate", "自动旋转", () => app.SetAutoRotate(!app.IsAutoRotate));
            reactionVoice = AddButton(sheetContent, "ReactionVoice", "语音 · 开", () => app.SetReactionVoice(!app.IsReactionVoiceEnabled));
            reduceMotion = AddButton(sheetContent, "ReduceMotion", "减少动态 · 关", ToggleReducedMotion);
            AddButton(sheetContent, "ResetFromSettings", "重置视角", app.ResetView);
            modalRoot.gameObject.SetActive(false);

            EnsureEventSystem();
            DesignSystemTheme.Changed += OnThemeChanged;
            layoutDriver = canvasObject.AddComponent<ShowcaseOverlayLayoutDriver>();
            layoutDriver.Tick = CheckLayout;
            Reflow(false);
            RefreshControls();
        }

        static void EnsureEventSystem()
        {
            var system = UnityEngine.Object.FindFirstObjectByType<EventSystem>();
            if (system == null) system = new GameObject("ShowcaseEventSystem").AddComponent<EventSystem>();
            if (system.GetComponent<BaseInputModule>() != null) return;
#if ENABLE_INPUT_SYSTEM
            var input = system.gameObject.AddComponent<InputSystemUIInputModule>();
            input.AssignDefaultActions();
#else
            system.gameObject.AddComponent<StandaloneInputModule>();
#endif
        }

        public void SetCharacter(string displayName, string outfitId, int index, int count)
        {
            title.text = string.IsNullOrEmpty(displayName) ? "角色" : displayName;
            counter.text = (index + 1).ToString("00") + " / " + count.ToString("00");
            outfit.text = OutfitLabel(outfitId);
        }

        static string OutfitLabel(string id)
        {
            if (string.IsNullOrEmpty(id)) return "人物展示";
            if (id.Contains("-schl-")) return "校服";
            if (id.Contains("-casl-")) return "日常装";
            if (id.Contains("-trng-")) return "训练装";
            return "特别服装";
        }

        public void SetStatus(string value)
        {
            status.text = value ?? "";
            status.transform.parent.gameObject.SetActive(!string.IsNullOrEmpty(value));
        }

        public Vector2 ViewingRegion()
        {
            if (app.minimalMainInterface)
            {
                var safe = Screen.safeArea;
                float padding = 16 * canvas.scaleFactor, height = Mathf.Max(Screen.height, 1);
                return new Vector2(Mathf.Clamp01((safe.yMin + padding) / height),
                    Mathf.Clamp01((safe.yMax - padding) / height));
            }
            Canvas.ForceUpdateCanvases();
            footerRect.GetWorldCorners(corners);
            float bottom = corners[1].y / Mathf.Max(Screen.height, 1);
            headerRect.GetWorldCorners(corners);
            float top = corners[0].y / Mathf.Max(Screen.height, 1);
            return new Vector2(Mathf.Clamp01(bottom), Mathf.Clamp01(top));
        }

        void OpenSettings()
        {
            if (opened || closing || disposed) return;
            opened = true;
            app.SetInterfaceBlocked(this, true);
            modalRoot.gameObject.SetActive(true);
            sheetGroup.interactable = true;
            sheetGroup.blocksRaycasts = true;
            sheetRect.anchoredPosition = new Vector2(0, sheetBaseY);
            DesignSystemMotion.Show(sheetRect, sheetGroup, new Vector2(0, -32), true);
            RefreshControls();
        }

        void CloseSettings()
        {
            if (!opened || closing || disposed) return;
            closing = true;
            sheetGroup.interactable = false;
            float travel = Mathf.Max(32, sheetBaseY - sheetRect.anchoredPosition.y + 32);
            DesignSystemMotion.Show(sheetRect, sheetGroup, new Vector2(0, -travel), false, () =>
            {
                if (disposed) return;
                modalRoot.gameObject.SetActive(false);
                sheetRect.anchoredPosition = new Vector2(0, sheetBaseY);
                opened = closing = false;
                app.SetInterfaceBlocked(this, false);
                RefreshControls();
            });
        }

        void BeginSheetDrag(Vector2 screenPoint)
        {
            if (!opened || closing) return;
            DesignSystemMotion.Stop(sheetRect);
            sheetGroup.alpha = 1;
            dragging = true;
            RectTransformUtility.ScreenPointToLocalPointInRectangle(sheetRect.parent as RectTransform, screenPoint, null, out var local);
            dragDistance = local.y;
        }

        void DragSheet(Vector2 screenPoint)
        {
            if (!opened || closing || !dragging) return;
            RectTransformUtility.ScreenPointToLocalPointInRectangle(sheetRect.parent as RectTransform, screenPoint, null, out var local);
            sheetRect.anchoredPosition = new Vector2(0, sheetBaseY + Mathf.Clamp(local.y - dragDistance, -sheetRect.rect.height, 0));
        }

        void EndSheetDrag()
        {
            if (!opened || closing || !dragging) return;
            dragging = false;
            float offset = sheetRect.anchoredPosition.y - sheetBaseY;
            if (offset < -64) CloseSettings();
            else DesignSystemMotion.Show(sheetRect, sheetGroup, Vector2.zero, true);
        }

        void ToggleReducedMotion()
        {
            DesignSystemTheme.ReduceMotion = !DesignSystemTheme.ReduceMotion;
            if (DesignSystemTheme.ReduceMotion && app.IsAutoRotate) app.SetAutoRotate(false);
            RefreshControls();
        }

        void OnThemeChanged()
        {
            if (disposed) return;
            RefreshControls();
            RefreshDecoration();
        }

        void CheckLayout()
        {
            if (disposed || Screen.width < 1 || Screen.height < 1) return;
            if (lastSize.x != Screen.width || lastSize.y != Screen.height || lastSafeArea != Screen.safeArea || lastMinimal != app.minimalMainInterface) Reflow(true);
        }

        void Reflow(bool updateCamera)
        {
            if (disposed) return;
            lastMinimal = app.minimalMainInterface;
            headerRect.gameObject.SetActive(!lastMinimal);
            footerRect.gameObject.SetActive(!lastMinimal);
            if (lastMinimal && (opened || closing))
            {
                DesignSystemMotion.Stop(sheetRect);
                modalRoot.gameObject.SetActive(false);
                opened = closing = dragging = false;
                sheetGroup.alpha = 0;
                app.SetInterfaceBlocked(this, false);
            }
            lastSize = new Vector2Int(Screen.width, Screen.height);
            lastSafeArea = Screen.safeArea;
            DesignSystemMetrics.ConfigureCanvas(canvas);
            DesignSystemMetrics.ApplySafeArea(safeRect);
            DesignSystemMetrics.ApplySafeArea(sheetRect.parent as RectTransform);
            Canvas.ForceUpdateCanvases();
            wide = Screen.width > Screen.height * 1.15f;
            app.SetPresentationCenter(wide ? .36f : .5f);
            float width = Mathf.Max(280, safeRect.rect.width);
            float height = safeRect.rect.height;
            headerRect.sizeDelta = new Vector2(0, 72);
            footerRect.sizeDelta = new Vector2(0, 80);
            // Keep both text rows eight dp clear of the theme target; the counter has its own 64dp column.
            Top(title.rectTransform, 16, 8, width - 168, 34);
            Top(outfit.rectTransform, 16, 42, width - 240, 22);
            Top(counter.rectTransform, width - 216, 42, 64, 22);
            RightTop(theme.rect, 16, 12, 128, 48);
            EdgeRule(headerRule, 16, false);
            EdgeRule(footerRule, 16, true);
            for (int i = 0; i < latticeDots.Length; i++) Top(latticeDots[i], 16 + i * 6, 68, 1.5f, 1.5f);

            // 60% is the shared medium-sheet tier. The denser landscape layout keeps every control at 48dp.
            sheetRect.pivot = new Vector2(.5f, 0);
            sheetRect.anchorMin = Vector2.zero;
            float minContentHeight = wide ? 232 : 344;
            float tier = height * .60f >= minContentHeight ? .60f : .80f;
            sheetRect.anchorMax = new Vector2(1, tier);
            sheetRect.offsetMin = new Vector2(16, 0);
            sheetRect.offsetMax = new Vector2(-16, 0);
            sheetBaseY = sheetRect.anchoredPosition.y;
            DesignSystemMotion.CaptureRest(sheetRect);
            Canvas.ForceUpdateCanvases();
            float sheetWidth = width - 32;
            int columns = wide ? 4 : 2;
            settingsGrid.constraintCount = columns;
            settingsGrid.cellSize = new Vector2((sheetWidth - 32 - (columns - 1) * 8) / columns, 48);
            sheetContent.anchorMin = Vector2.zero;
            sheetContent.anchorMax = Vector2.one;
            sheetContent.offsetMin = new Vector2(16, 16);
            sheetContent.offsetMax = new Vector2(-16, -112);
            Top(sheetTitle.rectTransform, 16, 56, sheetWidth - 112, 48);
            RightTop(done.rect, 16, 56, 72, 48);
            RefreshDecoration();
            Canvas.ForceUpdateCanvases();
            if (updateCamera && app.IsReady && !reframing)
            {
                reframing = true;
                try { app.SetCloseView(app.IsCloseView); }
                finally { reframing = false; }
            }
        }

        void RefreshDecoration()
        {
            foreach (var dot in latticeDots) dot.gameObject.SetActive(DesignSystemTheme.Current == DesignSystemKind.Lattice);
        }

        public void RefreshControls()
        {
            SetSelected(full, !app.IsCloseView);
            SetSelected(close, app.IsCloseView);
            SetSelected(settings, opened);
            SetSelected(sunset, app.IsSunset);
            SetSelected(outline, app.IsOutlineEnabled);
            SetSelected(rotate, app.IsAutoRotate);
            SetSelected(reactionVoice, app.IsReactionVoiceEnabled);
            SetSelected(reduceMotion, DesignSystemTheme.ReduceMotion);
            sunset.label.text = app.IsSunset ? "夕阳光" : "中性光";
            outline.label.text = app.IsOutlineEnabled ? "描边 · 开" : "描边 · 关";
            rotate.label.text = app.IsAutoRotate ? "停止旋转" : "自动旋转";
            reactionVoice.label.text = app.IsReactionVoiceEnabled ? "语音 · 开" : "语音 · 关";
            theme.label.text = DesignSystemTheme.Current.ToString();
            reduceMotion.label.text = DesignSystemTheme.ReduceMotion ? "减少动态 · 开" : "减少动态 · 关";
        }

        static void SetSelected(ButtonView view, bool active) { if (view != null) DesignSystemTheme.SetSelected(view.button, active); }

        ButtonView AddButton(Transform parent, string name, string value, Action action, string variant = "secondary")
        {
            var rect = Panel(name, parent, DesignSurfaceRole.Elevated, true);
            var element = rect.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();
            element.flexibleWidth = 1;
            element.minWidth = element.minHeight = 48;
            var button = rect.gameObject.AddComponent<UnityEngine.UI.Button>();
            button.targetGraphic = rect.GetComponent<UnityEngine.UI.Image>();
            button.navigation = new UnityEngine.UI.Navigation { mode = UnityEngine.UI.Navigation.Mode.None };
            button.onClick.AddListener(() => action());
            var label = Text("Label", rect, value, DesignTypeSize.Body, DesignTextRole.Label);
            label.alignment = TextAlignmentOptions.Center;
            Stretch(label.rectTransform);
            label.rectTransform.offsetMin = new Vector2(4, 8);
            label.rectTransform.offsetMax = new Vector2(-4, -8);
            label.enableAutoSizing = false;
            DesignSystemTheme.StyleButton(button, label, false, variant);
            DesignSystemMetrics.EnsureTouchTarget(button);
            return new ButtonView { rect = rect, button = button, label = label };
        }

        static RectTransform Panel(string name, Transform parent, DesignSurfaceRole role, bool interactive = false)
        {
            var rect = Rect(name, parent);
            var image = rect.gameObject.AddComponent<UnityEngine.UI.Image>();
            image.raycastTarget = interactive;
            DesignSystemTheme.BindSurface(image, role);
            return rect;
        }
        static RectTransform Rule(string name, Transform parent) => Panel(name, parent, DesignSurfaceRole.Divider);
        static void EdgeRule(RectTransform rect, float pad, bool top)
        {
            rect.anchorMin = new Vector2(0, top ? 1 : 0);
            rect.anchorMax = new Vector2(1, top ? 1 : 0);
            rect.pivot = new Vector2(.5f, top ? 1 : 0);
            rect.sizeDelta = new Vector2(-pad * 2, .5f);
            rect.anchoredPosition = Vector2.zero;
        }

        TextMeshProUGUI Text(string name, Transform parent, string value, DesignTypeSize size, DesignTextRole role)
        {
            var rect = Rect(name, parent);
            var label = rect.gameObject.AddComponent<TextMeshProUGUI>();
            if (font != null) label.font = font;
            label.text = value;
            label.fontSize = DesignSystemMetrics.TypeSize(size);
            label.raycastTarget = false;
            label.textWrappingMode = TextWrappingModes.NoWrap;
            label.overflowMode = TextOverflowModes.Ellipsis;
            label.alignment = TextAlignmentOptions.MidlineLeft;
            DesignSystemTheme.BindText(label, role);
            return label;
        }

        static void Top(RectTransform rect, float left, float top, float width, float height)
        {
            rect.anchorMin = rect.anchorMax = new Vector2(0, 1);
            rect.pivot = new Vector2(0, 1);
            rect.anchoredPosition = new Vector2(left, -top);
            rect.sizeDelta = new Vector2(width, height);
        }
        static void RightTop(RectTransform rect, float right, float top, float width, float height)
        {
            rect.anchorMin = rect.anchorMax = Vector2.one;
            rect.pivot = Vector2.one;
            rect.anchoredPosition = new Vector2(-right, -top);
            rect.sizeDelta = new Vector2(width, height);
        }
        static RectTransform Rect(string name, Transform parent)
        {
            var rect = new GameObject(name, typeof(RectTransform)).GetComponent<RectTransform>();
            rect.SetParent(parent, false);
            return rect;
        }
        static void Stretch(RectTransform rect)
        {
            rect.anchorMin = Vector2.zero;
            rect.anchorMax = Vector2.one;
            rect.offsetMin = rect.offsetMax = Vector2.zero;
        }

        public void Dispose()
        {
            disposed = true;
            DesignSystemTheme.Changed -= OnThemeChanged;
            app.SetInterfaceBlocked(this, false);
            if (layoutDriver != null) layoutDriver.Tick = null;
            if (sheetDrag != null) { sheetDrag.Begin = sheetDrag.Drag = null; sheetDrag.End = null; }
            if (canvasObject != null) UnityEngine.Object.Destroy(canvasObject);
        }
    }

    public sealed class ShowcaseOverlayLayoutDriver : MonoBehaviour
    {
        public Action Tick;
        void Update() => Tick?.Invoke();
    }

    public sealed class ShowcaseOverlaySheetDrag : MonoBehaviour, IBeginDragHandler, IDragHandler, IEndDragHandler
    {
        public Action<Vector2> Begin, Drag;
        public Action End;
        public void OnBeginDrag(PointerEventData data) => Begin?.Invoke(data.position);
        public void OnDrag(PointerEventData data) => Drag?.Invoke(data.position);
        public void OnEndDrag(PointerEventData data) => End?.Invoke();
    }
}
