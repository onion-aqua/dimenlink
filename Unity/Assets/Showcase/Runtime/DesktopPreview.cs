using System;
using System.Collections;
using System.Collections.Generic;
using Campus.Story;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.InputSystem;
using UnityEngine.SceneManagement;
using UnityEngine.UI;

namespace Campus.Showcase
{
    public sealed class DesktopPreview : MonoBehaviour
    {
        const float Width = 390, Height = 844;
        const string Art = "DesktopPreview/";
        static readonly Color TextColor = new(.96f, .96f, .98f);
        static readonly Color Muted = new(.79f, .78f, .82f);
        static readonly string[] Seasons = { "autumn", "winter", "spring", "summer" };
        static readonly string[] SeasonLabels = { "秋季", "冬季", "春季", "夏季" };
        static readonly (string id, string name, string sample)[] Contacts =
        {
            ("fktn", "藤田琴音", "制作人～♪ 我已经到舞蹈练习室热身啦！"),
            ("hume", "花海佑芽", "今天也一起加油吧！"),
            ("kllj", "月村手毬", "……练习结束后再聊。"),
            ("robin", "知更鸟 · Robin", "校园里见。"),
            ("krnh", "贺阳燐羽", "有话就直说吧。"),
            ("jsna", "十王星南", "制作人，来确认一下今天的安排。"),
            ("hski", "花海咲季", "待会儿训练室见！"),
            ("ssmk", "紫雲清夏", "回来啦，制作人。"),
            ("amao", "有村麻央", "下午好，制作人。"),
            ("kcna", "倉本千奈", "今天的练习也很有意思呢。")
        };

        static bool returnToMap;
        static bool liquid = true;
        static int season;
        static float stageTime = 16.2f;
        static readonly Dictionary<int, List<string>> drafts = new();
        readonly List<Material> materials = new();
        RectTransform root, content, modal;
        ShowcaseApp app;
        ShowcaseEncounterPresentation encounter;
        TMP_FontAsset font;
        int page, contact, tab;
        bool inScene, busy;
        string sceneTitle, scenePeriod;
        TMP_Text roomStatus;
        Button roomAction;

        void Start()
        {
            app = GetComponent<ShowcaseApp>();
            font = app.uiFont;
            DesignSystemMetrics.LogicalWidthOverride = Width;
            var canvasObject = new GameObject("DimenLink", typeof(RectTransform), typeof(Canvas),
                typeof(CanvasScaler), typeof(GraphicRaycaster));
            canvasObject.transform.SetParent(transform, false);
            var canvas = canvasObject.GetComponent<Canvas>();
            canvas.renderMode = RenderMode.ScreenSpaceOverlay;
            canvas.sortingOrder = 45;
            var scaler = canvasObject.GetComponent<CanvasScaler>();
            scaler.uiScaleMode = CanvasScaler.ScaleMode.ScaleWithScreenSize;
            scaler.referenceResolution = new Vector2(Width, Height);
            scaler.screenMatchMode = CanvasScaler.ScreenMatchMode.Expand;
            root = Box((RectTransform)canvasObject.transform, "Mobile layout", 0, 0, Width, Height);
            root.anchorMin = root.anchorMax = new Vector2(.5f, .5f);
            root.pivot = new Vector2(.5f, .5f);
            root.anchoredPosition = Vector2.zero;
            if (EventSystem.current == null)
                new GameObject("Desktop input", typeof(EventSystem),
                    typeof(UnityEngine.InputSystem.UI.InputSystemUIInputModule)).transform.SetParent(transform);
            if (returnToMap)
            {
                returnToMap = false;
                ShowMap();
            }
            else ShowConversations();
        }

