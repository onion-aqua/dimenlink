using System;
using System.Collections.Generic;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Chat
{
    /// <summary>Server memory owns chat state. Local repositories are explicit archives only.</summary>
    [DisallowMultipleComponent]
    public sealed class CampusChatRuntime : MonoBehaviour,ICharacterPresentation
    {
        [Obsolete("Default chat uses RemoteChat. Local archives remain in Conversations without uploading.")]
        public ChatCoordinator Chat => null;
        public SpeechService Speech {get;private set;}
        public TtsProviderRegistry Voices {get;private set;}
        public ICredentialStore Credentials {get;private set;}
        public ConversationRepository Conversations {get;private set;}
        public ChatAttachmentStore Attachments {get;private set;}
        public ConversationCollectionStore Collections {get;private set;}
        public BoundedChatDiagnostics Diagnostics {get;private set;}
        public MemoryApiClient RemoteApi {get;private set;}
        public RemoteChatController RemoteChat {get;private set;}
        public RemoteBranch ActiveBranch {get;private set;}
        public RoleplayProfile CurrentCharacter {get;private set;}
        public List<RemoteCharacter> RemoteCharacters {get;private set;}=new List<RemoteCharacter>();
        public List<RemoteBranch> RemoteBranches {get;private set;}=new List<RemoteBranch>();
        public Task Ready {get;private set;}
        public bool IsReady {get;private set;}
        public bool IsConnected {get;private set;}
        public string LastErrorCode {get;private set;}="";
        public string RetrievalMode => "server";
        public string BackendMode {get;private set;}="unconfigured";
        public IReadOnlyList<string> BackendCapabilities {get;private set;}=Array.Empty<string>();
        public bool HasCapability(string capability)=>BackendCapabilities.Contains(capability);
        public ChatConfiguration Configuration => ChatJson.Clone(configuration);
        public event Action<ChatEvent> ChatChanged;
        public event Action RemoteChanged;
        public event Action<string,string,IReadOnlyList<PerformanceCue>> Performance;
        public event Action<string,string,float,float> SpeechLevel;
        public event Action<string> IntegrationError;
        public IRealtimeCallExtension RealtimeCall {get;set;}
        public IContinuousSpeechExtension ContinuousAsmr {get;set;}
        public IPcRelayExtension PcAgent {get;set;}
        ChatConfiguration configuration=new ChatConfiguration();ChatConfigurationStore configStore;
        SharedHttpTransport transport;SpeechHttpClient speechHttp;AtomicJsonStore cursorStore;
        ShowcaseApp showcase;SynchronizationContext main;CancellationTokenSource lifetime,interaction;
        long bindingVersion,connectionVersion,branchSelectionVersion;string activeTurn,storageRoot;
        readonly SemaphoreSlim configurationGate=new SemaphoreSlim(1,1);
        readonly Dictionary<string,string> createBranchRequests=new Dictionary<string,string>();
        readonly Dictionary<string,string> mutationRequests=new Dictionary<string,string>();
        readonly StreamingRenderer streamingRenderer=new StreamingRenderer(20);

        void Awake()
        {
            main=SynchronizationContext.Current;lifetime=new CancellationTokenSource();interaction=CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
            storageRoot=System.IO.Path.Combine(Application.persistentDataPath,"CampusChat");
#if UNITY_EDITOR
            var validationRoot=Environment.GetEnvironmentVariable("CAMPUSCHAT_TEST_ROOT");if(!string.IsNullOrEmpty(validationRoot))storageRoot=validationRoot;
#endif
            Credentials=Application.platform==RuntimePlatform.Android && !Application.isEditor?(ICredentialStore)new AndroidCredentialStore(main):new MemoryCredentialStore();
            Conversations=new ConversationRepository(storageRoot);Attachments=new ChatAttachmentStore(storageRoot);Collections=new ConversationCollectionStore(storageRoot);
            configStore=new ChatConfigurationStore(storageRoot);Diagnostics=new BoundedChatDiagnostics();transport=new SharedHttpTransport();
            speechHttp=new SpeechHttpClient(transport);Voices=TtsProviderRegistry.CreateHttp(speechHttp);
            Speech=new SpeechService(Voices,GetComponent<UnitySpeechPlayback>()??gameObject.AddComponent<UnitySpeechPlayback>());Speech.Event+=HandleSpeech;
            Ready=InitializeAsync();
        }
        async Task InitializeAsync()
        {
            try {configuration=await configStore.LoadAsync(lifetime.Token);IsReady=true;}
            catch(Exception){Report("configuration_load_failed");}
        }
        async void Start()
        {
            showcase=GetComponent<ShowcaseApp>()??FindFirstObjectByType<ShowcaseApp>();
            if(showcase!=null){showcase.CharacterSelectionRequested+=OnSelection;showcase.CharacterLoaded+=OnLoaded;}
            await Ready;if(lifetime==null || lifetime.IsCancellationRequested)return;
            if(showcase!=null && showcase.IsReady)OnLoaded(showcase.CurrentEntry);
            if(GetComponent<CampusChatPanel>()==null)gameObject.AddComponent<CampusChatPanel>();
            if(GetComponent<CampusChatMainInterface>()==null)gameObject.AddComponent<CampusChatMainInterface>();
        }
        void OnSelection(ShowcaseCharacter entry)
        {branchSelectionVersion++;InvalidatePresentation();RemoteChat?.Detach();ActiveBranch=null;NotifyRemote();}
        async void OnLoaded(ShowcaseCharacter entry)
        {
            if(entry==null)return;var version=++bindingVersion;interaction?.Cancel();interaction?.Dispose();interaction=CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
            CurrentCharacter=new RoleplayProfile{CharacterId=CharacterIdFromOutfit(entry.id),DisplayName=entry.displayName,Languages=ChatJson.Clone(configuration.RemoteMemory.Languages)};
            try {await Ready;if(version!=bindingVersion)return;if(IsConnected)await BindCharacterAsync(interaction.Token);NotifyRemote();}
            catch(OperationCanceledException){}catch(MemoryApiException error){Report(error.Code);}catch(Exception){Report("character_load_failed");}
        }
        public static string CharacterIdFromOutfit(string outfitId)
        {if(string.IsNullOrWhiteSpace(outfitId))throw new ArgumentException("Missing character.");return outfitId.Split('-')[0];}
        public async Task ConfigureAsync(ChatConfiguration config,CancellationToken ct=default)
        {
            await Ready;await configurationGate.WaitAsync(ct);
            try {var copy=ChatJson.Clone(config);ChatConfigurationStore.Validate(copy);await configStore.SaveAsync(copy,ct);configuration=copy;}
            finally{configurationGate.Release();}
        }
        public async Task ConfigureBackendAsync(string address,string token,bool expectMock,bool allowDevelopmentHttp,CancellationToken ct=default)
        {
            await Ready;var config=Configuration;config.RemoteMemory.BaseUrl=(address??"").Trim();config.RemoteMemory.ExpectMock=expectMock;config.RemoteMemory.AllowDevelopmentHttp=allowDevelopmentHttp;
            MemoryApiClient.ValidateConfiguration(config.RemoteMemory);
            if(!string.IsNullOrWhiteSpace(token))await Credentials.WriteAsync(config.RemoteMemory.SecretId,token,ct);
            await ConfigureAsync(config,ct);DisconnectBackend();
        }
        public async Task ConnectBackendAsync(CancellationToken ct=default)
        {
            await Ready;if(!IsReady)throw new MemoryApiException("not_ready","应用尚未准备好。");
            DisconnectBackend();var connecting=connectionVersion;var api=new MemoryApiClient(transport,Credentials,Configuration.RemoteMemory);
            var info=await api.ServerInfoAsync(ct);var mode=(string)info["provider_mode"];
            if(mode!="mock" && mode!="real")throw new MemoryApiException("unknown_provider_mode","后端未声明测试或真实模型模式。");
            if((mode=="mock")!=configuration.RemoteMemory.ExpectMock)throw new MemoryApiException("provider_mode_mismatch","后端运行模式与所选测试标志不一致，尚未发送聊天。");
            var characters=await api.CharactersAsync(ct);var branches=await api.BranchesAsync(ct);
            var token=await Credentials.ReadAsync(configuration.RemoteMemory.SecretId,ct);string cacheScope;
            using(var sha=SHA256.Create())cacheScope=BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(configuration.RemoteMemory.BaseUrl+"\n"+token))).Replace("-","").ToLowerInvariant();
            if(connecting!=connectionVersion)throw new OperationCanceledException("Connection selection changed.");
            cursorStore=new AtomicJsonStore(System.IO.Path.Combine(storageRoot,"RemoteMemoryCursor",cacheScope));
            await RemoteCursorCheckpoint.ScrubExistingAsync(cursorStore,ct);
            if(connecting!=connectionVersion)throw new OperationCanceledException("Connection selection changed.");
            BackendCapabilities=(info["capabilities"] as JArray)?.Values<string>().Where(v=>!string.IsNullOrEmpty(v)).ToArray()??Array.Empty<string>();
            RemoteApi=api;RemoteCharacters=characters.Items;RemoteBranches=branches.Items;BackendMode=mode;IsConnected=true;LastErrorCode="";
            if(CurrentCharacter!=null)await BindCharacterAsync(ct);NotifyRemote();
        }
        public void DisconnectBackend()
        {connectionVersion++;branchSelectionVersion++;InvalidatePresentation();RemoteChat?.Dispose();RemoteChat=null;RemoteApi=null;ActiveBranch=null;IsConnected=false;BackendMode="unconfigured";BackendCapabilities=Array.Empty<string>();NotifyRemote();}
        async Task BindCharacterAsync(CancellationToken ct)
        {
            var local=CurrentCharacter??throw new MemoryApiException("character_not_ready","角色尚未就绪。");
            var bindings=configuration.RemoteMemory.CharacterBindings;
            string serverId=bindings.TryGetValue(local.CharacterId,out var mapped)?mapped:RemoteCharacters.FirstOrDefault(c=>c.ModelCharacterId==local.CharacterId)?.Id;
            if(string.IsNullOrEmpty(serverId))throw new MemoryApiException("character_not_registered","后端没有此角色的映射，请在服务角色目录中配置 model_id。");
            var selected=configuration.RemoteMemory.SelectedBranches.TryGetValue(local.CharacterId,out var selectedId)?RemoteBranches.FirstOrDefault(b=>b.Id==selectedId && b.CharacterId==serverId):null;
            selected=selected??RemoteBranches.FirstOrDefault(b=>b.CharacterId==serverId && b.Status=="active");
            if(selected==null) {
                if(!createBranchRequests.TryGetValue(serverId,out var key)){key=Guid.NewGuid().ToString();createBranchRequests[serverId]=key;}
                selected=await RemoteApi.CreateBranchAsync(serverId,local.DisplayName,key,ct);createBranchRequests.Remove(serverId);RemoteBranches.Add(selected);
            }
            await SelectBranchAsync(selected.Id,ct);
        }
        public async Task SelectBranchAsync(string branchId,CancellationToken ct=default)
        {
            EnsureConnected();var selected=++branchSelectionVersion;var selectedConnection=connectionVersion;var selectedCharacter=CurrentCharacter?.CharacterId;var api=RemoteApi;var branch=await api.BranchAsync(branchId,ct);
            if(selected!=branchSelectionVersion || selectedConnection!=connectionVersion || selectedCharacter!=CurrentCharacter?.CharacterId)throw new OperationCanceledException("Character selection changed.");
            var character=RemoteCharacters.FirstOrDefault(c=>c.Id==branch.CharacterId);
            if(CurrentCharacter==null || character==null || character.ModelCharacterId!=CurrentCharacter.CharacterId && (!configuration.RemoteMemory.CharacterBindings.TryGetValue(CurrentCharacter.CharacterId,out var mapped) || mapped!=branch.CharacterId))throw new MemoryApiException("character_mismatch","该分支属于其他角色。");
            InvalidatePresentation();RemoteChat?.Dispose();ActiveBranch=branch;
            int polls=0;while(branch.Status=="initializing" && polls++<60){await Task.Delay(500,ct);branch=await api.BranchAsync(branch.Id,ct);if(selected!=branchSelectionVersion || selectedConnection!=connectionVersion || selectedCharacter!=CurrentCharacter?.CharacterId)throw new OperationCanceledException("Character selection changed.");ActiveBranch=branch;}
            if(branch.Status!="active")throw new MemoryApiException("branch_not_active","分支尚未就绪，请稍后刷新。");
            if(branch.LanguageSettings!=null)CurrentCharacter.Languages=MemoryApiJson.Deserialize<LanguageSettings>(branch.LanguageSettings.ToString());
            string key="turn_"+branch.Id;var store=cursorStore;
            var controller=new RemoteChatController(api,cursor=>RemoteCursorCheckpoint.SaveAsync(store,key,cursor,CancellationToken.None));
            var saved=await RemoteCursorCheckpoint.ReadAsync(store,key,branch.Id,ct);controller.RestoreCursor(saved);
            if(selected!=branchSelectionVersion || selectedConnection!=connectionVersion || selectedCharacter!=CurrentCharacter?.CharacterId){controller.Dispose();throw new OperationCanceledException("Character selection changed.");}
            RemoteChat=controller;controller.Event+=e=>HandleRemoteEvent(controller,e);
            var config=Configuration;config.RemoteMemory.SelectedBranches[CurrentCharacter.CharacterId]=branch.Id;await ConfigureAsync(config,ct);NotifyRemote();
        }
        public async Task RefreshBranchAsync(CancellationToken ct=default)
        {EnsureConnected();if(ActiveBranch==null)return;var id=ActiveBranch.Id;var version=bindingVersion;var api=RemoteApi;var branch=await api.BranchAsync(id,ct);var branches=await api.BranchesAsync(ct);if(version!=bindingVersion || api!=RemoteApi)return;ActiveBranch=branch;RemoteBranches=branches.Items;NotifyRemote();}
        public async Task RefreshSessionsAsync(CancellationToken ct=default)
        {EnsureConnected();var api=RemoteApi;var result=await api.BranchesAsync(ct);if(api!=RemoteApi)return;RemoteBranches=result.Items;NotifyRemote();}
        public async Task CreateSessionAsync(string label,CancellationToken ct=default)
        {
            EnsureBranch();var api=RemoteApi;var character=ActiveBranch.CharacterId;var local=CurrentCharacter.CharacterId;
            string operation="session:"+character+":"+(label??"");var id=RequestKey(operation);
            var created=await api.CreateBranchAsync(character,string.IsNullOrWhiteSpace(label)?"新会话":label.Trim(),id,ct);
            mutationRequests.Remove(operation);
            if(api!=RemoteApi || CurrentCharacter?.CharacterId!=local)return;
            if(!RemoteBranches.Any(b=>b.Id==created.Id))RemoteBranches.Add(created);
            await SelectBranchAsync(created.Id,ct);
        }
        public async Task SetLanguagesAsync(LanguageSettings settings,CancellationToken ct=default)
        {EnsureBranch();await RemoteApi.LanguageSettingsAsync(ActiveBranch.Id,settings,ActiveBranch.Revision,ct);CurrentCharacter.Languages=ChatJson.Clone(settings);var config=Configuration;config.RemoteMemory.Languages=ChatJson.Clone(settings);await ConfigureAsync(config,ct);await RefreshBranchAsync(ct);}
        public Task SetApiKeyAsync(string secretId,string value,CancellationToken ct=default)=>Credentials.WriteAsync(secretId,value,ct);
        public Task<ChatTurnResult> SendAsync(string text,IEnumerable<ChatAttachment> files=null,CancellationToken ct=default)
        {
            if(files!=null && files.Any())throw new MemoryApiException("attachments_not_supported","新后端当前只接受文字；附件不会自动上传。");
            EnsureBranch();return RunAsync(token=>RemoteChat.SendAsync(ActiveBranch.Id,text,ActiveBranch.Revision,token),ct);
        }
        public Task<ChatTurnResult> ResumeRemoteAsync(CancellationToken ct=default)
        {EnsureBranch();return RunAsync(token=>RemoteChat.ResumeAsync(token),ct);}
        public Task<ChatTurnResult> RetryAsync(CancellationToken ct=default)
        {EnsureBranch();return RunAsync(token=>RemoteChat.RetryAsync(token),ct);}
        public Task<ChatTurnResult> ContinueAsync(CancellationToken ct=default)=>SendAsync("请继续。",ct:ct);
        async Task<ChatTurnResult> RunAsync(Func<CancellationToken,Task<RemoteTurn>> execute,CancellationToken ct)
        {
            EnsureBranch();var version=bindingVersion;var controller=RemoteChat;var branch=ActiveBranch.Id;var character=CurrentCharacter.CharacterId;var config=Configuration;
            using(var turn=CancellationTokenSource.CreateLinkedTokenSource(ct,lifetime.Token,interaction.Token)) {
                Speech.Cancel();RemoteTurn result;
                try{result=await execute(turn.Token);}catch(MemoryApiException error){Report(error.Code);throw;}
                if(version!=bindingVersion || controller!=RemoteChat)return new ChatTurnResult{Status="cancelled",ErrorCode="scope_changed"};
                ActiveBranch.Revision=result.BranchRevision;var final=result.Messages.LastOrDefault(m=>m.Role=="assistant");
                var message=new ChatMessage{Id=final?.Id??"",TurnId=result.TurnId??result.Id,Role="assistant",Text=final?.Content??result.DraftText??"",Status=result.Status=="completed"?"complete":result.Status};
                message.Segments=DialogueParser.Parse(message.Text,CurrentCharacter,result.Status=="completed");
                streamingRenderer.Clear();activeTurn=message.TurnId;PublishChat(new ChatEvent{Kind="finished",CharacterId=character,TurnId=message.TurnId,Status=message.Status,Segments=message.Segments});
                if(result.Status=="completed" && config.AutoSpeak)_=SpeakAsync(message,config.Speech,branch,version,interaction.Token);
                else if(result.Status=="completed")OnPerformance(character,message.TurnId,message.Segments.SelectMany(s=>s.Cues).ToList());
                NotifyRemote();return new ChatTurnResult{Message=message,Status=message.Status,ErrorCode=result.ErrorCode};
            }
        }
        void HandleRemoteEvent(RemoteChatController owner,RemoteStreamEvent evt)
        {
            var version=bindingVersion;var profile=CurrentCharacter;
            if(evt.Kind=="delta" || evt.Kind=="recovered") {
                if(owner==RemoteChat && ActiveBranch?.Id==owner.Cursor?.BranchId && profile!=null)
                    streamingRenderer.Queue(StreamScope(version,owner.Cursor.BranchId,profile.CharacterId),evt.TurnId,owner.Cursor.DraftText);
                return;
            }
            profile=ChatJson.Clone(profile);
            Dispatch(()=> {
                if(owner!=RemoteChat || version!=bindingVersion || profile==null || ActiveBranch?.Id!=owner.Cursor?.BranchId || profile.CharacterId!=CurrentCharacter?.CharacterId)return;
                if(RemoteChatController.IsTerminal(owner.Cursor?.Status) && (evt.Kind=="accepted" || evt.Kind=="delta" || evt.Kind=="recovered"))return;
                if(evt.Kind=="accepted"){activeTurn=evt.TurnId;PublishChat(new ChatEvent{Kind="started",CharacterId=profile.CharacterId,TurnId=evt.TurnId,Status="running"});}
                else if(evt.Kind=="reconnecting")PublishChat(new ChatEvent{Kind="reconnecting",CharacterId=profile.CharacterId,TurnId=evt.TurnId,Status="reconnecting"});
                NotifyRemote();
            });
        }
        static string StreamScope(long version,string branch,string character)=>version+":"+branch+":"+character;
        void Update()
        {
            var controller=RemoteChat;
            if(controller==null || CurrentCharacter==null || ActiveBranch==null)return;
            if(!streamingRenderer.TryFlush(StreamScope(bindingVersion,ActiveBranch.Id,CurrentCharacter.CharacterId),Time.realtimeSinceStartupAsDouble,out var turnId,out var text))return;
            if(controller.Cursor?.TurnId!=turnId || controller.Cursor.BranchId!=ActiveBranch.Id || RemoteChatController.IsTerminal(controller.Cursor.Status))return;
            PublishChat(new ChatEvent{Kind="text",CharacterId=CurrentCharacter.CharacterId,TurnId=turnId,Status="running",Segments=DialogueParser.Parse(text,CurrentCharacter,false)});
        }
        public async Task CancelRemoteAsync(CancellationToken ct=default)
        {
            Speech.Cancel();var controller=RemoteChat;if(controller==null)return;
            try {
                var result=await controller.CancelAsync(ct);
                if(controller==RemoteChat && ActiveBranch!=null) {
                    streamingRenderer.Clear();
                    await RefreshBranchAsync(ct);
                    if(result!=null)PublishChat(new ChatEvent{Kind="finished",CharacterId=CurrentCharacter.CharacterId,TurnId=result.TurnId??result.Id,Status=result.Status=="completed"?"complete":result.Status,Segments=DialogueParser.Parse(result.DraftText??result.AssistantText,CurrentCharacter,result.Status=="completed")});
                }
            }catch(MemoryApiException error){Report(error.Code);throw;}NotifyRemote();
        }
        public void Cancel(){Speech?.Cancel();_ = CancelAndReportAsync();}
        async Task CancelAndReportAsync(){try{if(lifetime!=null)await CancelRemoteAsync(lifetime.Token);}catch(OperationCanceledException){}catch(Exception){Report("cancel_unconfirmed");}}
        public Task ReplayAsync(CancellationToken ct=default){EnsureBranch();return Speech.ReplayAsync(ActiveBranch.Id,CurrentCharacter.CharacterId,ct);}
        public async Task<RemoteSnapshot> CreateSnapshotAsync(string label,CancellationToken ct=default)
        {
            EnsureBranch();var branch=ActiveBranch.Id;var controller=RemoteChat;var api=RemoteApi;var version=bindingVersion;
            string operation="snapshot:"+branch+":"+label;string requestId=RequestKey(operation);
            void EnsureSnapshotScope()
            {
                ct.ThrowIfCancellationRequested();
                if(version!=bindingVersion || controller!=RemoteChat || api!=RemoteApi || ActiveBranch?.Id!=branch)
                    throw new OperationCanceledException("Snapshot branch selection changed.");
            }
            // Snapshot means the current complete boundary. Background extraction can
            // advance this revision after chat completion, so refresh before submission.
            await RefreshBranchAsync(ct);EnsureSnapshotScope();
            for(int attempt=0;;attempt++) {
                try {
                    var result=await api.CreateSnapshotAsync(branch,label,ActiveBranch.Revision,requestId,ct);
                    EnsureSnapshotScope();mutationRequests.Remove(operation);await RefreshBranchAsync(ct);EnsureSnapshotScope();return result;
                }
                catch(MemoryApiException error) when(error.Code=="revision_conflict" && attempt==0) {
                    EnsureSnapshotScope();await RefreshBranchAsync(ct);EnsureSnapshotScope();
                }
            }
        }
        public async Task RestoreSnapshotAsync(string snapshotId,CancellationToken ct=default)
        {EnsureBranch();string op="fork:"+snapshotId;var fork=await RemoteApi.ForkAsync(snapshotId,"恢复的时间线",RequestKey(op),ct);mutationRequests.Remove(op);await SelectBranchAsync(fork.BranchId,ct);}
        string RequestKey(string operation){if(!mutationRequests.TryGetValue(operation,out var value)){value=Guid.NewGuid().ToString();mutationRequests[operation]=value;}return value;}
        public async Task CorrectMemoryAsync(RemoteMemoryItem item,string text,CancellationToken ct=default)
        {EnsureBranch();var version=bindingVersion;var branch=ActiveBranch.Id;var controller=RemoteChat;await RemoteApi.CorrectAsync(branch,item.Id,text,item.BranchRevision,ct);if(version!=bindingVersion || controller!=RemoteChat)return;controller.Detach();await RefreshBranchAsync(ct);}
        public async Task ForgetMemoryAsync(RemoteMemoryItem item,CancellationToken ct=default)
        {EnsureBranch();var version=bindingVersion;var branch=ActiveBranch.Id;var controller=RemoteChat;await RemoteApi.ForgetAsync(branch,item.Id,item.BranchRevision,ct);if(version!=bindingVersion || controller!=RemoteChat)return;controller.Detach();Speech.Cancel();await RefreshBranchAsync(ct);}
        public async Task SetAutoMemoryAsync(bool enabled,CancellationToken ct=default)
        {EnsureBranch();await RemoteApi.MemorySettingsAsync(ActiveBranch.Id,enabled,ActiveBranch.Revision,ct);await RefreshBranchAsync(ct);}
        // Old save APIs are explicit archive boundaries; none upload or double-write remote history.
        public Task<bool> UndoAsync(CancellationToken ct=default)=>Task.FromException<bool>(new MemoryApiException("use_snapshot_branch","新系统通过快照创建分支恢复，不原地撤回已提交历史。"));
        public Task LoadSlotAsync(int index,CancellationToken ct=default)=>Task.FromException(new MemoryApiException("legacy_archive_only","旧存档仅供本地归档，请使用快照面板切换新分支。"));
        public Task ImportAsync(string json,CancellationToken ct=default)=>Task.FromException(new MemoryApiException("migration_requires_explicit_import","旧存档不会自动上传；需使用单独的显式迁移流程。"));
        public Task ClearAsync(bool memoryToo=false,CancellationToken ct=default)=>Task.FromException(new MemoryApiException("use_memory_management","请使用记忆面板逐条遗忘或创建新的时间线。"));
        public Task InstallLocalEmbeddingModelAsync(string sourceDirectory,CancellationToken ct=default)=>Task.FromException(new MemoryApiException("server_memory_only","新记忆系统的检索模型由服务端管理。"));
        async Task SpeakAsync(ChatMessage message,TtsProfile tts,string scope,long version,CancellationToken ct)
        {
            try {
                var profile=ChatJson.Clone(CurrentCharacter);var key=await Credentials.ReadAsync(tts.SecretId,ct);Diagnostics.RegisterSecret(key);
                if(version!=bindingVersion || activeTurn!=message.TurnId)return;
                var requests=message.Segments.Where(s=>s.Kind==SegmentKind.Dialogue && (s.CharacterId==profile.CharacterId || string.IsNullOrEmpty(s.CharacterId))).Select(s=>new SpeechRequest{ScopeId=scope,CharacterId=profile.CharacterId,TurnId=message.TurnId,SegmentId=s.Index.ToString(),OriginalOrdinal=s.Index,Text=s.Text,Language=profile.Languages.Reply,Profile=tts,ApiKey=key,Cues=s.Cues}).ToList();
                await Speech.PlayAsync(requests,ct);
            }catch(OperationCanceledException){}catch(SpeechException error){Report("speech_"+error.Kind.ToString().ToLowerInvariant());}catch(Exception){Report("speech_failed");}
        }
        void HandleSpeech(SpeechEvent evt)
        {var version=bindingVersion;Dispatch(()=>{if(version!=bindingVersion || evt.Request==null || CurrentCharacter?.CharacterId!=evt.Request.CharacterId || ActiveBranch?.Id!=evt.Request.ScopeId)return;if(evt.IsReplay && evt.Kind=="started")activeTurn=evt.Request.TurnId;if(activeTurn!=evt.Request.TurnId)return;if(evt.Progress!=null)OnSpeechLevel(evt.Request.CharacterId,evt.Request.TurnId,evt.Progress.Level,evt.Progress.NormalizedProgress);if(evt.Cues!=null)OnPerformance(evt.Request.CharacterId,evt.Request.TurnId,evt.Cues);});}
        void EnsureConnected(){if(!IsConnected || RemoteApi==null)throw new MemoryApiException("backend_not_connected","请先连接新的聊天记忆服务。");}
        void EnsureBranch(){EnsureConnected();if(ActiveBranch?.Status!="active" || RemoteChat==null || CurrentCharacter==null)throw new MemoryApiException("branch_not_ready","请先选择就绪的角色分支。");}
        void InvalidatePresentation(){bindingVersion++;streamingRenderer.Clear();Speech?.Cancel();Speech?.ClearCache();activeTurn=null;}
        void PublishChat(ChatEvent evt){if(SynchronizationContext.Current==main)ChatChanged?.Invoke(evt);else Dispatch(()=>ChatChanged?.Invoke(evt));}
        void NotifyRemote(){Dispatch(()=>RemoteChanged?.Invoke());}
        void Dispatch(Action action){if(lifetime==null || lifetime.IsCancellationRequested)return;main.Post(_=>{if(lifetime!=null && !lifetime.IsCancellationRequested)try{action();}catch{Report("presentation_callback_failed");}},null);}
        void Report(string code){LastErrorCode=code;Diagnostics?.Record(new DiagnosticEntry{Operation="remote_memory",Code=code,Level="warning"});Dispatch(()=>IntegrationError?.Invoke(code));}
        public void OnTurnStarted(string characterId,string turnId){activeTurn=turnId;}
        public void OnText(string characterId,string turnId,IReadOnlyList<DialogueSegment> segments,bool complete){}
        public void OnPerformance(string characterId,string turnId,IReadOnlyList<PerformanceCue> cues)=>Performance?.Invoke(characterId,turnId,cues);
        public void OnSpeechLevel(string characterId,string turnId,float level,float progress)=>SpeechLevel?.Invoke(characterId,turnId,level,progress);
        public void OnTurnStopped(string characterId,string turnId,string reason){if(reason!="complete")Speech?.Cancel();}
        void OnApplicationPause(bool paused){if(paused){RemoteChat?.Detach();Speech?.Cancel();}}
        void OnDestroy(){if(showcase!=null){showcase.CharacterSelectionRequested-=OnSelection;showcase.CharacterLoaded-=OnLoaded;}lifetime?.Cancel();interaction?.Cancel();RemoteChat?.Dispose();Speech?.Dispose();speechHttp?.Dispose();transport?.Dispose();interaction?.Dispose();lifetime?.Dispose();lifetime=null;}
    }
}
