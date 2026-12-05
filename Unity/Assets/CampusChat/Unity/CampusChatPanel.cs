using System;
using System.Collections.Generic;
using System.Collections;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Campus.Showcase;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;
#if ENABLE_INPUT_SYSTEM
using UnityEngine.InputSystem.UI;
#endif

namespace Campus.Chat
{
    /// <summary>Compact uGUI surface for the server-owned chat, memories and snapshot branches.</summary>
    public sealed class CampusChatPanel : MonoBehaviour
    {
        CampusChatRuntime runtime;TMP_FontAsset font;GameObject canvasObject;
        RectTransform safeArea,modalRoot,panel,body,tabsRoot;
        TextMeshProUGUI pageTitle;UnityEngine.UI.ScrollRect tabsScroll;RectTransform tabsContent,handle,headerRow;
        Canvas uiCanvas;CanvasGroup drawerGroup;ShowcaseApp showcase;TMP_InputField activeInput;
        RectTransform keyboardRecovery,keyboardComposerLabel,usageContainer;UnityEngine.UI.Button recoveryMenu;bool recoveryExpanded;Coroutine focusRoutine,themeScrollRoutine;
        float keyboardInset,baselineScreenHeight;int baselineScreenWidth,transitionVersion;bool desiredOpen,interfaceLocked;
        Vector2 dragStart,dragPosition;bool dragging;
        public bool IsModalOpen=>interfaceLocked;
        public static bool BlocksSceneInput {get;private set;}
        public event Action<bool> ModalOpenChanged;
        string pendingWorkspace;

        public void OpenWorkspace(string selected="settings")
        {
            pendingWorkspace=selected=="chat"||selected=="sessions"||selected=="memory"||selected=="saves"||selected=="analytics"?selected:"settings";
            if(panel!=null)OpenPendingWorkspace();
        }
        void OpenPendingWorkspace()
        {
            if(panel==null||string.IsNullOrEmpty(pendingWorkspace))return;
            var selected=pendingWorkspace;pendingWorkspace=null;
            ShowPage(selected);SetOpen(true);
        }
        UnityEngine.UI.VerticalLayoutGroup panelLayout;UnityEngine.UI.Button launcher;
        RectTransform streamContainer,composerArea;bool pageBuilt,landscape;Vector2 lastSafeSize;
        readonly Dictionary<string,UnityEngine.UI.Button> navigation=new Dictionary<string,UnityEngine.UI.Button>();
        readonly Dictionary<string,string> drafts=new Dictionary<string,string>();
        readonly Dictionary<string,float> chatPositions=new Dictionary<string,float>();
        readonly List<UnityEngine.UI.VerticalLayoutGroup> columns=new List<UnityEngine.UI.VerticalLayoutGroup>();
        readonly List<UnityEngine.UI.HorizontalLayoutGroup> rowsLayout=new List<UnityEngine.UI.HorizontalLayoutGroup>();
        readonly List<UnityEngine.UI.Image> checkmarks=new List<UnityEngine.UI.Image>();
        bool restoreHistoryPosition;float rememberedHistoryPosition;
        bool streamLayoutPending,followStream;int lastScreenHeight;
        Vector2 panelRestPosition;
        Color muted=>DesignSystemTheme.Palette.Muted;
        TextMeshProUGUI status,streamText,historyHint,sessionUsage;TMP_InputField composer;CancellationTokenSource lifetime;
        RectTransform messageRows;UnityEngine.UI.ScrollRect messageScroll;UnityEngine.UI.Button historyMore;
        string page="chat",historyCursor,shownScope,liveTurnId;int pageVersion,historyRequest;bool busy;readonly List<RemoteMessage> history=new List<RemoteMessage>();
        