        void Update()
        {
            var keyboard = Keyboard.current;
            if (keyboard == null || root == null) return;
            if (keyboard.escapeKey.wasPressedThisFrame)
            {
                if (modal != null) CloseSheet();
                else if (inScene && encounter?.IsTalking == true) CloseTalk();
                else if (inScene)
                {
                    LeaveScene();
                    return;
                }
                else if (page == 3) ShowConversations();
            }
            if (!inScene || encounter == null || busy || encounter.IsTalking) return;
            var movement = new Vector2((keyboard.dKey.isPressed ? 1 : 0) - (keyboard.aKey.isPressed ? 1 : 0),
                (keyboard.wKey.isPressed ? 1 : 0) - (keyboard.sKey.isPressed ? 1 : 0));
            app.SetExplorationStick(movement != Vector2.zero, movement);
            bool near = encounter.IsNear;
            if (roomAction.gameObject.activeSelf == near) return;
            roomAction.gameObject.SetActive(near);
            roomStatus.transform.parent.gameObject.SetActive(!near);
        }

        void SetPage(int selected, string backdrop = null, string blur = null)
        {
            CloseSheet();
            if (content != null)
            {
                content.gameObject.SetActive(false);
                Destroy(content.gameObject);
            }
            foreach (var material in materials) Destroy(material);
            materials.Clear();
            content = Box(root, "Page", 0, 0, Width, Height);
            page = selected;
            StoryCaptionGlass.SetCamera(inScene ? app.viewerCamera : null);
            StoryCaptionGlass.SetDisplayScale(Mathf.Min(Screen.width / Width, Screen.height / Height));
            if (backdrop == null) return;
            Picture(content, backdrop, 0, 0, Width, Height);
            Shader.SetGlobalTexture(StoryCaptionGlass.BackdropId, Resources.Load<Texture2D>(Art + (blur ?? backdrop)));
        }

        void ShowConversations()
        {
            SetPage(0, "wall");
            Label(content, "次元通信", 14, 24, 260, 48, 29, TextAlignmentOptions.MidlineLeft, bold: true);
            IconButton(content, "search", 291, 27, 39, () => ContactPicker("搜索会话"));
            IconButton(content, "add", 337, 27, 39, () => ContactPicker("添加朋友"));
            string[] tabs = { "全部", "未读", "时间轴", "群聊" };
            for (int index = 0; index < tabs.Length; index++)
            {
                int next = index;
                Control(content, tabs[index], 15 + index * 94, 83, 85, 28,
                    () => { tab = next; ShowConversations(); }, tab == index, 13);
            }
            var scroll = Scroll(content, 14, 126, 362, 646, out var list);
            int shown = 0;
            if (tab != 3)
                for (int index = 0; index < Contacts.Length; index++)
                {
                    if (tab == 1 && index != 0) continue;
                    int selected = index;
                    var entry = Contacts[index];
                    var card = Box(list, entry.name, 0, shown++ * 83, 362, 76);
                    Action click = () => ShowConversation(selected);
                    Hit(Glass(card, 18), click);
                    Picture(card, "portrait-" + entry.id, 12, 9, 58, 58);
                    Label(card, entry.name, 80, 12, 267, 26, 17, TextAlignmentOptions.MidlineLeft, bold: true);
                    Label(card, LastLine(index), 80, 40, 264, 22, 12.5f, TextAlignmentOptions.MidlineLeft, color: Muted);
                    if (index == 0)
                        Picture(card, "icon-pin", 5, 4, 13, 13);
                }
            if (shown == 0) Label(list, "暂无群聊", 0, 15, 362, 42, 14, TextAlignmentOptions.Center, color: Muted);
            list.sizeDelta = new Vector2(362, Mathf.Max(646, shown * 83));
            scroll.vertical = list.sizeDelta.y > 646;
            Navigation(0);
        }

        string LastLine(int index) => drafts.TryGetValue(index, out var lines) && lines.Count > 0
            ? lines[^1] : Contacts[index].sample;

