using System;
using System.IO;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public static class MemorySseReader
    {
        public static async Task ReadAsync(Stream stream,Func<RemoteStreamEvent,Task<bool>> receive,CancellationToken ct)
        {
            using(ct.Register(()=>{try{stream.Dispose();}catch{}}))
            using(var reader=new StreamReader(stream,new UTF8Encoding(false,true),true,4096,true)) {
                var data=new StringBuilder(); string type="message",id=null;
                while(true) {
                    ct.ThrowIfCancellationRequested(); var line=await reader.ReadLineAsync().ConfigureAwait(false);ct.ThrowIfCancellationRequested();
                    if(line==null || line.Length==0) {
                        if(data.Length>0) {
                            if(!long.TryParse(id,out var seq) || seq<1) throw new MemoryApiException("invalid_event","后端事件缺少有效顺序编号。");
                            JObject payload;try{payload=JObject.Parse(data.ToString().TrimEnd('\n'));}catch(Newtonsoft.Json.JsonException){throw new MemoryApiException("invalid_event","后端事件数据格式无效。");}
                            if(await receive(new RemoteStreamEvent{EventId=seq,Kind=type,TurnId=(string)payload["turn_id"],Payload=payload}).ConfigureAwait(false)) return;
                        }
                        data.Clear();type="message";id=null;if(line==null)return;continue;
                    }
                    if(line[0]=='\uFEFF')line=line.Substring(1);
                    if(line.Length==0 || line[0]==':')continue;
                    int colon=line.IndexOf(':');string field=colon<0?line:line.Substring(0,colon),value=colon<0?"":line.Substring(colon+1);
                    if(value.StartsWith(" ",StringComparison.Ordinal))value=value.Substring(1);
                    if(field=="id") {if(value.IndexOf('\0')<0)id=value;}
                    else if(field=="event")type=value;
                    else if(field=="data") {if(data.Length+value.Length>1024*1024)throw new MemoryApiException("event_too_large","后端事件超过大小限制。");data.Append(value).Append('\n');}
                }
            }
        }
    }
    public sealed class ChatStreamClient
    {
        readonly MemoryApiClient api;
        public int MaximumReconnects {get;set;}=6;
        public ChatStreamClient(MemoryApiClient api){this.api=api;}
        public async Task<RemoteTurn> FollowAsync(RemoteTurnCursor cursor,Func<RemoteTurnCursor,Task> checkpoint,Action<RemoteStreamEvent> onEvent,CancellationToken ct)
        {
            if(string.IsNullOrWhiteSpace(cursor?.TurnId))throw new ArgumentException("Missing accepted turn.");
            int reconnects=0;bool historyExpired=false;
            while(true) {
                ct.ThrowIfCancellationRequested();
                if(historyExpired) {
                    var state=await api.TurnAsync(cursor.TurnId,ct).ConfigureAwait(false);
                    ApplyState(cursor,state);if(checkpoint!=null)await checkpoint(cursor).ConfigureAwait(false);
                    onEvent?.Invoke(new RemoteStreamEvent{Kind="recovered",TurnId=cursor.TurnId,Payload=JObject.FromObject(state,Newtonsoft.Json.JsonSerializer.Create(MemoryApiJson.Settings))});
                    if(state.IsTerminal)return ValidateFinal(cursor,state);
                    await Task.Delay(750,ct).ConfigureAwait(false);continue;
                }
                bool terminal=false;
                try {
                    using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                        timeout.CancelAfter(TimeSpan.FromSeconds(90));
                        using(var request=await api.RequestAsync(HttpMethod.Get,"/v1/turns/"+Uri.EscapeDataString(cursor.TurnId)+"/events",null,timeout.Token).ConfigureAwait(false)) {
                            request.Headers.Accept.ParseAdd("text/event-stream");
                            if(cursor.EventId>0)request.Headers.TryAddWithoutValidation("Last-Event-ID",cursor.EventId.ToString(System.Globalization.CultureInfo.InvariantCulture));
                            using(var response=await api.SendHeadersAsync(request,timeout.Token).ConfigureAwait(false)) {
                                await MemoryApiClient.EnsureSuccessAsync(response,timeout.Token).ConfigureAwait(false);
                                using(var stream=await response.Content.ReadAsStreamAsync().ConfigureAwait(false))
                                await MemorySseReader.ReadAsync(stream,async evt=> {
                                    if(evt.TurnId!=cursor.TurnId)throw new MemoryApiException("turn_mismatch","收到其他轮次的事件，已停止读取。");
                                    if(evt.EventId<=cursor.EventId)return false;
                                    if(evt.Kind=="delta") {
                                        string delta=(string)evt.Payload["text"] ?? "";
                                        if((cursor.DraftText?.Length??0)+delta.Length>2*1024*1024)throw new MemoryApiException("response_too_large","回复超过显示限制。");
                                        cursor.DraftText+=delta;
                                    }
                                    if(evt.Kind=="status")cursor.Status=(string)evt.Payload["status"]??cursor.Status;
                                    if(evt.Kind=="done") {cursor.Status="completed";cursor.TextHash=(string)evt.Payload["text_hash"];cursor.FinalMessageId=(string)evt.Payload["message_id"];terminal=true;}
                                    if(evt.Kind=="error") {cursor.Status=(string)evt.Payload["status"]??"failed";terminal=true;}
                                    cursor.EventId=evt.EventId;
                                    if(checkpoint!=null)await checkpoint(cursor).ConfigureAwait(false);
                                    ct.ThrowIfCancellationRequested();onEvent?.Invoke(evt);return terminal;
                                },timeout.Token).ConfigureAwait(false);
                            }
                        }
                    }
                } catch(MemoryApiException error) when(error.StatusCode==410 && error.Code=="event_history_expired") {historyExpired=true;continue;}
                catch(Exception error) when(ct.IsCancellationRequested && MemoryApiClient.IsNetwork(error)){throw new OperationCanceledException(ct);}
                catch(Exception error) when(MemoryApiClient.IsNetwork(error)) { }
                // A done event is a commit notification; GET turn is the authoritative final result.
                var current=await api.TurnAsync(cursor.TurnId,ct).ConfigureAwait(false);
                if(current.IsTerminal) {ApplyState(cursor,current);if(checkpoint!=null)await checkpoint(cursor).ConfigureAwait(false);return ValidateFinal(cursor,current);}
                if(terminal)throw new MemoryApiException("inconsistent_turn","后端终态事件与轮次状态不一致。");
                if(++reconnects>MaximumReconnects)throw new MemoryApiException("stream_disconnected","连接仍不稳定；可从已保存位置恢复该轮次。",0,true);
                onEvent?.Invoke(new RemoteStreamEvent{Kind="reconnecting",TurnId=cursor.TurnId,Payload=new JObject{["attempt"]=reconnects}});
                await Task.Delay(Math.Min(3000,250*reconnects),ct).ConfigureAwait(false);
            }
        }
        static void ApplyState(RemoteTurnCursor cursor,RemoteTurn state)
        {if(state.BranchId!=cursor.BranchId)throw new MemoryApiException("branch_mismatch","后端轮次不属于当前分支。");cursor.Status=state.Status;cursor.DraftText=state.Status=="completed"?state.AssistantText:state.DraftText??cursor.DraftText;}
        static RemoteTurn ValidateFinal(RemoteTurnCursor cursor,RemoteTurn turn)
        {
            if(turn.Status!="completed")return turn;
            if(string.IsNullOrEmpty(turn.AssistantText))throw new MemoryApiException("missing_final_message","轮次已完成但缺少最终回复。");
            if(!string.IsNullOrEmpty(cursor.FinalMessageId) && !turn.Messages.Exists(m=>m.Id==cursor.FinalMessageId && m.Role=="assistant"))throw new MemoryApiException("message_mismatch","最终回复标识与提交事件不符。");
            if(!string.IsNullOrEmpty(cursor.TextHash))using(var sha=SHA256.Create()) {
                var hash=BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(turn.AssistantText))).Replace("-","").ToLowerInvariant();
                if(!string.Equals(hash,cursor.TextHash,StringComparison.OrdinalIgnoreCase))throw new MemoryApiException("text_hash_mismatch","最终回复完整性检查失败。");
            }
            return turn;
        }
    }
}
