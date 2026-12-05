using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Campus.Showcase;
using TMPro;
using UnityEngine;
using UnityEngine.EventSystems;

namespace Campus.Chat
{
    /// <summary>Character-first home: hold the history rail, preview a turn, swipe left to write.</summary>
    [DisallowMultipleComponent]
    public sealed class CampusChatMainInterface : MonoBehaviour
    {
        static readonly Color Card=new Color32(43,46,55,116),Ink=new Color32(242,244,249,255),Muted=new Color32(224,229,239,232);
        static readonly Color InputInk=new Color32(40,55,78,255);
        CampusChatRuntime runtime;ShowcaseApp showcase;CampusChatPanel workspace;CampusChatTimeline timeline;
        Canvas canvas;GameObject canvasObject;RectTransform safe,rail,preview,composerPanel,backdrop,composerMenu;
        RectTransform previewViewport,previewContent;UnityEngine.UI.ScrollRect previewScroll;
        HistoryRailGraphic ticks;CanvasGroup previewGroup,composerGroup;TMP_FontAsset font;
        TextMeshProUGUI turnLabel,userText,replyText,composerStatus;
        TMP_InputField input;UnityEngine.UI.Button chatButton,sendButton,stopButton;
        ChatPointerGesture railGesture,bubbleGesture,chatGesture;CancellationTokenSource lifetime;
        readonly Dictionary<string,string> drafts=new Dictionary<string,string>();
        string scope,selectedKey;int selected=-1,transition;bool previewVisible,composerOpen,holding,sending,disposed,followingLatest=true,historyFocused;
        Vector2 lastScreen,lastBubblePoint;Vector2Int lastSize;Rect lastSafe;float baseHeight,lastKeyboard;
        Coroutine focusRoutine;
        public bool IsComposerOpen=>composerOpen;
        public bool IsPreviewVisible=>previewVisible;
        public int SelectedIndex=>selected;
        public CampusChatTimeline Timeline=>timeline;
        public string FocusedTurnId=>historyFocused&&selected>=0&&selected<timeline.Turns.Count?timeline.Turns[selected].TurnId:null;
        public event Action<ChatTimelineTurn> TurnFocused;