        void ShowConversation(int selected)
        {
            contact = selected;
            SetPage(3, "wall");
            var entry = Contacts[selected];
            IconButton(content, "back", 14, 25, 38, ShowConversations);
            Label(content, entry.name, 62, 22, 270, 42, 21, TextAlignmentOptions.MidlineLeft, bold: true);
            Scroll(content, 16, 86, 358, 673, out var messages);
            var incoming = Box(messages, "Sample message", 54, 35, 267, 59);
            Glass(incoming, 17);
            Picture(messages, "portrait-" + entry.id, 1, 37, 42, 42);
            var text = Label(incoming, entry.sample, 13, 7, 241, 44, 14, TextAlignmentOptions.MidlineLeft);
            text.textWrappingMode = TextWrappingModes.Normal;
            if (drafts.TryGetValue(selected, out var lines))
            {
                for (int index = 0; index < lines.Count; index++)
                {
                    var bubble = Box(messages, "Sent", 160, 112 + 62 * index, 192, 50);
                    Glass(bubble, 17, true);
                    var message = Label(bubble, lines[index], 11, 7, 170, 36, 14, TextAlignmentOptions.MidlineLeft);
                    message.textWrappingMode = TextWrappingModes.Normal;
                }
            }
            messages.sizeDelta = new Vector2(358, Mathf.Max(673, 125 + (lines?.Count ?? 0) * 62));
            var composer = Box(content, "Composer", 14, 780, 310, 43);
            var surface = Glass(composer, 21);
            surface.raycastTarget = true;
            var input = composer.gameObject.AddComponent<TMP_InputField>();
            input.targetGraphic = surface;
            var value = Label(composer, "", 14, 3, 280, 37, 14, TextAlignmentOptions.MidlineLeft);
            var placeholder = Label(composer, "发消息", 14, 3, 280, 37, 14, TextAlignmentOptions.MidlineLeft, color: Muted);
            input.textViewport = value.rectTransform;
            input.textComponent = value;
            input.placeholder = placeholder;
            input.characterLimit = 180;
            input.onSubmit.AddListener(_ => Send());
            IconButton(content, "send", 333, 780, 43, Send);

            void Send()
            {
                string line = input.text.Trim();
                if (line.Length == 0) return;
                if (!drafts.TryGetValue(contact, out var thread))
                    drafts.Add(contact, thread = new List<string>());
                thread.Add(line);
                ShowConversation(contact);
            }
        }

        void ContactPicker(string title)
        {
            Sheet(title, 420);
            for (int index = 0; index < 6; index++)
            {
                int selected = index;
                Control(modal, Contacts[index].name, 16, 60 + index * 55, 330, 44,
                    () => ShowConversation(selected), false, 15);
                Picture(modal, "portrait-" + Contacts[index].id, 26, 64 + index * 55, 36, 36);
            }
        }

        void ShowMap()
        {
            string map = "map-" + Seasons[season];
            SetPage(1, map, map + "-blur");
            var bar = Box(content, "Campus time", 10, 28, 370, 40);
            Glass(bar, 20);
            Label(bar, "世界时间 · " + Clock(), 12, 0, 190, 40, 13, TextAlignmentOptions.MidlineLeft);
            Control(bar, SeasonLabels[season], 214, 5, 75, 30,
                () => { season = (season + 1) % Seasons.Length; ShowMap(); }, false, 13);
            IconButton(bar, "image", 321, 3, 34, SceneList);
            var timeBar = Box(content, "Time of day", 11, 74, 368, 44);
            Glass(timeBar, 22);
            var clock = Label(timeBar, Clock(), 13, 0, 65, 44, 13, TextAlignmentOptions.MidlineLeft);
            var slide = Box(timeBar, "Time slider", 73, 6, 278, 32);
            var slider = slide.gameObject.AddComponent<Slider>();
            var track = Box(slide, "Track", 0, 14, 278, 4);
            track.gameObject.AddComponent<Image>().color = new Color(1, 1, 1, .55f);
            var handle = Box(slide, "Handle", 0, 7, 14, 18);
            var thumb = Glass(handle, 6);
            var hit = slide.gameObject.AddComponent<Image>();
            hit.color = Color.clear;
            slider.handleRect = handle;
            slider.targetGraphic = thumb;
            slider.minValue = 6;
            slider.maxValue = 23;
            slider.SetValueWithoutNotify(stageTime);
            slider.onValueChanged.AddListener(value => { stageTime = value; clock.text = Clock(); });
            MapSpot("运动场", 0, 155, () => OpenScene("运动场", "adv_ground-00-00", false));
            MapSpot("演出场馆", 276, 149, () => OpenScene("礼堂外景", "adv_hallexterior-00-00", false));
            MapSpot("教学楼", 114, 314, Teaching);
            MapSpot("训练区", 285, 351, Practice);
            MapSpot("校园中庭", 115, 460, () => OpenScene("校园中庭", "adv_courtyard-00-00", false));
            MapSpot("樱花庭院", 115, 604, () => OpenScene("樱花庭院", "adv_schoolgarden-00-00", false));
            MapSpot("学园正门", 115, 724, () => OpenScene("学园正门", "adv_toschool-00-00", false));
            Picture(content, "portrait-fktn", 283, 386, 27, 27);
            Picture(content, "portrait-kllj", 92, 393, 24, 24);
            Navigation(1);
        }