        async void Start()
        {
            runtime=GetComponent<CampusChatRuntime>();if(runtime==null)return;lifetime=new CancellationTokenSource();
            await runtime.Ready;if(this==null || lifetime.IsCancellationRequested)return;
            font=Resources.Load<TMP_FontAsset>("ShowcaseUIFont")??TMP_Settings.defaultFontAsset;Build();DesignSystemTheme.Changed+=OnThemeChanged;
            runtime.ChatChanged+=OnChat;runtime.RemoteChanged+=RefreshStatus;runtime.IntegrationError+=OnError;RefreshStatus();
        }
        void Build()
        {
            canvasObject=new GameObject("CampusChatUI",typeof(RectTransform),typeof(Canvas),typeof(UnityEngine.UI.CanvasScaler),typeof(UnityEngine.UI.GraphicRaycaster));
            uiCanvas=canvasObject.GetComponent<Canvas>();uiCanvas.renderMode=RenderMode.ScreenSpaceOverlay;uiCanvas.sortingOrder=30;
            DesignSystemMetrics.ConfigureCanvas(uiCanvas);showcase=FindFirstObjectByType<ShowcaseApp>();
            safeArea=Rect("SafeArea",canvasObject.transform);Stretch(safeArea);safeArea.gameObject.AddComponent<ShowcaseSafeArea>();
            launcher=Button(safeArea,"ChatLauncher","对话与记忆",()=>SetOpen(!desiredOpen));
            launcher.gameObject.SetActive(false);
            var launchRect=(RectTransform)launcher.transform;launchRect.anchorMin=launchRect.anchorMax=new Vector2(1,1);launchRect.pivot=Vector2.one;launchRect.sizeDelta=new Vector2(128,48);
            modalRoot=Rect("ConversationWorkspace",safeArea);Stretch(modalRoot);
            var backdrop=Panel("Backdrop",modalRoot,new Color(.025f,.025f,.035f,.65f));Stretch(backdrop);
            backdrop.GetComponent<UnityEngine.UI.Image>().raycastTarget=true;
            // This form backdrop consumes input and may dismiss the keyboard; it never closes the form.
            AddEvent(backdrop.gameObject,EventTriggerType.PointerClick,_=>DismissKeyboard());
            panel=Surface("ChatPanel",modalRoot,DesignSurfaceRole.Panel);panel.GetComponent<UnityEngine.UI.Image>().raycastTarget=true;
            drawerGroup=panel.gameObject.AddComponent<CanvasGroup>();drawerGroup.alpha=0;panelLayout=Column(panel,8,16);
            handle=Rect("DrawerHandleArea",panel);Height(handle.gameObject,12);
            var grip=Surface("DragHandle",handle,DesignSurfaceRole.Divider);grip.anchorMin=grip.anchorMax=new Vector2(.5f,.5f);grip.sizeDelta=new Vector2(36,4);
            // The whole header provides a 48dp drag target; the visible handle stays 36×4dp.
            headerRow=Row("Header",panel,48);var dragTarget=headerRow.gameObject.AddComponent<UnityEngine.UI.Image>();dragTarget.color=Color.clear;dragTarget.raycastTarget=true;
            pageTitle=Text(headerRow,"Title","对话",32);DesignSystemTheme.BindText(pageTitle,DesignTextRole.Display);pageTitle.alignment=TextAlignmentOptions.MidlineLeft;Flex(pageTitle.gameObject,1);
            var theme=Button(headerRow,"CycleTheme","风格",()=>DesignSystemTheme.Cycle(),"ghost");FixedWidth(theme.gameObject,64);
            var close=Button(headerRow,"Close","关闭",()=>SetOpen(false),"ghost");FixedWidth(close.gameObject,64);
            AddEvent(headerRow.gameObject,EventTriggerType.BeginDrag,BeginDrawerDrag);AddEvent(headerRow.gameObject,EventTriggerType.Drag,DragDrawer);AddEvent(headerRow.gameObject,EventTriggerType.EndDrag,EndDrawerDrag);
            status=Text(panel,"ConnectionStatus","尚未连接",12);Height(status.gameObject,36);DesignSystemTheme.BindText(status,DesignTextRole.Muted);
            BuildTabs();Divider(panel,"WorkspaceRule");body=Rect("Body",panel);Flex(body.gameObject,1,true);
            baselineScreenHeight=Screen.height;baselineScreenWidth=Screen.width;lastScreenHeight=Screen.height;
            EnsureEventSystem();ApplyResponsiveLayout();modalRoot.gameObject.SetActive(false);
        }
        void BuildTabs()
        {
            tabsRoot=Rect("WorkspaceTabs",panel);Height(tabsRoot.gameObject,48);
            tabsScroll=tabsRoot.gameObject.AddComponent<UnityEngine.UI.ScrollRect>();tabsScroll.horizontal=true;tabsScroll.vertical=false;
            tabsScroll.movementType=UnityEngine.UI.ScrollRect.MovementType.Elastic;tabsScroll.elasticity=.12f;tabsScroll.decelerationRate=.135f;
            var viewport=Panel("Viewport",tabsRoot,Color.white);Stretch(viewport);viewport.gameObject.AddComponent<UnityEngine.UI.Mask>().showMaskGraphic=false;viewport.GetComponent<UnityEngine.UI.Image>().raycastTarget=true;
            tabsContent=Rect("Content",viewport);tabsContent.anchorMin=Vector2.zero;tabsContent.anchorMax=new Vector2(0,1);tabsContent.pivot=new Vector2(0,.5f);tabsContent.sizeDelta=new Vector2(448,0);
            var layout=tabsContent.gameObject.AddComponent<UnityEngine.UI.HorizontalLayoutGroup>();layout.spacing=8;layout.childControlWidth=layout.childControlHeight=true;layout.childForceExpandWidth=false;layout.childForceExpandHeight=true;
            tabsScroll.content=tabsContent;tabsScroll.viewport=viewport;
            string[] ids={"chat","sessions","memory","saves","analytics","settings"};string[] labels={"对话","会话","记忆","快照","用量","连接"};
            for(int i=0;i<ids.Length;i++){string id=ids[i];navigation[id]=Button(tabsContent,"Tab_"+id,labels[i],()=>ShowPage(id),"ghost");FixedWidth(navigation[id].gameObject,68);}
        }
        void SetOpen(bool open)
        {
            if(modalRoot==null||desiredOpen==open&&(!open||modalRoot.gameObject.activeSelf))return;
            int version=++transitionVersion;desiredOpen=open;
            if(open)
            {
                modalRoot.gameObject.SetActive(true);SetInterfaceLock(true);
                if(!pageBuilt||shownScope!=CurrentScope())ShowPage(page);ApplyResponsiveLayout();
                DesignSystemMotion.Show(panel,drawerGroup,new Vector2(0,-32),true);
            }
            else
            {
                SaveChatPosition();DismissKeyboard();drawerGroup.interactable=false;
                float exitTravel=Mathf.Max(32,panelRestPosition.y-panel.anchoredPosition.y+32);
                DesignSystemMotion.Show(panel,drawerGroup,new Vector2(0,-exitTravel),false,()=>
                {
                    if(this==null||version!=transitionVersion||desiredOpen)return;
                    modalRoot.gameObject.SetActive(false);SetInterfaceLock(false);
                });
            }
        }
        void SetInterfaceLock(bool value)
        {
            if(interfaceLocked==value)return;interfaceLocked=value;BlocksSceneInput=value;
            if(showcase==null)showcase=FindFirstObjectByType<ShowcaseApp>();
            showcase?.SetInterfaceBlocked(this,value);if(!value)showcase?.SetPresentationCenter(.5f);ModalOpenChanged?.Invoke(value);
        }
        void BeginDrawerDrag(BaseEventData data)
        {
            if(!desiredOpen||!(data is PointerEventData pointer))return;
            DesignSystemMotion.Stop(panel);drawerGroup.alpha=1;
            dragging=true;dragStart=pointer.position;dragPosition=panel.anchoredPosition;
        }
        void DragDrawer(BaseEventData data)
        {
            if(!dragging||!(data is PointerEventData pointer))return;
            float distance=Mathf.Max(0,(dragStart.y-pointer.position.y)/Mathf.Max(.001f,uiCanvas.scaleFactor));
            panel.anchoredPosition=dragPosition+Vector2.down*distance;
        }
        void EndDrawerDrag(BaseEventData data)
        {
            if(!dragging)return;dragging=false;
            float distance=Mathf.Max(0,dragPosition.y-panel.anchoredPosition.y);
            if(distance>Mathf.Min(120,panel.rect.height*.22f))SetOpen(false);
            else DesignSystemMotion.Show(panel,drawerGroup,new Vector2(0,-Mathf.Min(distance,32)),true);
        }
        string CurrentScope()=>(runtime.CurrentCharacter?.CharacterId??"")+":"+(runtime.ActiveBranch?.Id??"");
        void SaveChatPosition()
        {
            if(page!="chat"||!pageBuilt)return;
            if(composer!=null)drafts[shownScope]=composer.text;
            if(messageScroll!=null)chatPositions[shownScope]=messageScroll.verticalNormalizedPosition;
        }
        void Update()
        {
            if(uiCanvas==null||safeArea==null)return;
            OpenPendingWorkspace();
            if(baselineScreenWidth!=Screen.width||lastScreenHeight!=Screen.height)
            {
                bool rotated=baselineScreenWidth!=Screen.width;baselineScreenWidth=Screen.width;lastScreenHeight=Screen.height;
                if(rotated)baselineScreenHeight=Screen.height;DesignSystemMetrics.ConfigureCanvas(uiCanvas);
            }
            if(activeInput==null&&!TouchScreenKeyboard.visible)baselineScreenHeight=Mathf.Max(baselineScreenHeight,Screen.height);
            float inset=DesignSystemMetrics.KeyboardInset(uiCanvas,baselineScreenHeight);
            bool keyboardChanged=Mathf.Abs(keyboardInset-inset)>1;
            if(keyboardChanged)keyboardInset=inset;
            if((lastSafeSize-safeArea.rect.size).sqrMagnitude>.5f||keyboardChanged)
            {
                ApplyResponsiveLayout();if(activeInput!=null)ScheduleFocus(activeInput);
            }
            if(streamLayoutPending&&messageScroll!=null)
            {
                streamLayoutPending=false;Canvas.ForceUpdateCanvases();
                UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(messageScroll.content);
                if(followStream)messageScroll.verticalNormalizedPosition=0;
            }
        }
        void OnThemeChanged()
        {
            if(panel==null)return;
            // Reflow in place: preserve every input object, selection and scroll offset.
            var scrollers=panel.GetComponentsInChildren<UnityEngine.UI.ScrollRect>(true);
            var positions=scrollers.Select(scroll=>scroll.normalizedPosition).ToArray();
            ApplyResponsiveLayout();
            foreach(var scroll in scrollers)
                if(scroll.content!=null)UnityEngine.UI.LayoutRebuilder.MarkLayoutForRebuild(scroll.content);
            if(themeScrollRoutine!=null)StopCoroutine(themeScrollRoutine);
            if(isActiveAndEnabled)themeScrollRoutine=StartCoroutine(RestoreThemeScroll(scrollers,positions));
        }
        IEnumerator RestoreThemeScroll(UnityEngine.UI.ScrollRect[] scrollers,Vector2[] positions)
        {
            // Every binding receives the same theme event; restore after all font changes.
            yield return null;Canvas.ForceUpdateCanvases();
            for(int i=0;i<scrollers.Length;i++)if(scrollers[i]!=null)scrollers[i].normalizedPosition=positions[i];
            themeScrollRoutine=null;
        }
        void ApplyResponsiveLayout()
        {
            if(panel==null||safeArea==null)return;
            if(dragging){dragging=false;panel.anchoredPosition=panelRestPosition;}
            var motion=panel.GetComponent<DesignSystemMotion>();
            if(motion!=null&&motion.IsRunning)panel.anchoredPosition=panelRestPosition;
            lastSafeSize=safeArea.rect.size;landscape=lastSafeSize.x>lastSafeSize.y*1.1f;
            bool keyboard=keyboardInset>1||activeInput!=null&&TouchScreenKeyboard.visible;
            float width=landscape?Mathf.Min(540,lastSafeSize.x*.72f):lastSafeSize.x;
            panel.anchorMin=landscape?new Vector2(Mathf.Max(0,1-width/Mathf.Max(1,lastSafeSize.x)),0):Vector2.zero;
            panel.anchorMax=new Vector2(1,landscape||keyboard?1:.8f);panel.pivot=new Vector2(1,0);
            if(desiredOpen)showcase?.SetPresentationCenter(landscape?panel.anchorMin.x*.5f:.5f);
            panel.offsetMin=new Vector2(landscape?8:0,keyboardInset);panel.offsetMax=new Vector2(0,0);
            panelLayout.padding=new RectOffset(16,16,8,16);panelLayout.spacing=8;
            var launchRect=(RectTransform)launcher.transform;launchRect.anchoredPosition=new Vector2(-16,-76);
            status.gameObject.SetActive(!keyboard&&!landscape);tabsRoot.gameObject.SetActive(!keyboard);handle.gameObject.SetActive(!keyboard&&!landscape);
            headerRow.gameObject.SetActive(!keyboard||lastSafeSize.y-keyboardInset>=300);
            if(usageContainer!=null)usageContainer.gameObject.SetActive(!keyboard&&!landscape);
            if(keyboardRecovery!=null)keyboardRecovery.gameObject.SetActive(!keyboard&&(!landscape||recoveryExpanded));
            if(recoveryMenu!=null)recoveryMenu.gameObject.SetActive(landscape&&!keyboard);
            if(keyboardComposerLabel!=null)keyboardComposerLabel.gameObject.SetActive(!keyboard&&!landscape);
            if(composer!=null)Height(composer.gameObject,keyboard||landscape?56:72);
            foreach(var layout in columns.Where(x=>x!=null&&x!=panelLayout))layout.spacing=8;
            foreach(var layout in rowsLayout.Where(x=>x!=null))layout.spacing=8;
            foreach(var item in navigation)DesignSystemTheme.SetSelected(item.Value,item.Key==page);
            foreach(var input in panel.GetComponentsInChildren<TMP_InputField>(true))
            {
                input.pointSize=16;if(input.textComponent!=null)input.textComponent.fontSize=16;
                if(input.placeholder is TMP_Text placeholder)placeholder.fontSize=16;
            }
            checkmarks.RemoveAll(x=>x==null);foreach(var mark in checkmarks)mark.color=DesignSystemTheme.Palette.Accent;
            panelRestPosition=panel.anchoredPosition;DesignSystemMotion.CaptureRest(panel);
            UnityEngine.UI.LayoutRebuilder.MarkLayoutForRebuild(panel);
        }
        void ShowPage(string selected)
        {
            if(themeScrollRoutine!=null){StopCoroutine(themeScrollRoutine);themeScrollRoutine=null;}
            SaveChatPosition();page=selected;shownScope=CurrentScope();pageVersion++;pageBuilt=true;
            foreach(Transform child in body){child.gameObject.SetActive(false);Destroy(child.gameObject);}
            streamText=null;streamContainer=null;composer=null;composerArea=null;keyboardRecovery=null;keyboardComposerLabel=null;usageContainer=null;recoveryMenu=null;recoveryExpanded=false;activeInput=null;messageRows=null;historyHint=null;messageScroll=null;historyMore=null;liveTurnId=null;sessionUsage=null;
            columns.RemoveAll(x=>x==null);rowsLayout.RemoveAll(x=>x==null);
            string[] ids={"chat","sessions","memory","saves","analytics","settings"};string[] labels={"对话","会话档案","长期记忆","时间线快照","用量与费用","服务连接"};
            int index=Array.IndexOf(ids,selected);if(index<0)index=0;
            pageTitle.text=labels[index];if(tabsScroll!=null)tabsScroll.horizontalNormalizedPosition=index/5f;
            var column=Rect("Page_"+selected,body);Stretch(column);Column(column,12);
            if(selected=="settings")BuildSettings(column);
            else if(selected=="chat")BuildChat(column);
            else if(selected=="memory")BuildMemory(column);
            else if(selected=="sessions")BuildSessions(column);
            else if(selected=="analytics")BuildAnalytics(column);
            else BuildSnapshots(column);
            ApplyResponsiveLayout();
            Canvas.ForceUpdateCanvases();UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(tabsContent);
            tabsScroll.StopMovement();tabsScroll.horizontalNormalizedPosition=index/5f;
        }
        void BuildSettings(RectTransform parent)
        {
            var content=Scroll(parent,"SettingsScroll");var config=runtime.Configuration.RemoteMemory;
            TextBlock(content,"SettingsIntro","连接你的聊天服务，继续同一个角色的故事。",25,muted);
            var server=Section(content,"ServerSettings","01 / SERVICE","聊天与记忆服务");
            TextBlock(server,"AddressLabel","服务地址",22);
            var address=Input(server,"BackendAddress","https://你的服务地址",76,false);address.text=config.BaseUrl;
#if UNITY_EDITOR
            if(string.IsNullOrEmpty(address.text))address.text="http://127.0.0.1:8081";
#endif
            TextBlock(server,"AddressHelp",Application.platform==RuntimePlatform.Android?"手机请填写电脑的局域网地址或 HTTPS 服务地址。":"仅点击连接后发起请求。",21,muted);
            var token=Input(server,"SessionToken","会话 token；留空保留已保存值",76,false);token.contentType=TMP_InputField.ContentType.Password;
            Button(server,"RevealToken","显示 token",()=>{bool reveal=token.contentType==TMP_InputField.ContentType.Password;token.contentType=reveal?TMP_InputField.ContentType.Standard:TMP_InputField.ContentType.Password;token.ForceLabelUpdate();},"ghost");
            var mock=Toggle(server,"MockMode","预期为测试后端（mock）",config.ExpectMock);
            var development=Toggle(server,"DevelopmentHttp","允许本机 / 局域网开发 HTTP",config.AllowDevelopmentHttp || Application.isEditor);
            TextBlock(server,"MockHelp","测试标志只核对后端模式，不会切换服务模型。测试结果不能证明真实记忆效果。",21,muted);
            var connection=Row("ConnectionActions",server,64);
            Button(connection,"ConnectBackend","保存并连接  →",()=>Run(async()=>{await runtime.ConfigureBackendAsync(address.text,token.text,mock.isOn,development.isOn,lifetime.Token);token.text="";await runtime.ConnectBackendAsync(lifetime.Token);ShowPage("chat");}),"primary");
            Button(connection,"DisconnectBackend","断开连接",()=>{runtime.DisconnectBackend();RefreshStatus();},"ghost");
            var language=Section(content,"LanguageSettings","02 / LANGUAGE","角色的表达方式");
            var languages=runtime.Configuration.RemoteMemory.Languages;
            TextBlock(language,"ReplyLabel","角色回复语言",21,muted);var reply=Input(language,"ReplyLanguage","zh-CN / ja / en",64,false);reply.text=languages.Reply;
            TextBlock(language,"NarrationLabel","旁白语言",21,muted);var narration=Input(language,"NarrationLanguage","zh-CN / ja / en",64,false);narration.text=languages.Narration;
            TextBlock(language,"TranslationLabel","译文语言",21,muted);var translation=Input(language,"TranslationLanguage","none / zh-CN / ja / en",64,false);translation.text=languages.Translation;
            Button(language,"ApplyLanguages","应用到当前分支",()=>Run(()=>runtime.SetLanguagesAsync(new LanguageSettings{Reply=reply.text,Narration=narration.text,Translation=translation.text},lifetime.Token)),"primary");
            TextBlock(content,"LegacyInfo","原有本地存档保留为归档；不会自动上传，也不会参与新后端回复。",21,muted);
        }
        void BuildChat(RectTransform parent)
        {
            if(runtime.HasCapability("analytics"))
            {
                var usage=Surface("SessionMetrics",parent,DesignSurfaceRole.Inset);usageContainer=usage;Column(usage,8,8);
                sessionUsage=TextBlock(usage,"SessionUsage","正在读取会话用量…",20,muted);
                Run(()=>RefreshUsagePreview(pageVersion),true);
            }
            var content=Scroll(parent,"Messages");int version=pageVersion;history.Clear();historyCursor=null;
            restoreHistoryPosition=chatPositions.TryGetValue(shownScope,out rememberedHistoryPosition);
            var hint=TextBlock(content,"EmptyHistory",runtime.IsConnected?"正在读取当前分支…":"还没有开始。\n在“连接”中配置服务，然后写下第一句话。",26,muted);
            historyHint=hint;messageScroll=content.GetComponentInParent<UnityEngine.UI.ScrollRect>();
            var rows=Rect("MessageRows",content);Column(rows,20);messageRows=rows;
            streamContainer=Card(content,"LiveResponse");
            var liveHeading=TextBlock(streamContainer,"LiveSpeaker",runtime.CurrentCharacter?.DisplayName??"角色",20);DesignSystemTheme.BindText(liveHeading,DesignTextRole.Accent);
            streamText=TextBlock(streamContainer,"LiveReply","",27);streamContainer.gameObject.SetActive(false);
            var loadMore=Button(content,"MoreHistory","更早的对话  ↑",()=>Run(()=>LoadMessages(rows,hint,version,true)),"ghost");loadMore.interactable=runtime.ActiveBranch!=null;historyMore=loadMore;
            if(runtime.ActiveBranch!=null)Run(()=>LoadMessages(rows,hint,version,false),true);
            Divider(parent,"ComposerRule");composerArea=Rect("Composer",parent);Column(composerArea,9);
            var composeLabel=TextBlock(composerArea,"ComposerLabel","写给 "+(runtime.CurrentCharacter?.DisplayName??"角色"),18);DesignSystemTheme.BindText(composeLabel,DesignTextRole.Body);keyboardComposerLabel=composeLabel.rectTransform;
            composer=Input(composerArea,"MessageInput","说点什么…",116,true);
            if(drafts.TryGetValue(shownScope,out var draft))composer.SetTextWithoutNotify(draft);
            var input=composer;string scope=shownScope;input.onValueChanged.AddListener(value=>drafts[scope]=value);
            var controls=Row("ChatActions",composerArea,60);
            Button(controls,"SendMessage","发送  →",()=>Run(()=>SendDraft(input,scope)),"primary");
            Button(controls,"CancelMessage","停止生成",()=>Run(()=>runtime.CancelRemoteAsync(lifetime.Token),true));
            recoveryMenu=Button(controls,"MoreChatActions","更多",()=>{recoveryExpanded=!recoveryExpanded;ApplyResponsiveLayout();},"ghost");
            var recovery=Row("RecoveryActions",composerArea,50);keyboardRecovery=recovery;
            Button(recovery,"ResumeMessage","恢复请求",()=>Run(async()=>{await runtime.ResumeRemoteAsync(lifetime.Token);}),"ghost");
            Button(recovery,"RetryMessage","重试失败轮",()=>Run(async()=>{await runtime.RetryAsync(lifetime.Token);}),"ghost");
            Button(recovery,"ReplaySpeech","重播语音",()=>Run(()=>runtime.ReplayAsync(lifetime.Token)),"ghost");
        }
        async Task SendDraft(TMP_InputField input,string scope)
        {
            string text=input.text;if(string.IsNullOrWhiteSpace(text))return;
            var request=runtime.SendAsync(text,ct:lifetime.Token);input.SetTextWithoutNotify("");drafts[scope]="";DismissKeyboard();
            try{await request;}
            catch
            {
                if(!drafts.TryGetValue(scope,out var current)||string.IsNullOrEmpty(current))
                {
                    drafts[scope]=text;if(input!=null&&string.IsNullOrEmpty(input.text))input.SetTextWithoutNotify(text);
                }
                throw;
            }
        }
        async Task LoadMessages(RectTransform rows,TextMeshProUGUI hint,int version,bool more,string finishedTurn=null)
        {
            if(runtime.ActiveBranch==null || more && string.IsNullOrEmpty(historyCursor))return;var branch=runtime.ActiveBranch.Id;int request=++historyRequest;
            var result=await runtime.RemoteApi.MessagesAsync(branch,more?historyCursor:null,lifetime.Token);
            if(this==null || version!=pageVersion || request!=historyRequest || runtime.ActiveBranch?.Id!=branch || rows==null)return;
            bool initial=history.Count==0;float position=messageScroll!=null?messageScroll.verticalNormalizedPosition:1;
            foreach(var item in result.Items){int index=history.FindIndex(m=>m.Id==item.Id);if(index>=0)history[index]=item;else history.Add(item);}
            if(initial || more)historyCursor=result.NextCursor;
            hint.text=history.Count==0?"当前分支还没有消息。":"";hint.gameObject.SetActive(history.Count==0);
            if(historyMore!=null)historyMore.gameObject.SetActive(!string.IsNullOrEmpty(historyCursor));
            foreach(Transform child in rows){child.gameObject.SetActive(false);Destroy(child.gameObject);}
            foreach(var message in history.OrderBy(m=>m.TurnSeq).ThenBy(m=>m.Ordinal).ThenBy(m=>m.Id,StringComparer.Ordinal)) {
                var who=message.Role=="user"?"你":runtime.CurrentCharacter?.DisplayName??"角色";
                string turnStatus=message.TurnStatus??message.Status;
                MessageCard(rows,message,who,turnStatus);
            }
            if(finishedTurn!=null && liveTurnId==finishedTurn && streamText!=null){streamText.text="";if(streamContainer!=null)streamContainer.gameObject.SetActive(false);}
            Canvas.ForceUpdateCanvases();UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(rows);
            if(messageScroll!=null){UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(messageScroll.content);messageScroll.verticalNormalizedPosition=initial?(restoreHistoryPosition?rememberedHistoryPosition:0):position<=.05f?0:position;restoreHistoryPosition=false;}
        }
        void OnChat(ChatEvent evt)
        {
            if(page!="chat" || streamText==null)return;
            followStream=messageScroll==null||messageScroll.verticalNormalizedPosition<=.05f;streamLayoutPending=true;
            liveTurnId=evt.TurnId;
            if(streamContainer!=null)streamContainer.gameObject.SetActive(true);streamText.gameObject.SetActive(true);
            if(evt.Kind=="started")streamText.text="正在回复…";
            if(evt.Kind=="reconnecting")streamText.text+="\n[网络中断，正在恢复原请求…]";
            if(evt.Segments!=null)streamText.text=string.Join("\n",evt.Segments.Select(s=>s.Text));
            if(evt.Kind=="finished" && evt.Status!="complete")streamText.text+="\n["+evt.Status+"]";
            if((evt.Kind=="started" || evt.Kind=="finished") && messageRows!=null && historyHint!=null) {
                var rows=messageRows;var hint=historyHint;int version=pageVersion;var finished=evt.Kind=="finished"?evt.TurnId:null;
                Run(()=>LoadMessages(rows,hint,version,false,finished),true);
            }
            if(evt.Kind=="finished" && sessionUsage!=null)Run(()=>RefreshUsagePreview(pageVersion),true);
        }
        void BuildSessions(RectTransform parent)
        {
            var content=Scroll(parent,"Sessions");int version=pageVersion;
            TextBlock(content,"SessionCharacter","与 "+(runtime.CurrentCharacter?.DisplayName??"未选择角色")+" 的对话档案",26,muted);
            if(!runtime.IsConnected || runtime.ActiveBranch==null){TextBlock(content,"SessionsConnect","先连接服务，再创建或恢复会话。",25);return;}
            var create=Section(content,"NewSession","START A CHAPTER","开始一段新对话");
            var name=Input(create,"SessionName","给这段对话起个名字",68,false);
            Button(create,"CreateSession","创建新会话  →",()=>Run(async()=>{await runtime.CreateSessionAsync(name.text,lifetime.Token);ShowPage("chat");}),"primary");
            var heading=Row("SavedSessionHeading",content,58);var title=Text(heading,"SavedSessionsTitle","已保存的会话",26);DesignSystemTheme.BindText(title,DesignTextRole.Heading);Flex(title.gameObject,1);
            Button(heading,"RefreshSessions","刷新",()=>ShowPage("sessions"),"ghost");
            var character=runtime.ActiveBranch.CharacterId;
            Run(async()=>
            {
                await runtime.RefreshSessionsAsync(lifetime.Token);
                if(version!=pageVersion || runtime.ActiveBranch?.CharacterId!=character)return;
                foreach(var item in runtime.RemoteBranches.Where(b=>b.CharacterId==character))
                {
                    var card=Card(content,"SessionCard");
                    var label=TextBlock(card,"SessionName",item.Label??"未命名会话",27);DesignSystemTheme.BindText(label,DesignTextRole.Heading);
                    TextBlock(card,"SessionState",item.Id==runtime.ActiveBranch.Id?"当前会话":item.Status=="active"?"可恢复":item.Status,20,muted);
                    var button=Button(card,"OpenSession",item.Id==runtime.ActiveBranch.Id?"继续当前对话  →":"打开对话  →",()=>Run(async()=>{await runtime.SelectBranchAsync(item.Id,lifetime.Token);ShowPage("chat");}));
                    button.interactable=item.Status=="active";DesignSystemTheme.SetSelected(button,item.Id==runtime.ActiveBranch.Id);
                }
            },true);
        }
        async Task RefreshUsagePreview(int version)
        {
            var label=sessionUsage;var branch=runtime.ActiveBranch?.Id;var api=runtime.RemoteApi;
            if(label==null || branch==null || api==null || !runtime.HasCapability("analytics"))return;
            var analytics=await api.AnalyticsAsync(branch,lifetime.Token);
            if(version!=pageVersion || label==null || runtime.ActiveBranch?.Id!=branch || runtime.RemoteApi!=api)return;
            var total=analytics.Summary;
            label.text="本会话 输入 "+Tokens(total.PromptTokens)+" / 输出 "+Tokens(total.CompletionTokens)+" Token\n缓存命中 "+Percent(total.CacheHitRate)+" · 费用 "+Money(total.TotalCost,total.Currency);
        }
        void BuildAnalytics(RectTransform parent)
        {
            var content=Scroll(parent,"Analytics");int version=pageVersion;
            if(!runtime.IsConnected || runtime.ActiveBranch==null){TextBlock(content,"AnalyticsConnect","请先连接角色会话。",25);return;}
            if(!runtime.HasCapability("analytics")){TextBlock(content,"AnalyticsUnavailable","此服务未提供用量统计接口。原有聊天和记忆仍可使用。",25,muted);return;}
            var branch=runtime.ActiveBranch.Id;var api=runtime.RemoteApi;
            var controls=Row("AnalyticsControls",content,64);
            Button(controls,"RefreshAnalytics","刷新",()=>ShowPage("analytics"));
            Button(controls,"ExportAnalytics","导出 CSV",()=>Run(async()=> {
                string csv=await api.ExportAnalyticsCsvAsync(branch,lifetime.Token);
                string destination=Path.Combine(Application.persistentDataPath,"CampusChat","Exports","usage-"+DateTime.UtcNow.ToString("yyyyMMdd-HHmmss",CultureInfo.InvariantCulture)+"-"+Guid.NewGuid().ToString("N").Substring(0,6)+".csv");
                await Task.Run(()=>{Directory.CreateDirectory(Path.GetDirectoryName(destination));File.WriteAllText(destination,csv,new System.Text.UTF8Encoding(true));},lifetime.Token);
                if(version==pageVersion)TextBlock(content,"ExportLocation","CSV 已保存：\n"+destination,22,muted);
            }));
            TextBlock(content,"UsageNotice","未知表示上游未提供可确认的数据；不按 0 计算。缓存比例不是节省费用的保证。",22,muted);
            Run(async()=> {
                var result=await api.AnalyticsAsync(branch,lifetime.Token);
                if(version!=pageVersion || runtime.ActiveBranch?.Id!=branch || runtime.RemoteApi!=api)return;
                var total=result.Summary;
                TextBlock(Section(content,"UsageSummary","SESSION TOTALS","本会话累计"),"UsageTotals","请求 "+total.RequestCount+" · 前缀变化 "+total.PrefixChangeCount+" 次\n输入 "+Tokens(total.PromptTokens)+" / 输出 "+Tokens(total.CompletionTokens)+" Token\n缓存读取 "+Tokens(total.CacheReadTokens)+" · 命中率 "+Percent(total.CacheHitRate)+"\n总费用 "+Money(total.TotalCost,total.Currency)+" · 每请求平均 "+Money(total.AverageCost,total.Currency)+"\n平均首字 "+Milliseconds(total.AverageFirstTokenLatencyMs)+" / 总延迟 "+Milliseconds(total.AverageTotalLatencyMs),25);
                TextBlock(content,"UsageCoverage","有统计的请求：Token "+total.UsageKnownRequests+" / 缓存 "+total.CacheKnownRequests+" / 费用 "+total.CostKnownRequests+"（共 "+total.RequestCount+"）",22,muted);
                if(result.Requests.Count==0)TextBlock(content,"UsageEmpty","完成一次聊天后在这里查看实际用量。",25,muted);
                foreach(var request in result.Requests.OrderByDescending(r=>r.Timestamp,StringComparer.Ordinal)) {
                    string id=request.RequestId??"";if(id.Length>12)id=id.Substring(0,12);
                    TextBlock(Card(content,"RequestCard"),"RequestUsage",(request.Model??"模型未知")+" · "+(request.Provider??"渠道未知")+"\n请求 "+id+" · "+(request.Timestamp??"")+"\n输入 "+Tokens(request.TotalInputTokens??request.PromptTokens)+" / 输出 "+Tokens(request.CompletionTokens)+" / 推理 "+Tokens(request.ReasoningTokens)+" Token\n缓存读 "+Tokens(request.CacheReadTokens)+" / 写 "+Tokens(request.CacheWriteTokens)+" · "+Percent(request.CacheHitRate)+"\n费用 "+Money(request.Cost,request.Currency)+"（"+(request.CostStatus??"unknown")+"）\n首字 "+Milliseconds(request.FirstTokenLatencyMs)+" / 总计 "+Milliseconds(request.TotalLatencyMs)+"\n前缀 "+(request.PrefixHash??"未知"),23);
                }
            },true);
        }
        static string Tokens(long? value)=>value.HasValue?value.Value.ToString("N0",CultureInfo.InvariantCulture):"未知";
        static string Percent(double? value)=>value.HasValue?value.Value.ToString("P1",CultureInfo.InvariantCulture):"未知";
        static string Money(decimal? value,string currency)=>value.HasValue?value.Value.ToString("0.######",CultureInfo.InvariantCulture)+" "+(currency??""):"未知";
        static string Milliseconds(double? value)=>value.HasValue?value.Value.ToString("0",CultureInfo.InvariantCulture)+" ms":"未知";
        void BuildMemory(RectTransform parent)
        {
            var content=Scroll(parent,"Memories");int version=pageVersion;
            var actions=Row("MemoryActions",content,64);Button(actions,"RefreshMemories","刷新",()=>ShowPage("memory"),"ghost");Button(actions,"EnableMemory","自动记忆 · 开",()=>Run(()=>runtime.SetAutoMemoryAsync(true,lifetime.Token)));Button(actions,"DisableMemory","关闭",()=>Run(()=>runtime.SetAutoMemoryAsync(false,lifetime.Token)),"ghost");
            TextBlock(content,"MemoryNotice","更正会保存人工确认的新版本。遗忘后，相关整轮对话不再用于模型，原聊天仍可查看；同一用户、同一角色的复制分支也会生效。",23,muted);
            if(runtime.ActiveBranch==null){TextBlock(content,"NoBranch","请先连接角色分支。",25);return;}
            var branch=runtime.ActiveBranch.Id;
            Run(async()=> {
                var state=await runtime.RemoteApi.MemoryStatusAsync(branch,lifetime.Token);
                var memories=await runtime.RemoteApi.MemoriesAsync(branch,ct:lifetime.Token);
                if(this==null || version!=pageVersion || runtime.ActiveBranch?.Id!=branch)return;
                TextBlock(content,"MemoryState","摘要覆盖轮次："+(state["summary_covered_through_turn_seq"]?.ToString()??"未知")+" · 提取积压："+(state["memory_extract_lag"]?.ToString()??state["pending_jobs"]?.ToString()??"未知"),22,muted);
                if(memories.Items.Count==0)TextBlock(content,"EmptyMemories","尚无有效长期记忆。聊天完成后，提取可能仍在后台进行。",25);
                foreach(var memory in memories.Items)BuildMemoryItem(content,memory,version);
            },true);
        }
        void BuildMemoryItem(RectTransform content,RemoteMemoryItem memory,int version)
        {
            var card=Card(content,"MemoryCard");
            var kind=TextBlock(card,"MemoryKind",memory.Kind+" / v"+memory.VersionNo,19);DesignSystemTheme.BindText(kind,DesignTextRole.Label);
            var edit=Input(card,"MemoryText", "记忆内容",140,true);edit.text=memory.Text;
            foreach(var source in memory.Sources)
            {
                TextBlock(card,"MemorySource","来源（"+source.EvidenceRole+" / "+source.SourceKind+"）\n"+source.EvidenceQuote,21,muted);
                if(!string.IsNullOrEmpty(source.MessageId))Button(card,"ReadMemorySource","查看来源原文  ↗",()=>Run(async()=>{var message=await runtime.RemoteApi.MessageAsync(source.MessageId,lifetime.Token);if(version==pageVersion)TextBlock(card,"SourceMessage",message.Role+"："+message.Content,24);}),"ghost");
            }
            Divider(card,"MemoryActionsRule");var row=Row("MemoryEditActions",card,64);
            Button(row,"CorrectMemory","保存更正",()=>Run(async()=>{await runtime.CorrectMemoryAsync(memory,edit.text,lifetime.Token);ShowPage("memory");}),"primary");
            bool confirmed=false;UnityEngine.UI.Button forget=null;
            forget=Button(row,"ForgetMemory","遗忘此条",()=>{if(!confirmed){confirmed=true;forget.GetComponentInChildren<TextMeshProUGUI>().text="确认遗忘";DesignSystemTheme.SetSelected(forget,true);return;}Run(async()=>{await runtime.ForgetMemoryAsync(memory,lifetime.Token);ShowPage("memory");});},"danger");
        }
        void BuildSnapshots(RectTransform parent)
        {
            var content=Scroll(parent,"Snapshots");int version=pageVersion;
            TextBlock(content,"SnapshotInfo","给故事留下一个可以回来的时刻。恢复会创建新时间线，原分支继续保留。",25,muted);
            var create=Section(content,"NewSnapshot","SAVE A MOMENT","创建当前快照");
            var label=Input(create,"SnapshotName","这一刻的名字",68,false);
            Button(create,"CreateSnapshot","创建快照  +",()=>Run(async()=>{await runtime.CreateSnapshotAsync(label.text,lifetime.Token);ShowPage("saves");}),"primary");
            if(runtime.ActiveBranch==null)return;var branch=runtime.ActiveBranch.Id;
            Run(async()=>
            {
                var snapshots=await runtime.RemoteApi.SnapshotsAsync(branch,lifetime.Token);var branches=await runtime.RemoteApi.BranchesAsync(lifetime.Token);
                if(version!=pageVersion || runtime.ActiveBranch?.Id!=branch)return;
                foreach(var snapshot in snapshots.Items)
                {
                    var card=Card(content,"SnapshotCard");var heading=TextBlock(card,"SnapshotName",snapshot.Label,28);DesignSystemTheme.BindText(heading,DesignTextRole.Heading);
                    TextBlock(card,"SnapshotTurn","保存于第 "+snapshot.CutoffTurnSeq+" 轮",20,muted);
                    Button(card,"RestoreSnapshot","恢复为新时间线  →",()=>Run(async()=>{await runtime.RestoreSnapshotAsync(snapshot.Id,lifetime.Token);ShowPage("chat");}));
                }
                Divider(content,"TimelineRule");var title=TextBlock(content,"BranchHeading","当前角色的时间线",30);DesignSystemTheme.BindText(title,DesignTextRole.Heading);
                foreach(var item in branches.Items.Where(b=>b.CharacterId==runtime.ActiveBranch.CharacterId))
                {
                    var button=Button(content,"SelectBranch",(item.Label??item.Id)+" · "+item.Status,()=>Run(async()=>{await runtime.SelectBranchAsync(item.Id,lifetime.Token);ShowPage("chat");}));
                    DesignSystemTheme.SetSelected(button,item.Id==branch);
                }
            },true);
        }
        async void Run(Func<Task> action,bool allowConcurrent=false)
        {
            if(busy && !allowConcurrent){if(status!=null)status.text="当前操作仍在进行，可以取消或稍后重试。";return;}
            if(!allowConcurrent)busy=true;
            try{await action();}
            catch(OperationCanceledException){if(status!=null)status.text="已停止本地等待；取消按钮会向服务端确认取消。";}
            catch(MemoryApiException error){SetStatus(error.Message,true);}
            catch(ArgumentException error){SetStatus(error.Message,true);}
            catch(Exception){SetStatus("操作未完成，请检查连接后重试。",true);}
            finally{if(!allowConcurrent)busy=false;}
        }
        void RefreshStatus()
        {
            if(status==null)return;
            string scope=(runtime.CurrentCharacter?.CharacterId??"")+":"+(runtime.ActiveBranch?.Id??"");
            if(modalRoot.gameObject.activeSelf && scope!=shownScope)ShowPage(page);
            DesignSystemTheme.BindText(status,DesignTextRole.Muted);status.text=runtime.IsConnected?(runtime.BackendMode=="mock"?"测试后端 · 仅验证流程":"真实模型后端")+" · "+(runtime.CurrentCharacter?.DisplayName??"角色未就绪")+"\n"+(runtime.ActiveBranch?.Label??"分支未就绪")+" · revision "+(runtime.ActiveBranch?.Revision.ToString()??"—"):"尚未连接聊天记忆服务 · 点击“连接”配置";
        }
        void OnError(string code){SetStatus(MemoryApiClient.FriendlyError(code),true);}
        void SetStatus(string message,bool error=false)
        {
            if(status==null)return;status.text=message;DesignSystemTheme.BindText(status,error?DesignTextRole.Danger:DesignTextRole.Muted);
        }
        RectTransform Scroll(Transform parent,string name)
        {
            var root=Rect(name,parent);Flex(root.gameObject,1,true);
            var scroll=root.gameObject.AddComponent<UnityEngine.UI.ScrollRect>();scroll.horizontal=false;scroll.movementType=UnityEngine.UI.ScrollRect.MovementType.Elastic;scroll.elasticity=.12f;scroll.decelerationRate=.135f;scroll.scrollSensitivity=32;scroll.inertia=true;AddEvent(root.gameObject,EventTriggerType.BeginDrag,_=>DismissKeyboard());
            var viewport=Panel("Viewport",root,Color.white);Stretch(viewport);viewport.GetComponent<UnityEngine.UI.Image>().raycastTarget=true;
            viewport.gameObject.AddComponent<UnityEngine.UI.Mask>().showMaskGraphic=false;
            var content=Rect("Content",viewport);content.anchorMin=new Vector2(0,1);content.anchorMax=Vector2.one;content.pivot=new Vector2(.5f,1);content.anchoredPosition=Vector2.zero;content.sizeDelta=Vector2.zero;
            var layout=Column(content,8);layout.padding=new RectOffset(0,0,4,16);
            content.gameObject.AddComponent<UnityEngine.UI.ContentSizeFitter>().verticalFit=UnityEngine.UI.ContentSizeFitter.FitMode.PreferredSize;
            scroll.viewport=viewport;scroll.content=content;return content;
        }
        TMP_InputField Input(Transform parent,string name,string placeholder,float height,bool multiline)
        {
            var root=Panel(name,parent,Color.clear);root.GetComponent<UnityEngine.UI.Image>().raycastTarget=true;Height(root.gameObject,multiline?80:48);
            var area=Rect("TextArea",root);Stretch(area);area.offsetMin=new Vector2(12,10);area.offsetMax=new Vector2(-12,-10);area.gameObject.AddComponent<UnityEngine.UI.RectMask2D>();
            var text=Text(area,"Text","",16);Stretch(text.rectTransform);text.textWrappingMode=multiline?TextWrappingModes.Normal:TextWrappingModes.NoWrap;
            var hint=Text(area,"Placeholder",placeholder,16);Stretch(hint.rectTransform);DesignSystemTheme.BindText(hint,DesignTextRole.Muted);
            var input=root.gameObject.AddComponent<TMP_InputField>();input.textViewport=area;input.textComponent=text;input.placeholder=hint;input.fontAsset=font;input.pointSize=16;
            input.lineType=multiline?TMP_InputField.LineType.MultiLineNewline:TMP_InputField.LineType.SingleLine;input.characterLimit=16000;
            input.keyboardType=name=="BackendAddress"?TouchScreenKeyboardType.URL:name=="SessionToken"?TouchScreenKeyboardType.ASCIICapable:TouchScreenKeyboardType.Default;
            input.onSelect.AddListener(_=>{activeInput=input;baselineScreenHeight=Mathf.Max(baselineScreenHeight,Screen.height);ScheduleFocus(input);});
            input.onDeselect.AddListener(_=>{if(activeInput==input)activeInput=null;});
            DesignSystemTheme.StyleInput(input);DesignSystemMetrics.EnsureTouchTarget(input);return input;
        }
        UnityEngine.UI.Toggle Toggle(Transform parent,string name,string label,bool enabled)
        {
            var row=Row(name,parent,48);var rowHit=row.gameObject.AddComponent<UnityEngine.UI.Image>();rowHit.color=Color.clear;rowHit.raycastTarget=true;
            var box=Surface("Box",row,DesignSurfaceRole.Input);FixedWidth(box.gameObject,32);Height(box.gameObject,32);
            var mark=Panel("Checkmark",box,DesignSystemTheme.Palette.Accent);Stretch(mark);mark.offsetMin=new Vector2(9,9);mark.offsetMax=new Vector2(-9,-9);checkmarks.Add(mark.GetComponent<UnityEngine.UI.Image>());
            var toggle=row.gameObject.AddComponent<UnityEngine.UI.Toggle>();toggle.targetGraphic=rowHit;toggle.graphic=mark.GetComponent<UnityEngine.UI.Image>();toggle.isOn=enabled;
            var text=Text(row,"Label",label,16);Flex(text.gameObject,1);DesignSystemMetrics.EnsureTouchTarget(toggle);return toggle;
        }
        TextMeshProUGUI TextBlock(Transform parent,string name,string text,float size,Color? color=null)
        {
            var label=Text(parent,name,text,size);DesignSystemTheme.BindText(label,color.HasValue?DesignTextRole.Muted:DesignTextRole.Body);
            label.textWrappingMode=TextWrappingModes.Normal;var layout=label.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();layout.minHeight=label.fontSize*1.5f;layout.flexibleHeight=0;return label;
        }
        TextMeshProUGUI Text(Transform parent,string name,string value,float size)
        {
            var rect=Rect(name,parent);var label=rect.gameObject.AddComponent<TextMeshProUGUI>();if(font!=null)label.font=font;
            label.text=value;label.fontSize=TypeSize(size);label.raycastTarget=false;label.richText=false;
            label.textWrappingMode=TextWrappingModes.Normal;label.overflowMode=TextOverflowModes.Overflow;label.lineSpacing=label.fontSize*.3f;
            DesignSystemTheme.BindText(label,DesignTextRole.Body);return label;
        }
        UnityEngine.UI.Button Button(Transform parent,string name,string label,Action action,string variant=null)
        {
            var rect=Panel(name,parent,Color.clear);var image=rect.GetComponent<UnityEngine.UI.Image>();image.raycastTarget=true;
            var layout=rect.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();layout.preferredHeight=layout.minHeight=48;layout.flexibleHeight=0;layout.flexibleWidth=1;layout.minWidth=48;
            var button=rect.gameObject.AddComponent<UnityEngine.UI.Button>();button.targetGraphic=image;button.navigation=new UnityEngine.UI.Navigation{mode=UnityEngine.UI.Navigation.Mode.None};button.onClick.AddListener(()=>action());
            var text=Text(rect,"Label",label,16);Stretch(text.rectTransform);text.rectTransform.offsetMin=new Vector2(8,4);text.rectTransform.offsetMax=new Vector2(-8,-4);
            text.alignment=TextAlignmentOptions.Center;text.lineSpacing=0;text.enableAutoSizing=false;text.fontSize=16;
            DesignSystemTheme.StyleButton(button,text,false,variant??"secondary");DesignSystemMetrics.EnsureTouchTarget(button);return button;
        }
        RectTransform Row(string name,Transform parent,float height)
        {
            var row=Rect(name,parent);Height(row.gameObject,height>=48?48:24);var layout=row.gameObject.AddComponent<UnityEngine.UI.HorizontalLayoutGroup>();layout.spacing=8;layout.childAlignment=TextAnchor.MiddleLeft;layout.childControlWidth=layout.childControlHeight=true;layout.childForceExpandWidth=false;layout.childForceExpandHeight=false;rowsLayout.Add(layout);return row;
        }
        UnityEngine.UI.VerticalLayoutGroup Column(RectTransform parent,float spacing,int padding=0)
        {
            var layout=parent.gameObject.AddComponent<UnityEngine.UI.VerticalLayoutGroup>();layout.padding=new RectOffset(padding,padding,padding,padding);layout.spacing=8;
            layout.childControlWidth=layout.childControlHeight=true;layout.childForceExpandHeight=false;layout.childForceExpandWidth=true;columns.Add(layout);return layout;
        }
        RectTransform Surface(string name,Transform parent,DesignSurfaceRole role)
        {
            var rect=Panel(name,parent,Color.clear);DesignSystemTheme.BindSurface(rect.GetComponent<UnityEngine.UI.Image>(),role);return rect;
        }
        RectTransform Card(Transform parent,string name,DesignSurfaceRole role=DesignSurfaceRole.Elevated)
        {
            var card=Surface(name,parent,role);Column(card,8,12);return card;
        }
        RectTransform Section(Transform parent,string name,string kicker,string title)
        {
            var card=Card(parent,name);var heading=TextBlock(card,"SectionTitle",title,30);DesignSystemTheme.BindText(heading,DesignTextRole.Heading);Divider(card,"SectionRule");return card;
        }
        void Divider(Transform parent,string name)
        {
            var line=Surface(name,parent,DesignSurfaceRole.Divider);Height(line.gameObject,1);
        }
        void MessageCard(Transform parent,RemoteMessage message,string who,string turnStatus)
        {
            bool user=message.Role=="user";var card=Card(parent,"Message_"+(message.Id??"pending"),user?DesignSurfaceRole.Inset:DesignSurfaceRole.Elevated);
            var heading=Row("MessageHeading",card,32);
            var speaker=Text(heading,"Speaker",user?"你":who,19);DesignSystemTheme.BindText(speaker,user?DesignTextRole.Label:DesignTextRole.Accent);Flex(speaker.gameObject,1);
            if(!string.IsNullOrEmpty(turnStatus)&&turnStatus!="completed")
            {
                var state=Text(heading,"MessageStatus",turnStatus,18);DesignSystemTheme.BindText(state,turnStatus=="failed"?DesignTextRole.Danger:DesignTextRole.Muted);FixedWidth(state.gameObject,88);state.alignment=TextAlignmentOptions.MidlineRight;
            }
            TextBlock(card,"MessageBody",message.Deleted?"[原文已删除]":message.Content??"",27);
        }
        static float TypeSize(float requested)=>DesignSystemMetrics.TypeSize(requested>=32?DesignTypeSize.Display:
            requested>=28?DesignTypeSize.Heading:requested>=24||requested==16?DesignTypeSize.Body:DesignTypeSize.Caption);
        void ScheduleFocus(TMP_InputField input)
        {
            if(focusRoutine!=null)StopCoroutine(focusRoutine);focusRoutine=StartCoroutine(FocusIntoView(input));
        }
        IEnumerator FocusIntoView(TMP_InputField input)
        {
            yield return new WaitForSecondsRealtime(.3f);
            if(input==null||!input.isFocused)yield break;
            Canvas.ForceUpdateCanvases();ApplyResponsiveLayout();
            var scroll=input.GetComponentInParent<UnityEngine.UI.ScrollRect>();
            if(scroll==null||scroll.viewport==null||scroll.content==null)yield break;
            UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(scroll.content);
            float hidden=scroll.content.rect.height-scroll.viewport.rect.height;
            if(hidden<=0)yield break;
            var bounds=RectTransformUtility.CalculateRelativeRectTransformBounds(scroll.viewport,input.transform);
            float delta=scroll.viewport.rect.center.y-bounds.center.y;
            float from=scroll.verticalNormalizedPosition,to=Mathf.Clamp01(from-delta/hidden);
            float elapsed=0;
            while(elapsed<.18f&&input!=null&&input.isFocused)
            {
                elapsed+=Time.unscaledDeltaTime;float t=DesignSystemTheme.ReduceMotion?1:Mathf.Clamp01(elapsed/.18f);
                scroll.verticalNormalizedPosition=Mathf.Lerp(from,to,Mathf.SmoothStep(0,1,t));if(t>=1)break;yield return null;
            }
            focusRoutine=null;
        }
        void DismissKeyboard()
        {
            if(activeInput!=null)activeInput.DeactivateInputField();activeInput=null;
            EventSystem.current?.SetSelectedGameObject(null);
        }
        static void AddEvent(GameObject target,EventTriggerType type,Action<BaseEventData> callback)
        {
            var trigger=target.GetComponent<EventTrigger>()??target.AddComponent<EventTrigger>();
            var entry=new EventTrigger.Entry{eventID=type};entry.callback.AddListener(data=>callback(data));trigger.triggers.Add(entry);
        }
        void OnDisable()
        {
            ++transitionVersion;desiredOpen=false;dragging=false;SaveChatPosition();DismissKeyboard();
            if(modalRoot!=null)modalRoot.gameObject.SetActive(false);SetInterfaceLock(false);
        }
        static void FixedWidth(GameObject obj,float width)
        {
            var layout=obj.GetComponent<UnityEngine.UI.LayoutElement>()??obj.AddComponent<UnityEngine.UI.LayoutElement>();layout.minWidth=layout.preferredWidth=width;layout.flexibleWidth=0;
        }
        // A HorizontalLayoutGroup is itself an ILayoutElement. Explicitly override its
        // flexible height, otherwise a fixed-height row consumes the parent's spare room.
        static void Height(GameObject obj,float height){var layout=obj.GetComponent<UnityEngine.UI.LayoutElement>()??obj.AddComponent<UnityEngine.UI.LayoutElement>();layout.preferredHeight=height;layout.minHeight=height;layout.flexibleHeight=0;}
        static void Flex(GameObject obj,float amount,bool vertical=false){var layout=obj.GetComponent<UnityEngine.UI.LayoutElement>()??obj.AddComponent<UnityEngine.UI.LayoutElement>();if(vertical){layout.flexibleHeight=amount;layout.minHeight=0;layout.preferredHeight=0;}else layout.flexibleWidth=amount;}
        static RectTransform Rect(string name,Transform parent){var rect=new GameObject(name,typeof(RectTransform)).GetComponent<RectTransform>();rect.SetParent(parent,false);return rect;}
        static RectTransform Panel(string name,Transform parent,Color color){var rect=Rect(name,parent);var image=rect.gameObject.AddComponent<UnityEngine.UI.Image>();image.color=color;image.raycastTarget=false;return rect;}
        static void Stretch(RectTransform rect){rect.anchorMin=Vector2.zero;rect.anchorMax=Vector2.one;rect.offsetMin=rect.offsetMax=Vector2.zero;}
        static void EnsureEventSystem()
        {
            var system=FindFirstObjectByType<EventSystem>();if(system==null)system=new GameObject("CampusChatEventSystem").AddComponent<EventSystem>();if(system.GetComponent<BaseInputModule>()!=null)return;
#if ENABLE_INPUT_SYSTEM
            system.gameObject.AddComponent<InputSystemUIInputModule>().AssignDefaultActions();
#else
            system.gameObject.AddComponent<StandaloneInputModule>();
#endif
        }
        void OnDestroy(){SetInterfaceLock(false);DesignSystemTheme.Changed-=OnThemeChanged;lifetime?.Cancel();lifetime?.Dispose();if(runtime!=null){runtime.ChatChanged-=OnChat;runtime.RemoteChanged-=RefreshStatus;runtime.IntegrationError-=OnError;}if(canvasObject!=null)Destroy(canvasObject);}
    }
}