        async void Start()
        {
            runtime=GetComponent<CampusChatRuntime>();if(runtime==null)return;
            lifetime=new CancellationTokenSource();await runtime.Ready;if(this==null||lifetime.IsCancellationRequested)return;
            showcase=GetComponent<ShowcaseApp>();workspace=GetComponent<CampusChatPanel>();
            font=Resources.Load<TMP_FontAsset>("DesignSystems/Manrope-Regular")??Resources.Load<TMP_FontAsset>("ShowcaseUIFont")??TMP_Settings.defaultFontAsset;
            Build();timeline=new CampusChatTimeline(runtime);timeline.Changed+=RefreshTimeline;
            runtime.RemoteChanged+=OnRemote;runtime.ChatChanged+=OnChat;runtime.IntegrationError+=OnError;
            if(workspace!=null)workspace.ModalOpenChanged+=OnWorkspace;
            OnRemote();_ = RefreshSafely();
        }
        void Build()
        {
            canvasObject=new GameObject("CharacterChatHome",typeof(RectTransform),typeof(Canvas),typeof(UnityEngine.UI.CanvasScaler),typeof(UnityEngine.UI.GraphicRaycaster));
            canvas=canvasObject.GetComponent<Canvas>();canvas.renderMode=RenderMode.ScreenSpaceOverlay;canvas.sortingOrder=25;
            DesignSystemMetrics.ConfigureCanvas(canvas);
            safe=Rect("SafeArea",canvasObject.transform);Stretch(safe);safe.gameObject.AddComponent<ShowcaseSafeArea>();
            backdrop=Rect("InteractionShield",safe);Stretch(backdrop);var shield=backdrop.gameObject.AddComponent<UnityEngine.UI.Image>();shield.color=Color.clear;shield.raycastTarget=true;
            var outside=backdrop.gameObject.AddComponent<UnityEngine.UI.Button>();outside.targetGraphic=shield;outside.transition=UnityEngine.UI.Selectable.Transition.None;
            outside.onClick.AddListener(()=>{if(composerOpen){input.DeactivateInputField();composerMenu.gameObject.SetActive(false);}else HidePreview();});backdrop.gameObject.SetActive(false);

            rail=Rect("HistoryRail",safe);var railHit=rail.gameObject.AddComponent<UnityEngine.UI.Image>();railHit.color=Color.clear;railHit.raycastTarget=true;
            var visual=Rect("Ticks",rail);Stretch(visual);visual.offsetMin=new Vector2(6,12);visual.offsetMax=new Vector2(-10,-12);
            visual.gameObject.AddComponent<CanvasRenderer>();ticks=visual.gameObject.AddComponent<HistoryRailGraphic>();ticks.raycastTarget=false;
            railGesture=rail.gameObject.AddComponent<ChatPointerGesture>();
            railGesture.Pressed=p=>{holding=true;lastScreen=p;UpdateLock();};
            railGesture.Held=p=>SelectAt(p,true);
            railGesture.Moved=p=>{if(railGesture.HasHeld)SelectAt(p,true);};
            railGesture.Released=p=>{holding=false;UpdateLock();};
            railGesture.Tapped=p=>SelectAt(p,true);
            railGesture.SwipedLeft=p=>FocusSelectedTurn();

            preview=FloatingCard("TurnPreview",safe);previewGroup=preview.gameObject.AddComponent<CanvasGroup>();previewGroup.alpha=0;
            bubbleGesture=preview.gameObject.AddComponent<ChatPointerGesture>();
            bubbleGesture.Pressed=p=>{holding=true;lastBubblePoint=p;UpdateLock();};
            bubbleGesture.Moved=MoveBubble;
            bubbleGesture.SwipedLeft=p=>OpenComposer();
            bubbleGesture.Released=p=>{holding=false;UpdateLock();};
            turnLabel=Text(preview,"TurnLabel","历史对话",12,Muted);Top(turnLabel.rectTransform,14,12,200,24);
            var closePreview=IconButton(preview,"DismissPreview",ChatIcon.Close,HidePreview,false);RightTop((RectTransform)closePreview.transform,0,0,48,48);
            var scrollRoot=Rect("Conversation",preview);Stretch(scrollRoot);scrollRoot.offsetMin=new Vector2(14,16);scrollRoot.offsetMax=new Vector2(-14,-44);
            previewScroll=scrollRoot.gameObject.AddComponent<UnityEngine.UI.ScrollRect>();previewScroll.horizontal=false;previewScroll.vertical=true;
            previewScroll.movementType=UnityEngine.UI.ScrollRect.MovementType.Clamped;previewScroll.scrollSensitivity=24;
            previewViewport=Rect("Viewport",scrollRoot);Stretch(previewViewport);previewViewport.gameObject.AddComponent<UnityEngine.UI.Image>().color=Color.white;previewViewport.gameObject.AddComponent<UnityEngine.UI.Mask>().showMaskGraphic=false;
            previewViewport.GetComponent<UnityEngine.UI.Image>().raycastTarget=false;
            previewContent=Rect("Content",previewViewport);previewContent.anchorMin=new Vector2(0,1);previewContent.anchorMax=Vector2.one;previewContent.pivot=new Vector2(.5f,1);previewContent.sizeDelta=Vector2.zero;previewContent.anchoredPosition=Vector2.zero;
            var stack=previewContent.gameObject.AddComponent<UnityEngine.UI.VerticalLayoutGroup>();stack.spacing=10;stack.childControlWidth=stack.childControlHeight=true;stack.childForceExpandHeight=false;
            previewContent.gameObject.AddComponent<UnityEngine.UI.ContentSizeFitter>().verticalFit=UnityEngine.UI.ContentSizeFitter.FitMode.PreferredSize;
            userText=Text(previewContent,"UserTurn","",16,Ink);userText.fontStyle=FontStyles.Bold;TextLayout(userText);
            replyText=Text(previewContent,"AssistantTurn","",16,Muted);TextLayout(replyText);
            previewScroll.viewport=previewViewport;previewScroll.content=previewContent;
            // The card owns horizontal gestures; forward vertical movement to its scroll view.
            preview.gameObject.SetActive(false);

            chatButton=IconButton(safe,"TalkButton",ChatIcon.Chat,OpenComposer);var chatRect=(RectTransform)chatButton.transform;
            chatRect.anchorMin=chatRect.anchorMax=Vector2.one;chatRect.pivot=new Vector2(1,0);chatRect.sizeDelta=new Vector2(56,56);
            chatGesture=chatButton.gameObject.AddComponent<ChatPointerGesture>();chatGesture.Held=p=>{SelectLatest();};chatGesture.SwipedLeft=p=>OpenComposer();
            chatButton.onClick.RemoveAllListeners();chatGesture.Tapped=p=>OpenComposer();
            chatGesture.Pressed=p=>{holding=true;UpdateLock();};chatGesture.Released=p=>{holding=false;UpdateLock();};

            composerPanel=Rect("MessageComposer",safe);composerGroup=composerPanel.gameObject.AddComponent<CanvasGroup>();composerGroup.alpha=0;
            input=Input(composerPanel);input.onValueChanged.AddListener(value=>{drafts[scope??""]=value;RefreshSendIcon();});
            input.onSubmit.AddListener(value=>{if(!string.IsNullOrWhiteSpace(input.text))_ = Send();});
            var plus=IconButton(input.transform,"MoreActions",ChatIcon.Plus,()=>composerMenu.gameObject.SetActive(!composerMenu.gameObject.activeSelf),false);
            var plusRect=(RectTransform)plus.transform;plusRect.anchorMin=plusRect.anchorMax=new Vector2(1,.5f);plusRect.pivot=new Vector2(1,.5f);plusRect.anchoredPosition=new Vector2(-4,0);plusRect.sizeDelta=new Vector2(48,48);
            plus.GetComponentInChildren<ChatActionIcon>().Configure(ChatIcon.Plus,InputInk);
            sendButton=IconButton(composerPanel,"Send",ChatIcon.Close,()=>{if(string.IsNullOrWhiteSpace(input.text))CloseComposer();else _ = Send();});
            composerStatus=Text(composerPanel,"Status","",12,InputInk);composerStatus.textWrappingMode=TextWrappingModes.NoWrap;composerStatus.overflowMode=TextOverflowModes.Ellipsis;
            composerMenu=FloatingCard("ComposerActions",composerPanel);composerMenu.pivot=new Vector2(1,0);composerMenu.anchorMin=composerMenu.anchorMax=new Vector2(1,1);composerMenu.sizeDelta=new Vector2(160,160);composerMenu.anchoredPosition=new Vector2(-64,12);
            var connection=Button(composerMenu,"OpenConnection","连接服务",OpenConnection);Top((RectTransform)connection.transform,8,4,144,48);
            stopButton=Button(composerMenu,"Stop","停止生成",()=>_ = Cancel());Top((RectTransform)stopButton.transform,8,56,144,48);
            var close=Button(composerMenu,"CloseComposer","收起输入框",CloseComposer);Top((RectTransform)close.transform,8,108,144,48);
            composerMenu.gameObject.SetActive(false);
            composerPanel.gameObject.SetActive(false);Layout();
        }
        void Layout()
        {
            if(canvas==null)return;lastSize=new Vector2Int(Screen.width,Screen.height);lastSafe=Screen.safeArea;
            DesignSystemMetrics.ConfigureCanvas(canvas);DesignSystemMetrics.ApplySafeArea(safe);Canvas.ForceUpdateCanvases();
            if(!TouchScreenKeyboard.visible)baseHeight=Screen.height;
            float width=safe.rect.width,height=safe.rect.height;
            rail.anchorMin=rail.anchorMax=Vector2.one;rail.pivot=new Vector2(1,1);rail.sizeDelta=new Vector2(48,Mathf.Min(height*.42f,330));rail.anchoredPosition=new Vector2(-5,-100);
            var talk=(RectTransform)chatButton.transform;talk.anchorMin=talk.anchorMax=new Vector2(1,0);talk.pivot=new Vector2(1,0);talk.anchoredPosition=new Vector2(-16,16);
            preview.anchorMin=preview.anchorMax=new Vector2(1,0);preview.pivot=new Vector2(1,.5f);
            preview.sizeDelta=new Vector2(Mathf.Min(420,width-72),Mathf.Min(280,height*.38f));
            turnLabel.rectTransform.sizeDelta=new Vector2(preview.sizeDelta.x-62,24);
            PositionPreview();
            composerPanel.anchorMin=new Vector2(0,0);composerPanel.anchorMax=new Vector2(1,0);composerPanel.pivot=new Vector2(.5f,0);
            composerPanel.sizeDelta=new Vector2(-32,56);composerPanel.anchoredPosition=new Vector2(0,16+KeyboardInset());
            var ir=(RectTransform)input.transform;Stretch(ir);ir.offsetMax=new Vector2(-64,0);
            var send=(RectTransform)sendButton.transform;send.anchorMin=send.anchorMax=new Vector2(1,0);send.pivot=new Vector2(1,0);send.sizeDelta=new Vector2(56,56);send.anchoredPosition=Vector2.zero;
            composerStatus.rectTransform.anchorMin=new Vector2(0,1);composerStatus.rectTransform.anchorMax=Vector2.one;composerStatus.rectTransform.pivot=new Vector2(0,0);composerStatus.rectTransform.offsetMin=new Vector2(8,8);composerStatus.rectTransform.offsetMax=new Vector2(-8,32);
            if(!composerOpen)DesignSystemMotion.CaptureRest(composerPanel);
        }
        float KeyboardInset()=>DesignSystemMetrics.KeyboardInset(canvas,baseHeight);
        void Update()
        {
            if(canvas==null)return;
            if(lastSize.x!=Screen.width||lastSize.y!=Screen.height||lastSafe!=Screen.safeArea)Layout();
            float keyboard=KeyboardInset();if(Mathf.Abs(keyboard-lastKeyboard)>.5f){lastKeyboard=keyboard;composerPanel.anchoredPosition=new Vector2(0,16+keyboard);DesignSystemMotion.CaptureRest(composerPanel);}
        }
        void OnRemote()
        {
            string next=(runtime.CurrentCharacter?.CharacterId??"")+":"+(runtime.ActiveBranch?.Id??"");
            if(scope!=next)
            {
                if(input!=null)drafts[scope??""]=input.text;scope=next;selected=-1;selectedKey=null;followingLatest=true;
                if(input!=null)input.SetTextWithoutNotify(drafts.TryGetValue(scope,out var draft)?draft:"");
                historyFocused=false;HidePreview();
            }
            if(composerStatus!=null&&!sending)SetStatus(runtime.IsConnected?"":"点 + 连接聊天服务",false);
        }
        void OnChat(ChatEvent evt)
        {
            if(evt.Kind=="started"||evt.Kind=="text"||evt.Kind=="reconnecting")
            {
                if(evt.Kind=="started"&&!historyFocused)SelectLatest();
                SetStatus(evt.Kind=="reconnecting"?"正在重连…":"正在回复…",false);
            }
            if(evt.Kind=="finished")SetStatus(evt.Status=="complete"||evt.Status=="completed"?"回复完成":"回复已停止或未完成",false);
        }
        void OnError(string code)=>SetStatus(MemoryApiClient.FriendlyError(code),true);
        void OnWorkspace(bool open)
        {
            if(open){CloseComposer();HidePreview();safe.gameObject.SetActive(false);}
            else {safe.gameObject.SetActive(true);OnRemote();_ = RefreshSafely();}
        }
        async Task RefreshSafely(){try{await timeline.RefreshAsync();}catch(OperationCanceledException){}catch(Exception){SetStatus("历史读取失败，可重新打开重试。",true);}}
        void RefreshTimeline()
        {
            if(disposed||ticks==null)return;
            int count=timeline.Turns.Count;
            if(selectedKey!=null){int index=FindSelected();selected=index>=0?index:0;}
            if(followingLatest||selected<0)selected=count-1;
            selected=Mathf.Clamp(selected,-1,Mathf.Max(-1,count-1));
            selectedKey=selected>=0?timeline.Turns[selected].Key:null;
            ticks.Configure(count,selected,new Color(.15f,.15f,.14f,.32f),new Color(.12f,.12f,.11f,.9f));
            if(previewVisible)UpdatePreview();
        }
        int FindSelected(){for(int i=0;i<timeline.Turns.Count;i++)if(timeline.Turns[i].Key==selectedKey)return i;return -1;}
        void SelectAt(Vector2 screen,bool show)
        {
            string previous=selectedKey;
            if(!string.IsNullOrEmpty(timeline.Error)&&!timeline.IsLoading)_ = RefreshSafely();
            lastScreen=screen;RectTransformUtility.ScreenPointToLocalPointInRectangle(ticks.rectTransform,screen,null,out var local);
            float normalized=Mathf.InverseLerp(ticks.rectTransform.rect.yMin,ticks.rectTransform.rect.yMax,local.y);
            selected=ticks.IndexForNormalized(normalized);selectedKey=selected>=0&&selected<timeline.Turns.Count?timeline.Turns[selected].Key:null;
            followingLatest=selected==timeline.Turns.Count-1;
            ticks.Configure(timeline.Turns.Count,selected,new Color(.15f,.15f,.14f,.32f),new Color(.12f,.12f,.11f,.9f));
            if(show)ShowPreview();
            if(previous!=selectedKey)previewScroll.verticalNormalizedPosition=1;
        }
        void SelectLatest(){historyFocused=false;followingLatest=true;selected=timeline.Turns.Count-1;selectedKey=selected>=0?timeline.Turns[selected].Key:null;RefreshTimeline();ShowPreview();}
        public void FocusSelectedTurn()
        {
            if(selected<0||selected>=timeline.Turns.Count){ShowPreview();return;}
            if(composerOpen)CloseComposer();historyFocused=true;followingLatest=false;
            selectedKey=timeline.Turns[selected].Key;ShowPreview();previewScroll.verticalNormalizedPosition=1;TurnFocused?.Invoke(timeline.Turns[selected]);
        }
        void ShowPreview()
        {
            if(composerOpen)return;bool wasVisible=previewVisible;previewVisible=true;preview.gameObject.SetActive(true);UpdatePreview();PositionPreview();
            if(!wasVisible){DesignSystemMotion.CaptureRest(preview);DesignSystemMotion.Show(preview,previewGroup,new Vector2(12,0),true);}
            UpdateLock();
        }
        void UpdatePreview()
        {
            if(!string.IsNullOrEmpty(timeline.Error))
            {
                turnLabel.text="历史读取失败";userText.text=timeline.Error;replyText.text="重新长按右侧刻度可重试。";
            }
            else if(selected<0||selected>=timeline.Turns.Count)
            {
                turnLabel.text=timeline.IsLoading?"正在读取历史…":"历史对话";
                userText.text=runtime.IsConnected?"还没有对话":"尚未连接聊天服务";
                replyText.text=runtime.IsConnected?"按住气泡向左滑，开始第一轮对话。":"按住气泡向左滑打开输入框，再点“连接”设置服务。";
            }
            else
            {
                var turn=timeline.Turns[selected];turnLabel.text=(historyFocused?"正在查看  ":"")+(selected+1)+" / "+timeline.Turns.Count+"  ·  "+StateLabel(turn.Status);
                userText.text=string.IsNullOrEmpty(turn.UserText)?"你 · 本轮对话":"你 · "+turn.UserText;
                replyText.text=(runtime.CurrentCharacter?.DisplayName??"角色")+" · "+(string.IsNullOrEmpty(turn.AssistantText)?turn.IsStreaming?"正在回复…":"本轮尚无回复":turn.AssistantText);
            }
            Canvas.ForceUpdateCanvases();UnityEngine.UI.LayoutRebuilder.ForceRebuildLayoutImmediate(previewContent);
            float maximum=Mathf.Min(240,safe.rect.height*.33f);
            preview.sizeDelta=new Vector2(preview.sizeDelta.x,Mathf.Clamp(previewContent.rect.height+60,140,Mathf.Max(140,maximum)));
            PositionPreview();
        }
        void PositionPreview()
        {
            if(preview==null||rail==null)return;
            float normalized=selected>=0?ticks.PositionForIndex(selected):.5f;
            float y=safe.rect.height+rail.anchoredPosition.y-rail.rect.height+12+normalized*Mathf.Max(1,rail.rect.height-24);
            float half=preview.sizeDelta.y*.5f;preview.anchoredPosition=new Vector2(-56,Mathf.Clamp(y,half+88,Mathf.Max(half+88,safe.rect.height-half-16)));
        }
        void MoveBubble(Vector2 point)
        {
            var delta=(point-lastBubblePoint)/Mathf.Max(.01f,canvas.scaleFactor);lastBubblePoint=point;
            if(Mathf.Abs(delta.y)>Mathf.Abs(delta.x)&&previewContent.rect.height>previewViewport.rect.height)
            {
                float max=previewContent.rect.height-previewViewport.rect.height;
                previewContent.anchoredPosition=new Vector2(0,Mathf.Clamp(previewContent.anchoredPosition.y+delta.y,0,max));
            }
        }
        public void HidePreview()
        {
            if(preview==null)return;previewVisible=false;preview.gameObject.SetActive(false);UpdateLock();
        }
        public void OpenComposer()
        {
            if(composerOpen||input==null)return;int version=++transition;composerOpen=true;HidePreview();
            composerPanel.gameObject.SetActive(true);chatButton.gameObject.SetActive(false);rail.gameObject.SetActive(false);
            Layout();composerPanel.anchoredPosition=new Vector2(0,16+KeyboardInset());DesignSystemMotion.CaptureRest(composerPanel);
            RefreshSendIcon();composerMenu.gameObject.SetActive(false);DesignSystemMotion.Show(composerPanel,composerGroup,new Vector2(24,0),true);UpdateLock();
            if(focusRoutine!=null)StopCoroutine(focusRoutine);focusRoutine=StartCoroutine(FocusComposer(version));
        }
        IEnumerator FocusComposer(int version){yield return new WaitForSecondsRealtime(.19f);if(composerOpen&&transition==version)input.ActivateInputField();focusRoutine=null;}
        public void CloseComposer()
        {
            if(!composerOpen||composerPanel==null)return;int version=++transition;composerOpen=false;
            if(focusRoutine!=null){StopCoroutine(focusRoutine);focusRoutine=null;}input.DeactivateInputField();
            drafts[scope??""]=input.text;composerMenu.gameObject.SetActive(false);DesignSystemMotion.Show(composerPanel,composerGroup,new Vector2(24,0),false,()=>
            {
                if(this==null||version!=transition||composerOpen)return;
                composerPanel.gameObject.SetActive(false);chatButton.gameObject.SetActive(true);rail.gameObject.SetActive(true);UpdateLock();
            });
        }
        void OpenConnection(){CloseComposer();if(workspace==null)workspace=GetComponent<CampusChatPanel>();workspace?.OpenWorkspace("settings");}
        async Task Send()
        {
            if(sending||string.IsNullOrWhiteSpace(input.text))return;
            string text=input.text,sentScope=scope;sending=true;historyFocused=false;followingLatest=true;sendButton.interactable=false;input.SetTextWithoutNotify("");drafts[sentScope??""]="";input.DeactivateInputField();
            try
            {
                var request=runtime.SendAsync(text,ct:lifetime.Token);CloseComposer();var result=await request;
                if(sentScope!=scope||result.ErrorCode=="scope_changed")return;
                await timeline.RefreshAsync(true);if(sentScope==scope)SelectLatest();
            }
            catch(OperationCanceledException){if(sentScope==scope)SetStatus("请求已停止，可稍后恢复。",false);}
            catch(Exception error)
            {
                if(sentScope!=scope)return;
                if(string.IsNullOrEmpty(drafts[sentScope??""])){drafts[sentScope??""]=text;input.SetTextWithoutNotify(text);}
                OpenComposer();SetStatus(error is MemoryApiException api?api.Message:"发送未完成，请检查连接后重试。",true);
            }
            finally{sending=false;if(sendButton!=null)sendButton.interactable=true;}
        }
        async Task Cancel(){try{await runtime.CancelRemoteAsync(lifetime.Token);}catch(Exception){SetStatus("停止状态尚未确认，可重新连接恢复。",true);}}
        void SetStatus(string text,bool error){if(composerStatus==null)return;composerStatus.text=text;composerStatus.color=error?new Color32(143,45,35,255):InputInk;}
        void RefreshSendIcon(){if(sendButton==null)return;sendButton.GetComponentInChildren<ChatActionIcon>().Configure(string.IsNullOrWhiteSpace(input.text)?ChatIcon.Close:ChatIcon.Send,InputInk);}
        void UpdateLock()
        {
            bool composerExiting=composerPanel!=null&&composerPanel.gameObject.activeSelf;
            bool active=holding||previewVisible||composerOpen||composerExiting;
            if(backdrop!=null)backdrop.gameObject.SetActive(active);showcase?.SetInterfaceBlocked(this,active);
        }
        static string StateLabel(string status)=>status=="running"?"正在回复":status=="reconnecting"?"正在重连":status=="cancelled"?"已停止":status=="failed"?"未完成":"对话";
        RectTransform FloatingCard(string name,Transform parent)
        {
            var rect=Rect(name,parent);var hit=rect.gameObject.AddComponent<UnityEngine.UI.Image>();hit.color=Color.clear;hit.raycastTarget=true;
            var glass=Glass(rect);glass.Configure(Card,Card,new Color(1,1,1,.16f),19);return rect;
        }
        ChatGlassGraphic Glass(RectTransform parent)
        {
            var visual=Rect("Glass",parent);Stretch(visual);visual.gameObject.AddComponent<CanvasRenderer>();var glass=visual.gameObject.AddComponent<ChatGlassGraphic>();glass.raycastTarget=false;visual.SetAsFirstSibling();return glass;
        }
        UnityEngine.UI.Button IconButton(Transform parent,string name,ChatIcon icon,Action action,bool filled=true)
        {
            var rect=Rect(name,parent);var hit=rect.gameObject.AddComponent<UnityEngine.UI.Image>();hit.color=Color.clear;hit.raycastTarget=true;
            if(filled)Glass(rect).Configure(new Color(.9f,.94f,1,.22f),new Color(.83f,.89f,1,.17f),new Color(1,1,1,.30f),28);
            var button=rect.gameObject.AddComponent<UnityEngine.UI.Button>();button.targetGraphic=hit;button.transition=UnityEngine.UI.Selectable.Transition.None;button.navigation=new UnityEngine.UI.Navigation{mode=UnityEngine.UI.Navigation.Mode.None};button.onClick.AddListener(()=>action());
            var art=Rect("Icon",rect);art.anchorMin=art.anchorMax=new Vector2(.5f,.5f);art.sizeDelta=new Vector2(24,24);art.gameObject.AddComponent<CanvasRenderer>();var graphic=art.gameObject.AddComponent<ChatActionIcon>();graphic.raycastTarget=false;graphic.Configure(icon,filled?InputInk:Ink);
            DesignSystemMetrics.EnsureTouchTarget(button);return button;
        }
        UnityEngine.UI.Button Button(Transform parent,string name,string label,Action action)
        {
            var rect=FloatingCard(name,parent);var button=rect.gameObject.AddComponent<UnityEngine.UI.Button>();button.targetGraphic=rect.GetComponent<UnityEngine.UI.Image>();button.transition=UnityEngine.UI.Selectable.Transition.None;
            button.navigation=new UnityEngine.UI.Navigation{mode=UnityEngine.UI.Navigation.Mode.None};button.onClick.AddListener(()=>action());
            var text=Text(rect,"Label",label,16,Ink);Stretch(text.rectTransform);text.alignment=TextAlignmentOptions.Center;text.textWrappingMode=TextWrappingModes.NoWrap;
            DesignSystemMetrics.EnsureTouchTarget(button);return button;
        }
        TMP_InputField Input(Transform parent)
        {
            var rect=FloatingCard("MessageInput",parent);rect.GetComponentInChildren<ChatGlassGraphic>().Configure(new Color(.9f,.94f,1,.18f),new Color(.83f,.89f,1,.14f),new Color(1,1,1,.30f),28);
            var area=Rect("TextArea",rect);Stretch(area);area.offsetMin=new Vector2(18,14);area.offsetMax=new Vector2(-52,-14);area.gameObject.AddComponent<UnityEngine.UI.RectMask2D>();
            var value=Text(area,"Text","",16,InputInk);Stretch(value.rectTransform);var placeholder=Text(area,"Placeholder","说点什么…",16,new Color32(73,88,108,220));Stretch(placeholder.rectTransform);
            var field=rect.gameObject.AddComponent<TMP_InputField>();field.targetGraphic=rect.GetComponent<UnityEngine.UI.Image>();field.textViewport=area;field.textComponent=value;field.placeholder=placeholder;field.fontAsset=font;field.pointSize=16;
            field.lineType=TMP_InputField.LineType.SingleLine;field.keyboardType=TouchScreenKeyboardType.Default;field.characterLimit=16000;field.customCaretColor=true;field.caretColor=InputInk;field.selectionColor=new Color(.3f,.45f,.7f,.22f);field.transition=UnityEngine.UI.Selectable.Transition.None;return field;
        }
        TextMeshProUGUI Text(Transform parent,string name,string value,float size,Color color)
        {
            var rect=Rect(name,parent);var text=rect.gameObject.AddComponent<TextMeshProUGUI>();text.font=font;text.fontSize=size;text.text=value;text.color=color;text.richText=false;text.raycastTarget=false;
            text.textWrappingMode=TextWrappingModes.Normal;text.overflowMode=TextOverflowModes.Overflow;text.lineSpacing=4;return text;
        }
        static void TextLayout(TMP_Text text){var le=text.gameObject.AddComponent<UnityEngine.UI.LayoutElement>();le.minHeight=24;le.flexibleHeight=0;}
        static RectTransform Rect(string name,Transform parent){var rect=new GameObject(name,typeof(RectTransform)).GetComponent<RectTransform>();rect.SetParent(parent,false);return rect;}
        static void Stretch(RectTransform rect){rect.anchorMin=Vector2.zero;rect.anchorMax=Vector2.one;rect.offsetMin=rect.offsetMax=Vector2.zero;}
        static void Top(RectTransform rect,float left,float top,float width,float height){rect.anchorMin=rect.anchorMax=new Vector2(0,1);rect.pivot=new Vector2(0,1);rect.anchoredPosition=new Vector2(left,-top);rect.sizeDelta=new Vector2(width,height);}
        static void RightTop(RectTransform rect,float right,float top,float width,float height){rect.anchorMin=rect.anchorMax=Vector2.one;rect.pivot=Vector2.one;rect.anchoredPosition=new Vector2(-right,-top);rect.sizeDelta=new Vector2(width,height);}
        void OnDisable(){holding=false;showcase?.SetInterfaceBlocked(this,false);}
        void OnDestroy()
        {
            disposed=true;lifetime?.Cancel();lifetime?.Dispose();timeline?.Dispose();
            if(runtime!=null){runtime.RemoteChanged-=OnRemote;runtime.ChatChanged-=OnChat;runtime.IntegrationError-=OnError;}
            if(workspace!=null)workspace.ModalOpenChanged-=OnWorkspace;showcase?.SetInterfaceBlocked(this,false);if(canvasObject!=null)Destroy(canvasObject);
        }
    }
}