        string Clock() => $"{(int)stageTime:00}:{(int)(stageTime % 1 * 60):00}";

        void MapSpot(string label, float x, float y, Action click)
        {
            var spot = Box(content, label, x, y, 104, 45);
            var buttonSurface = spot.gameObject.AddComponent<Image>();
            buttonSurface.color = Color.clear;
            Hit(buttonSurface, click);
            var title = Label(spot, label, 0, 4, 104, 32, 16, TextAlignmentOptions.Center, bold: true);
            title.outlineColor = new Color32(31, 29, 25, 255);
            title.outlineWidth = .28f;
        }

        void Teaching() => Places("教学楼", "teaching",
            ("普通教室", "Classroom", false), ("教学楼走廊", "adv_corridor-00-00", false), ("屋顶", "adv_rooftop-00-00", false));

        void Practice() => Places("训练区", "practice",
            ("舞蹈练习室", "lesson_danceroom-00-00", true), ("声乐练习室", "lesson_vocalroom-00-00", true),
            ("形象练习室", "lesson_visualroom-00-00", true), ("训练室", "adv_trainingroom-00-00", true));

        void SceneList() => Places("场景卡片", null,
            ("校园中庭", "adv_courtyard-00-00", false), ("樱花庭院", "adv_schoolgarden-00-00", false),
            ("屋顶", "adv_rooftop-00-00", false), ("舞蹈练习室", "lesson_danceroom-00-00", true),
            ("声乐练习室", "lesson_vocalroom-00-00", true));

        void Places(string title, string illustration, params (string title, string key, bool actor)[] places)
        {
            float top = illustration == null ? 56 : 295;
            Sheet(title, top + places.Length * 48 + 12);
            if (illustration != null) Picture(modal, illustration, 16, 54, 330, 229);
            for (int index = 0; index < places.Length; index++)
            {
                var site = places[index];
                Control(modal, site.title, 16, top + 48 * index, 330, 41,
                    () => OpenScene(site.title, site.key, site.actor), false, 15);
                if (site.actor) Picture(modal, "portrait-fktn", 25, top + 48 * index + 6, 29, 29);
            }
        }

        void ShowSettings()
        {
            SetPage(2, "wall");
            Label(content, "设置", 16, 25, 260, 51, 28, TextAlignmentOptions.MidlineLeft, bold: true);
            Control(content, liquid ? "液态玻璃 · 开启" : "液态玻璃 · 关闭", 15, 105, 360, 52,
                () => { liquid = !liquid; ShowSettings(); }, true, 16);
            Control(content, AudioListener.volume > 0 ? "声音 · 开启" : "声音 · 静音", 15, 170, 360, 52,
                () => { AudioListener.volume = AudioListener.volume > 0 ? 0 : 1; ShowSettings(); }, false, 16);
            Navigation(2);
        }

