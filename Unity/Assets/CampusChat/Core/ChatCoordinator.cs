using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class ChatEvent
    {
        public string Kind;
        public string CharacterId;
        public string TurnId;
        public string Status;
        public IReadOnlyList<DialogueSegment> Segments;
        public TokenUsage Usage;
    }
    public sealed class ChatTurnResult
    {
        public ChatMessage Message;
        public string Status;
        public string ErrorCode;
        public TokenUsage Usage;
    }
    /// <summary>Serializes conversation mutations; providers, tools and UI never own the live save.</summary>
    public sealed class ChatCoordinator : IDisposable
    {
        readonly ILlmProvider provider;
        readonly ICredentialStore credentials;
        readonly ConversationRepository repository;
        readonly ChatAttachmentStore attachments;
        readonly HybridMemoryRetriever retriever;
        readonly MemoryService memory;
        readonly DialogueLanguageService languages;
        readonly IChatDiagnostics diagnostics;
        readonly SemaphoreSlim operations = new SemaphoreSlim(1, 1);
        readonly object sync = new object();
        ConversationState state;
        RoleplayProfile character;
        CancellationTokenSource active;
        CancellationTokenSource maintenance;
        long generation;
        bool disposed;
        public ChatToolRegistry Tools { get; }
        public event Action<ChatEvent> Changed;
        public bool IsBusy { get; private set; }
        public Task MaintenanceTask { get; private set; } = Task.CompletedTask;
        public ConversationState Snapshot { get { lock(sync) return ChatJson.Clone(state); } }
        public RoleplayProfile Character { get { lock(sync) return ChatJson.Clone(character); } }

        public ChatCoordinator(ILlmProvider provider, ICredentialStore credentials, ConversationRepository repository,
            ChatAttachmentStore attachments = null, HybridMemoryRetriever retriever = null, ChatToolRegistry tools = null, IChatDiagnostics diagnostics = null)
        {
            this.provider = provider ?? throw new ArgumentNullException(nameof(provider));
            this.credentials = credentials ?? throw new ArgumentNullException(nameof(credentials));
            this.repository = repository ?? throw new ArgumentNullException(nameof(repository));
            this.attachments = attachments;
            this.retriever = retriever ?? new HybridMemoryRetriever();
            Tools = tools ?? ChatToolRegistry.CreateDefault(this.retriever);
            this.diagnostics = diagnostics ?? new BoundedChatDiagnostics();
            memory = new MemoryService(provider); languages = new DialogueLanguageService(provider,this.diagnostics);
        }
        void EnsureAlive() { if(disposed) throw new ObjectDisposedException(nameof(ChatCoordinator)); }
        void Emit(ChatEvent value)
        {
            var handlers = Changed;
            if(handlers == null) return;
            foreach(Action<ChatEvent> handler in handlers.GetInvocationList()) try { handler(value); } catch { /* Presentation cannot invalidate a saved reply. */ }
        }
        public void Cancel()
        {
            lock(sync) { active?.Cancel(); maintenance?.Cancel(); }
        }
        public async Task SwitchCharacterAsync(string id, string displayName = null, CancellationToken ct = default)
        {
            EnsureAlive(); Cancel(); await operations.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                var loaded = await repository.LoadAsync(id,ct).ConfigureAwait(false);
                var profile = await repository.LoadProfileAsync(id,ct).ConfigureAwait(false);
                if(!string.IsNullOrWhiteSpace(displayName)) profile.DisplayName = displayName;
                lock(sync) { generation++; state = loaded; character = profile; }
                Emit(new ChatEvent { Kind = "character", CharacterId = id, Status = "ready" });
            }
            finally { operations.Release(); }
        }
        public async Task UpdateCharacterAsync(RoleplayProfile profile, CancellationToken ct = default)
        {
            EnsureAlive(); Cancel(); await operations.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                if(state == null || profile?.CharacterId != state.CharacterId) throw new ArgumentException("Character ownership mismatch.");
                var copy = ChatJson.Clone(profile); await repository.SaveProfileAsync(copy,ct).ConfigureAwait(false);
                lock(sync) { generation++; character = copy; }
            }
            finally { operations.Release(); }
        }
        public Task<ChatTurnResult> SendAsync(string text,LlmProfile model,IEnumerable<ChatAttachment> files = null,CancellationToken ct = default) => RunTurnAsync(text,model,files,false,ct);
        public Task<ChatTurnResult> RetryAsync(LlmProfile model,CancellationToken ct = default) => RunTurnAsync(null,model,null,true,ct);
        public Task<ChatTurnResult> ContinueAsync(LlmProfile model,CancellationToken ct = default) => RunTurnAsync("请从刚才停下的位置继续，不要重复已有内容。",model,null,false,ct);

        async Task<ChatTurnResult> RunTurnAsync(string text,LlmProfile model,IEnumerable<ChatAttachment> files,bool retry,CancellationToken ct)
        {
            EnsureAlive();
            if(!await operations.WaitAsync(0,ct).ConfigureAwait(false)) throw new ChatServiceException("busy","当前操作尚未完成。");
            CancellationTokenSource source = null; ConversationState working = null; ChatMessage reply = null;
            var watch = Stopwatch.StartNew(); var raw = ""; long version = 0; LlmRequest request = null; RoleplayProfile profile = null;
            var result = new ChatTurnResult { Status = "failed", Usage = new TokenUsage() };
            try
            {
                if(state == null) throw new InvalidOperationException("Select a character first.");
                lock(sync)
                {
                    maintenance?.Cancel(); version = ++generation; working = ChatJson.Clone(state); profile = ChatJson.Clone(character);
                    source = CancellationTokenSource.CreateLinkedTokenSource(ct); active = source; IsBusy = true;
                }
                source.CancelAfter(TimeSpan.FromSeconds(Math.Max(1,Math.Min(1800,(model?.TimeoutSeconds ?? 180) + 100))));
                var token = source.Token;
                var originals = files?.ToList();
                List<ChatAttachment> selected;
                if(retry)
                {
                    var prior = working.Messages.LastOrDefault(m => m.IsUser);
                    if(prior == null) throw new ChatServiceException("no_turn","没有可重试的对话。");
                    text = prior.Text; selected = ChatJson.Clone(prior.Attachments); ConversationHistory.UndoLastTurn(working);
                }
                else selected = ChatJson.Clone(originals ?? new List<ChatAttachment>());
                if(string.IsNullOrWhiteSpace(text) && selected.Count == 0) throw new ChatServiceException("empty_input","请输入内容或添加附件。");
                if((text?.Length ?? 0) > 100000 || selected.Count > 10) throw new ChatServiceException("input_limit","输入超过长度或附件数量限制。");
                if(model == null || string.IsNullOrWhiteSpace(model.Model)) throw new ChatServiceException("missing_model","请先选择聊天模型。");
                // Persist in-memory attachment bytes before cloning. Saves contain references only.
                if(!retry && originals != null)
                    for(int i=0;i<originals.Count;i++) if(originals[i].Data != null)
                    {
                        if(attachments == null) throw new ChatServiceException("attachment_store_missing","尚未配置附件存储。");
                        var stored = await attachments.AddAsync(originals[i].Name,originals[i].MimeType,originals[i].Data,token).ConfigureAwait(false);
                        selected[i].StorageKey = stored.StorageKey; selected[i].Size = stored.Size; selected[i].Name = stored.Name; selected[i].MimeType = stored.MimeType;
                    }
                var user = new ChatMessage { Text = text ?? "", Attachments = selected };
                profile.WeakContext |= model.WeakContext;
                ConversationHistory.BeginTurn(working,user);
                reply = new ChatMessage { Role = "assistant", TurnId = user.TurnId, Status = "pending" };
                Emit(new ChatEvent { Kind = "started", CharacterId = profile.CharacterId, TurnId = user.TurnId });
                var rag = profile.MemoryEnabled && profile.RagEnabled ? await retriever.SearchAsync(working,text ?? "",token).ConfigureAwait(false) : null;
                request = new LlmRequest { Profile = ChatJson.Clone(model), ApiKey = await credentials.ReadAsync(model.SecretId,token).ConfigureAwait(false), SystemPrompt = PromptComposer.Build(profile,working,text,rag?.Context), Messages = PromptComposer.SelectContext(working.Messages,model.WeakContext || profile.WeakContext), Tools = Tools.Definitions, Stream = true };
                if(diagnostics is BoundedChatDiagnostics bounded) bounded.RegisterSecret(request.ApiKey);
                attachments?.Hydrate(request.Messages);
                int calls = 0, responses = 0; LlmResponse response = null;
                for(int round=0;round<=10;round++)
                {
                    token.ThrowIfCancellationRequested(); raw = "";
                    response = await ChatCancellation.WaitAsync(provider.GenerateAsync(request,delta =>
                    {
                        if(token.IsCancellationRequested || version != generation) return;
                        if(delta.Kind == "text" && !string.IsNullOrEmpty(delta.Text))
                        {
                            raw += delta.Text;
                            Emit(new ChatEvent { Kind = "text", CharacterId = profile.CharacterId, TurnId = user.TurnId, Segments = DialogueParser.Parse(raw,profile,false) });
                        }
                    },token),token).ConfigureAwait(false);
                    Accumulate(result.Usage,response.Usage,responses++ == 0); raw = response.Text ?? "";
                    if(response.ToolCalls.Count == 0) break;
                    if(round == 10 || calls >= 10 || response.ToolCalls.Count > 32) throw new ChatServiceException("tool_limit","模型在工具禁用后仍请求工具或一次请求过多工具。");
                    if(response.ToolCalls.Any(c => string.IsNullOrWhiteSpace(c.Id)) || response.ToolCalls.Select(c => c.Id).Distinct().Count() != response.ToolCalls.Count) throw new ChatServiceException("invalid_tool_ids","模型返回的工具调用标识无效。");
                    request.Messages.Add(new ChatMessage { Role = "assistant", Text = response.Text, ToolCalls = ChatJson.Clone(response.ToolCalls), ProviderMetadata = ChatJson.Clone(response.ProviderMetadata) });
                    foreach(var call in response.ToolCalls)
                    {
                        var toolContext = new ChatToolContext { Conversation = working, Character = profile, TurnId = user.TurnId };
                        var toolText = calls >= 10 ? "{\"ok\":false,\"code\":\"tool_budget_exhausted\",\"message\":\"未执行：本轮工具额度已用完，请根据已有证据回答。\"}" : await ChatCancellation.WaitAsync(Tools.ExecuteAsync(call,toolContext,token),token).ConfigureAwait(false);
                        calls++;
                        request.Messages.Add(new ChatMessage { Role = "tool", Name = call.Name, ToolCallId = call.Id, Text = toolText });
                        Emit(new ChatEvent { Kind = "tool", CharacterId = profile.CharacterId, TurnId = user.TurnId, Status = call.Name });
                    }
                    if(calls >= 10 || round >= 9) request.Tools.Clear();
                }
                token.ThrowIfCancellationRequested();
                if(string.IsNullOrWhiteSpace(raw)) throw new ChatServiceException("empty_response","模型未返回可显示的正文。");
                reply.Segments = await languages.ProcessAsync(request,profile,raw,token).ConfigureAwait(false);
                reply.Text = DialogueParser.VisibleText(reply.Segments);
                if(string.IsNullOrWhiteSpace(reply.Text)) throw new ChatServiceException("empty_visible_response","模型正文仅包含隐藏内容。");
                reply.Translation = string.Join("\n",reply.Segments.Where(s => !string.IsNullOrWhiteSpace(s.Translation)).Select(s => s.Translation));
                reply.ProviderMetadata = ChatJson.Clone(response.ProviderMetadata); reply.Status = "complete";
                result.Status = "complete";
            }
            catch(OperationCanceledException) { result.Status = "cancelled"; result.ErrorCode = "cancelled"; }
            catch(ChatServiceException e) { result.ErrorCode = e.Code; }
            catch(Exception) { result.ErrorCode = "operation_failed"; }
            finally
            {
                try
                {
                    if(reply != null && working != null)
                    {
                        if(result.Status != "complete")
                        {
                            reply.Status = result.Status; reply.Segments = DialogueParser.Parse(raw,profile,true); reply.Text = DialogueParser.VisibleText(reply.Segments);
                            var user = working.Messages.Last(m => m.IsUser); working.State = (JObject)(user.TurnSnapshot?["state"]?.DeepClone() ?? new JObject());
                        }
                        ConversationHistory.CompleteTurn(working,reply);
                        lock(sync) { if(version == generation) state = working; }
                        try { await repository.SaveAsync(working).ConfigureAwait(false); }
                        catch { result.ErrorCode = "save_failed"; Emit(new ChatEvent { Kind = "storage_error", CharacterId = working.CharacterId, Status = "save_failed" }); }
                        result.Message = ChatJson.Clone(reply);
                        Emit(new ChatEvent { Kind = "finished", CharacterId = profile.CharacterId, TurnId = reply.TurnId, Status = result.Status, Segments = reply.Segments, Usage = result.Usage });
                        if(result.Status == "complete" && profile.MemoryEnabled && version == generation)
                        {
                            var maintenanceSource = new CancellationTokenSource(); lock(sync) maintenance = maintenanceSource;
                            MaintenanceTask = RefreshMemoryAsync(working,profile,request,version,maintenanceSource);
                        }
                    }
                    diagnostics.Record(new DiagnosticEntry { Operation = "chat", Code = result.ErrorCode ?? result.Status, DurationMilliseconds = watch.ElapsedMilliseconds, Usage = result.Usage });
                }
                finally { lock(sync) { if(ReferenceEquals(active,source)) active = null; IsBusy = false; } source?.Dispose(); operations.Release(); }
            }
            return result;
        }
        async Task RefreshMemoryAsync(ConversationState original,RoleplayProfile profile,LlmRequest template,long version,CancellationTokenSource source)
        {
            try
            {
                var copy = ChatJson.Clone(original);
                var refreshed = await memory.RefreshAsync(copy,profile,template,source.Token).ConfigureAwait(false);
                if(!refreshed.RecentAdded && !refreshed.LongTermUpdated && !refreshed.CheckpointAdvanced) return;
                await operations.WaitAsync(source.Token).ConfigureAwait(false);
                try
                {
                    lock(sync)
                    {
                        if(source.IsCancellationRequested || version != generation || !ReferenceEquals(state,original) || state.DataRevision != copy.DataRevision || state.MemoryEditRevision != copy.MemoryEditRevision) return;
                        state = copy;
                    }
                    await repository.SaveAsync(copy,source.Token).ConfigureAwait(false);
                    Emit(new ChatEvent { Kind = "memory", CharacterId = copy.CharacterId, Status = refreshed.Status });
                }
                finally { operations.Release(); }
            }
            catch(OperationCanceledException) { }
            catch { diagnostics.Record(new DiagnosticEntry { Operation = "memory", Code = "auxiliary_failed", Level = "warning" }); }
            finally { lock(sync) { if(ReferenceEquals(maintenance,source)) maintenance = null; } source.Dispose(); }
        }
        public async Task<bool> UndoAsync(CancellationToken ct = default)
        {
            EnsureAlive(); Cancel(); await operations.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                if(state == null) return false;
                var copy = Snapshot; var changed = ConversationHistory.UndoLastTurn(copy);
                await repository.SaveAsync(copy,ct).ConfigureAwait(false); lock(sync) { generation++; state = copy; }
                Emit(new ChatEvent { Kind = "history", CharacterId = copy.CharacterId, Status = "undone" }); return changed;
            }
            finally { operations.Release(); }
        }
        public async Task SaveSlotAsync(int index,string name,CancellationToken ct = default)
        {
            EnsureAlive(); await operations.WaitAsync(ct).ConfigureAwait(false);
            try { if(state == null) throw new InvalidOperationException(); await repository.SaveSlotAsync(state,index,name,ct).ConfigureAwait(false); }
            finally { operations.Release(); }
        }
        public Task LoadSlotAsync(int index,CancellationToken ct = default) => ReplaceAsync((id,t) => repository.LoadSlotAsync(id,index,t),ct);
        public Task ImportAsync(string json,CancellationToken ct = default) => ReplaceAsync((id,t) => Task.FromResult(repository.Import(json,id)),ct);
        public Task ClearAsync(bool memoryToo=false,CancellationToken ct = default) => ReplaceAsync((id,t) => { var copy = Snapshot; ConversationHistory.Clear(copy,memoryToo); return Task.FromResult(copy); },ct);
        public Task EditMemoryAsync(MemoryDocument memoryDocument,CancellationToken ct = default) => ReplaceAsync((id,t) => { var copy = Snapshot; copy.Memory = ChatJson.Clone(memoryDocument); MemoryTimeline.Rebuild(copy.Memory); copy.MemoryEditRevision++; return Task.FromResult(copy); },ct);
        async Task ReplaceAsync(Func<string,CancellationToken,Task<ConversationState>> load,CancellationToken ct)
        {
            EnsureAlive(); Cancel(); await operations.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                if(state == null) throw new InvalidOperationException(); var copy = await load(state.CharacterId,ct).ConfigureAwait(false);
                ConversationRepository.Validate(copy,state.CharacterId); await repository.SaveAsync(copy,ct).ConfigureAwait(false);
                lock(sync) { generation++; state = copy; } Emit(new ChatEvent { Kind = "history", CharacterId = copy.CharacterId, Status = "replaced" });
            }
            finally { operations.Release(); }
        }
        public string Export(bool includeHistory=true) { var copy = Snapshot; if(copy == null) throw new InvalidOperationException(); return repository.Export(copy,includeHistory); }
        public async Task<string> SuggestReplyAsync(LlmProfile model,CancellationToken ct = default)
        {
            EnsureAlive(); ConversationState copy; RoleplayProfile profile; long version;
            lock(sync) { copy = ChatJson.Clone(state); profile = ChatJson.Clone(character); version = generation; }
            if(copy == null) throw new InvalidOperationException();
            var request = new LlmRequest { Profile = ChatJson.Clone(model), ApiKey = await credentials.ReadAsync(model.SecretId,ct).ConfigureAwait(false), Purpose = "suggestion", Stream = false, SystemPrompt = "根据所给对话，为用户拟一条自然简短的下一句。只输出用户可编辑草稿，不扮演角色，不调用工具。", Messages = PromptComposer.SelectContext(copy.Messages,true) };
            request.Profile.OutputTokenLimit = 512; request.Profile.TimeoutSeconds = 30;
            var response = await ChatCancellation.WaitAsync(provider.GenerateAsync(request,null,ct),ct).ConfigureAwait(false);
            lock(sync) if(version != generation) throw new OperationCanceledException("Conversation changed.");
            return DialogueParser.VisibleText(DialogueParser.Parse(response.Text,profile));
        }
        static void Accumulate(TokenUsage target,TokenUsage value,bool first)
        {
            value = value ?? new TokenUsage();
            target.InputTokens = Sum(target.InputTokens,value.InputTokens,first); target.OutputTokens = Sum(target.OutputTokens,value.OutputTokens,first); target.TotalTokens = Sum(target.TotalTokens,value.TotalTokens,first);
            target.CachedInputTokens = Sum(target.CachedInputTokens,value.CachedInputTokens,first); target.CacheCreationInputTokens = Sum(target.CacheCreationInputTokens,value.CacheCreationInputTokens,first); target.ReasoningTokens = Sum(target.ReasoningTokens,value.ReasoningTokens,first);
        }
        // A multi-request total is unknown if any included request omitted that field.
        static long? Sum(long? a,long? b,bool first) => first ? b : a.HasValue && b.HasValue ? a + b : null;
        public void Dispose() { if(disposed) return; disposed = true; Cancel(); lock(sync) generation++; }
    }
}
