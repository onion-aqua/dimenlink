using System;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public sealed class RemoteChatController : IDisposable
    {
        readonly MemoryApiClient api;readonly ChatStreamClient stream;readonly Func<RemoteTurnCursor,Task> checkpoint;
        CancellationTokenSource observation;readonly SemaphoreSlim serial=new SemaphoreSlim(1,1);
        public RemoteTurnCursor Cursor {get;private set;}
        public bool IsBusy {get;private set;}
        public event Action<RemoteStreamEvent> Event;
        public RemoteChatController(MemoryApiClient api,Func<RemoteTurnCursor,Task> checkpoint=null)
        {this.api=api;stream=new ChatStreamClient(api);this.checkpoint=checkpoint;}
        public void RestoreCursor(RemoteTurnCursor cursor)
        {if(IsBusy)throw new InvalidOperationException("An observation is active.");Cursor=ChatJson.Clone(cursor);}
        public Task<RemoteTurn> SendAsync(string branch,string text,long revision,CancellationToken ct=default)
        {
            if(string.IsNullOrWhiteSpace(text))throw new ArgumentException("请输入聊天内容。");
            if(Cursor!=null && !IsTerminal(Cursor.Status))throw new MemoryApiException("unresolved_turn","上一轮尚未确认完成，请恢复或取消该轮次。");
            return RunAsync(new RemoteTurnCursor{BranchId=branch,SubmittedText=text,ClientRequestId=Guid.NewGuid().ToString(),ExpectedBranchRevision=revision},ct);
        }
        public Task<RemoteTurn> ResumeAsync(CancellationToken ct=default)
        {if(Cursor==null)throw new MemoryApiException("no_pending_turn","没有待恢复的请求。");return RunAsync(Cursor,ct);}
        public async Task<RemoteTurn> RetryAsync(CancellationToken ct=default)
        {
            var prior=Cursor;if(prior==null)throw new MemoryApiException("no_failed_turn","没有可重试的轮次。");
            if(string.IsNullOrEmpty(prior.TurnId)) {
                if(prior.Status=="rejected")throw new MemoryApiException("turn_not_retryable","上次输入未被接受，请重新输入后发送。");
                return await ResumeAsync(ct).ConfigureAwait(false);
            }
            if(IsBusy)throw new MemoryApiException("branch_busy","当前轮次仍在进行。");
            var state=await api.TurnAsync(prior.TurnId,ct).ConfigureAwait(false);
            if(state.BranchId!=prior.BranchId || !ReferenceEquals(prior,Cursor))throw new MemoryApiException("branch_mismatch","当前分支已改变。");
            if(state.Status!="failed" && state.Status!="cancelled" && state.Status!="interrupted")throw new MemoryApiException("turn_not_retryable","只有失败、取消或中断的轮次可以重试。");
            var input=state.Messages.Find(m=>m.Role=="user");
            if(input==null || input.Deleted || string.IsNullOrWhiteSpace(input.Content))throw new MemoryApiException("source_deleted","原输入已删除，不能从本机缓存重新提交。");
            // The dedicated server endpoint rechecks source deletion at submission time.
            return await RunAsync(new RemoteTurnCursor{BranchId=prior.BranchId,ClientRequestId=Guid.NewGuid().ToString(),RetryOfTurnId=prior.TurnId,ExpectedBranchRevision=state.BranchRevision},ct).ConfigureAwait(false);
        }
        async Task<RemoteTurn> RunAsync(RemoteTurnCursor cursor,CancellationToken ct)
        {
            if(!await serial.WaitAsync(0,ct).ConfigureAwait(false))throw new MemoryApiException("branch_busy","当前轮次仍在进行。");
            using(var source=CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                observation=source;IsBusy=true;Cursor=cursor;
                try {
                    bool alreadyAccepted=!string.IsNullOrEmpty(cursor.TurnId);await Save().ConfigureAwait(false);
                    if(string.IsNullOrEmpty(cursor.TurnId)) {
                        if(cursor.Status=="rejected")throw new MemoryApiException("turn_not_retryable","上次输入未被接受，请重新输入后发送。");
                        var accepted=await SubmitCursorAsync(cursor,source.Token).ConfigureAwait(false);
                        cursor.TurnId=accepted.TurnId;cursor.Status=accepted.Status;await Save().ConfigureAwait(false);
                    }
                    if(alreadyAccepted || IsTerminal(cursor.Status)) {
                        var state=await api.TurnAsync(cursor.TurnId,source.Token).ConfigureAwait(false);
                        if(state.BranchId!=cursor.BranchId)throw new MemoryApiException("branch_mismatch","轮次不属于当前分支。");
                        if(state.IsTerminal) {
                            cursor.Status=state.Status;bool deleted=state.Messages.Exists(m=>m.Deleted);
                            cursor.DraftText=deleted?"":state.Status=="completed"?state.AssistantText:state.DraftText??"";
                            if(deleted)cursor.SubmittedText="";await Save().ConfigureAwait(false);
                            if(deleted)throw new MemoryApiException("source_deleted","该轮次原文已删除，不恢复旧事件正文。");
                            return state;
                        }
                    }
                    Event?.Invoke(new RemoteStreamEvent{Kind="accepted",TurnId=cursor.TurnId,Payload=new Newtonsoft.Json.Linq.JObject{["turn_id"]=cursor.TurnId}});
                    return await stream.FollowAsync(cursor,checkpoint,e=>Event?.Invoke(e),source.Token).ConfigureAwait(false);
                } catch(MemoryApiException error) {
                    if(string.IsNullOrEmpty(cursor.TurnId) && error.StatusCode>=400 && error.StatusCode<500 && !error.OutcomeUnknown) {cursor.Status="rejected";await Save().ConfigureAwait(false);}
                    throw;
                } finally {IsBusy=false;if(ReferenceEquals(observation,source))observation=null;serial.Release();}
            }
        }
        public async Task<RemoteTurn> CancelAsync(CancellationToken ct=default)
        {
            Detach();await serial.WaitAsync(ct).ConfigureAwait(false);
            try {
                var cursor=Cursor;if(cursor==null)return null;
                if(cursor.Status=="rejected")return new RemoteTurn{BranchId=cursor.BranchId,Status="cancelled",DraftText=""};
                if(string.IsNullOrEmpty(cursor.TurnId)) {
                    // A timed-out submit may already exist. Resolve the same idempotency key before cancelling it.
                    var accepted=await SubmitCursorAsync(cursor,ct).ConfigureAwait(false);
                    cursor.TurnId=accepted.TurnId;await Save().ConfigureAwait(false);
                }
                var result=await api.CancelAsync(cursor.TurnId,ct).ConfigureAwait(false);cursor.Status=result.Status;cursor.DraftText=result.DraftText??cursor.DraftText;
                await Save().ConfigureAwait(false);return result;
            } finally {serial.Release();}
        }
        public void Detach() {try{observation?.Cancel();}catch(ObjectDisposedException){}}
        Task<RemoteAcceptedTurn> SubmitCursorAsync(RemoteTurnCursor cursor,CancellationToken ct)=>string.IsNullOrEmpty(cursor.RetryOfTurnId)
            ?api.SubmitAsync(cursor.BranchId,new RemoteTurnSubmission{ClientRequestId=cursor.ClientRequestId,Text=cursor.SubmittedText,ExpectedBranchRevision=cursor.ExpectedBranchRevision},ct)
            :api.RetryTurnAsync(cursor.RetryOfTurnId,cursor.ClientRequestId,cursor.ExpectedBranchRevision,ct);
        Task Save()=>checkpoint==null?Task.CompletedTask:checkpoint(Cursor);
        public static bool IsTerminal(string status)=>status=="completed" || status=="cancelled" || status=="failed" || status=="interrupted" || status=="replaced" || status=="rejected";
        public void Dispose(){Detach();}
    }
}