        void Navigation(int active)
        {
            var nav = Box(content, "Bottom navigation", 13, 786, 364, 51);
            Glass(nav, 27);
            var tabs = new (string icon, string text, Action view)[]
                { ("chat", "会话", ShowConversations), ("world", "世界", ShowMap), ("settings", "设置", ShowSettings) };
            for (int index = 0; index < tabs.Length; index++)
            {
                var item = tabs[index];
                var button = Box(nav, item.text, 4 + index * 119, 3, 118, 45);
                Hit(Glass(button, 25, index == active, clear: index != active), item.view);
                Picture(button, "icon-" + item.icon, 46, 3, 25, 25);
                Label(button, item.text, 0, 25, 118, 17, 11.5f, TextAlignmentOptions.Center, bold: index == active);
            }
        }

        void OpenScene(string title, string place, bool withActor)
        {
            if (busy || inScene) return;
            StartCoroutine(LoadScene(title, place, withActor));
        }

        IEnumerator LoadScene(string title, string place, bool withActor)
        {
            busy = true;
            SceneKey(place, out string slug, out string period);
            inScene = true;
            sceneTitle = title;
            scenePeriod = period == "evening" ? "黄昏" : period == "night" ? "夜晚" : "午间";
            SetPage(4);
            Control(content, "正在进入场景…", 92, 397, 206, 45, null, false, 15);
            yield return null;
            var request = Resources.LoadAsync<GameObject>("Showcase/Exploration/" + slug);
            yield return request;
            if (request.asset is not GameObject prefab || !app.EnterExplorationPlace(
                    place == "Classroom" ? "classroom" : place, slug, period, prefab))
            {
                busy = false;
                inScene = false;
                ShowMap();
                Sheet("场景暂时无法加载", 120);
                yield break;
            }
            app.BeginExploration(actorPresent: false);
            encounter = gameObject.AddComponent<ShowcaseEncounterPresentation>();
            encounter.Initialize(null, liquid, true, new StoryGlassSettings(), slug);
            encounter.ActorTapped = _ => BeginTalk();
            if (withActor)
                yield return encounter.LoadActor("fktn", "fktn-casl-0000", error =>
                {
                    if (error != null) Debug.LogError(error);
                });
            busy = false;
            ShowRoom();
            Debug.Log($"DESKTOP_PREVIEW_SCENE {slug} actor={encounter.CharacterId ?? "none"}");
        }

        void SceneKey(string place, out string slug, out string period)
        {
            period = stageTime >= 19 ? "night" : stageTime >= 15.75f ? "evening" : "noon";
            if (place.StartsWith("lesson_", StringComparison.Ordinal) || place == "adv_trainingroom-00-00" ||
                place == "adv_ground-00-00") period = "noon";
            if (place == "adv_courtyard-00-00" && period == "night") period = "evening";
            if (place == "adv_corridor-00-00" && period == "evening") period = "noon";
            slug = place == "Classroom" ? "Classroom" + char.ToUpperInvariant(period[0]) + period.Substring(1) : place + "-" + period;
        }

        void ShowRoom()
        {
            SetPage(4);
            if (encounter != null)
                StoryCaptionGlass.SetCamera(app.viewerCamera);
            IconButton(content, "back", 12, 24, 41, LeaveScene);
            var title = Box(content, "Location", 62, 19, 129, 52);
            Glass(title, 21);
            Label(title, sceneTitle, 7, 4, 115, 24, 17, TextAlignmentOptions.Center, bold: true);
            Label(title, scenePeriod, 7, 29, 115, 18, 11, TextAlignmentOptions.Center);
            roomStatus = Label(Box(content, "Movement hint", 14, 780, 362, 42),
                encounter?.CharacterId == null ? "这里暂时没人 · WASD 移动" : "点击地面或 WASD 移动 · 拖动转向",
                9, 0, 344, 42, 13, TextAlignmentOptions.Center);
            Glass(roomStatus.transform.parent.GetComponent<RectTransform>(), 20).transform.SetAsFirstSibling();
            roomAction = Control(content, "搭话 · 藤田琴音", 15, 773, 360, 46, BeginTalk, true, 15);
            bool near = encounter?.IsNear == true;
            roomAction.gameObject.SetActive(near);
            roomStatus.transform.parent.gameObject.SetActive(!near);
        }

        void BeginTalk()
        {
            if (encounter == null || !encounter.Begin(null, "fktn")) return;
            app.SetExplorationStick(false, Vector2.zero);
            roomAction.gameObject.SetActive(false);
            roomStatus.transform.parent.gameObject.SetActive(false);
            var script = new StoryScript
            {
                ScriptId = "desktop_practice_greeting",
                Title = "练习室",
                EntryNodeId = "greeting",
                Source = new StorySource { Type = "generated" },
                Actors = new List<StoryActor>
                    { new() { SlotId = "fktn", CharacterId = "fktn", OutfitId = "fktn-casl-0000" } },
                Nodes = new List<StoryNode>
                {
                    new() { NodeId = "greeting", Type = "dialogue", SpeakerSlotId = "fktn",
                        OriginalSpeakerName = "藤田琴音", Text = "制作人，你来啦♪ 我刚练完一小段。", NextNodeId = "end", DurationSeconds = 3.5 },
                    new() { NodeId = "end", Type = "end", SourceTimeSeconds = 3.5 }
                },
                Edges = new List<StoryEdge> { new() { FromNodeId = "greeting", ToNodeId = "end" } }
            };
            encounter.Play(script, null, _ => Debug.Log("DESKTOP_PREVIEW_DIALOGUE"), _ => { }, (state, error) =>
            {
                if (error != null) Debug.LogError(error);
                encounter.HideCaption();
                encounter.SetWaitingForInput(true);
                var reply = Control(content, "辛苦了，休息一下吧", 18, 767, 354, 48, CloseTalk, false, 15);
                reply.gameObject.name = "Reply and return";
            });
            IconButton(content, "close", 337, 24, 40, CloseTalk).gameObject.name = "End conversation";
        }

        void CloseTalk()
        {
            encounter?.End();
            ShowRoom();
        }

        void LeaveScene()
        {
            returnToMap = true;
            SceneManager.LoadScene(SceneManager.GetActiveScene().buildIndex);
        }

        void Sheet(string title, float height)
        {
            CloseSheet();
            // The overlay samples the same backing texture as the rest of the page.
            var overlay = Box(content, "Sheet backdrop", 0, 0, Width, Height);
            modal = overlay;
            var blocker = overlay.gameObject.AddComponent<Image>();
            blocker.color = new Color(0, 0, 0, .26f);
            Hit(blocker, CloseSheet);
            var panel = Box(overlay, "Sheet", 14, (Height - height) / 2, 362, height);
            Glass(panel, 28).raycastTarget = true;
            Label(panel, title, 18, 13, 277, 34, 20, TextAlignmentOptions.MidlineLeft, bold: true);
            IconButton(panel, "close", 312, 11, 37, CloseSheet);
            modal = panel;
        }

        void CloseSheet()
        {
            if (modal == null) return;
            var backdrop = modal.parent.gameObject;
            backdrop.SetActive(false);
            Destroy(backdrop);
            modal = null;
        }

        Image Glass(RectTransform rect, float radius, bool selected = false, bool clear = false)
        {
            var image = rect.gameObject.GetComponent<Image>() ?? rect.gameObject.AddComponent<Image>();
            image.raycastTarget = false;
            if (clear)
            {
                image.color = Color.clear;
                return image;
            }
            var material = StoryCaptionGlass.CreateDialogue(liquid, true);
            if (material == null)
            {
                image.color = new Color(.12f, .11f, .16f, .88f);
                return image;
            }
            material.SetFloat("_RadiusFraction", radius / Width);
            material.SetVector("_GlassLens", new Vector4(radius, 16, selected ? 26 : 18, 1));
            material.SetVector("_GlassFinish", new Vector4(0, 0, selected ? .55f : .30f, 1));
            if (selected) material.SetColor("_GlassTint", new Color(.33f, .29f, .38f, .58f));
            StoryCaptionGlass.ApplySurfaceSettings(material, new StoryGlassSettings());
            image.material = material;
            materials.Add(material);
            return image;
        }

        Button Control(RectTransform parent, string label, float x, float y, float w, float h, Action click,
            bool selected, float size)
        {
            var row = Box(parent, label, x, y, w, h);
            var surface = Glass(row, Mathf.Min(22, h / 2), selected);
            var button = Hit(surface, click);
            Label(row, label, 5, 0, w - 10, h, size, TextAlignmentOptions.Center, bold: selected);
            return button;
        }

        Button IconButton(RectTransform parent, string icon, float x, float y, float size, Action click)
        {
            var rect = Box(parent, icon, x, y, size, size);
            var button = Hit(Glass(rect, size / 2), click);
            Picture(rect, "icon-" + icon, size * .2f, size * .2f, size * .6f, size * .6f);
            return button;
        }

        static Button Hit(Image surface, Action click)
        {
            var button = surface.gameObject.AddComponent<Button>();
            surface.raycastTarget = true;
            button.targetGraphic = surface;
            if (click != null) button.onClick.AddListener(() => click());
            return button;
        }

        static ScrollRect Scroll(RectTransform parent, float x, float y, float width, float height, out RectTransform list)
        {
            var viewport = Box(parent, "Scroll viewport", x, y, width, height);
            viewport.gameObject.AddComponent<RectMask2D>();
            var input = viewport.gameObject.AddComponent<Image>();
            input.color = Color.clear;
            list = Box(viewport, "Scroll content", 0, 0, width, height);
            var scroll = viewport.gameObject.AddComponent<ScrollRect>();
            scroll.viewport = viewport;
            scroll.content = list;
            scroll.horizontal = false;
            scroll.movementType = ScrollRect.MovementType.Clamped;
            scroll.scrollSensitivity = 36;
            return scroll;
        }

        TMP_Text Label(RectTransform parent, string text, float x, float y, float w, float h, float size,
            TextAlignmentOptions align, bool bold = false, Color? color = null)
        {
            var label = Box(parent, "Text", x, y, w, h).gameObject.AddComponent<TextMeshProUGUI>();
            label.font = font;
            label.text = text;
            label.fontSize = size;
            label.color = color ?? TextColor;
            label.alignment = align;
            label.fontStyle = bold ? FontStyles.Bold : FontStyles.Normal;
            label.textWrappingMode = TextWrappingModes.NoWrap;
            label.overflowMode = TextOverflowModes.Truncate;
            label.raycastTarget = false;
            return label;
        }

        static void Picture(RectTransform parent, string key, float x, float y, float w, float h)
        {
            var image = Box(parent, key, x, y, w, h).gameObject.AddComponent<RawImage>();
            image.texture = Resources.Load<Texture2D>(Art + key);
            image.raycastTarget = false;
            if (image.texture == null) image.enabled = false;
        }

        static RectTransform Box(RectTransform parent, string name, float x, float y, float w, float h)
        {
            var rect = new GameObject(name, typeof(RectTransform)).GetComponent<RectTransform>();
            rect.SetParent(parent, false);
            rect.anchorMin = rect.anchorMax = rect.pivot = new Vector2(0, 1);
            rect.anchoredPosition = new Vector2(x, -y);
            rect.sizeDelta = new Vector2(w, h);
            return rect;
        }

        void OnDestroy()
        {
            foreach (var material in materials) Destroy(material);
            DesignSystemMetrics.LogicalWidthOverride = 0;
        }
    }
}
