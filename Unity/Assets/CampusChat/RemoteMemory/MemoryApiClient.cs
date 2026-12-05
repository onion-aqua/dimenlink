using System;
using System.IO;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class MemoryApiClient
    {
        readonly SharedHttpTransport transport; readonly ICredentialStore credentials;
        public RemoteMemoryConfiguration Configuration { get; }
        public MemoryApiClient(SharedHttpTransport transport, ICredentialStore credentials, RemoteMemoryConfiguration configuration)
        {
            this.transport=transport ?? throw new ArgumentNullException(nameof(transport)); this.credentials=credentials ?? throw new ArgumentNullException(nameof(credentials));
            Configuration=ChatJson.Clone(configuration) ?? throw new ArgumentNullException(nameof(configuration)); ValidateConfiguration(Configuration);
        }
        public static void ValidateConfiguration(RemoteMemoryConfiguration config)
        {
            if(config==null || string.IsNullOrWhiteSpace(config.SecretId)) throw new ArgumentException("缺少后端会话配置。");
            if(string.IsNullOrWhiteSpace(config.BaseUrl)) return;
            if(!Uri.TryCreate(config.BaseUrl.Trim(),UriKind.Absolute,out var uri) || uri.UserInfo.Length>0 || uri.Query.Length>0 || uri.Fragment.Length>0 ||
                !(uri.Scheme=="https" || uri.Scheme=="http" && config.AllowDevelopmentHttp && IsDevelopmentHost(uri)))
                throw new ArgumentException("后端需要 HTTPS 地址；明确启用开发连接后可使用本机或局域网 HTTP。");
        }
        static bool IsDevelopmentHost(Uri uri)
        {
            if(uri.IsLoopback) return true;
            if(!System.Net.IPAddress.TryParse(uri.Host,out var ip)) return false;
            var b=ip.GetAddressBytes(); return b.Length==4 && (b[0]==10 || b[0]==192 && b[1]==168 || b[0]==172 && b[1]>=16 && b[1]<=31);
        }
        internal Uri Url(string path)
        {
            if(string.IsNullOrWhiteSpace(Configuration.BaseUrl)) throw new MemoryApiException("backend_not_configured","请先配置新的聊天记忆服务地址。");
            if(!path.StartsWith("/",StringComparison.Ordinal) || path.StartsWith("//",StringComparison.Ordinal)) throw new ArgumentException("API path must be relative to the configured host.");
            return new Uri(Configuration.BaseUrl.TrimEnd('/')+path);
        }
        internal async Task<HttpRequestMessage> RequestAsync(HttpMethod method,string path,object body,CancellationToken ct)
        {
            var token=await credentials.ReadAsync(Configuration.SecretId,ct).ConfigureAwait(false);
            if(string.IsNullOrWhiteSpace(token)) throw new MemoryApiException("unauthorized","请配置后端会话 token。",401);
            var request=new HttpRequestMessage(method,Url(path)); request.Headers.Authorization=new AuthenticationHeaderValue("Bearer",token.Trim());
            if(body!=null) request.Content=new StringContent(MemoryApiJson.Serialize(body),Encoding.UTF8,"application/json");
            return request;
        }
        internal Task<HttpResponseMessage> SendHeadersAsync(HttpRequestMessage request,CancellationToken ct) => transport.SendAsync(request,ct);
        public async Task<T> SendAsync<T>(HttpMethod method,string path,object body,CancellationToken ct)
        {
            using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                timeout.CancelAfter(TimeSpan.FromSeconds(Math.Max(2,Math.Min(180,Configuration.TimeoutSeconds))));
                using(var request=await RequestAsync(method,path,body,timeout.Token).ConfigureAwait(false)) {
                    bool sent=false;
                    try {
                        sent=true;
                        using(var response=await transport.SendAsync(request,timeout.Token).ConfigureAwait(false)) {
                            await EnsureSuccessAsync(response,timeout.Token).ConfigureAwait(false);
                            if(response.StatusCode==System.Net.HttpStatusCode.NoContent) return default;
                            var text=await ReadTextAsync(response.Content,timeout.Token).ConfigureAwait(false);
                            try { return MemoryApiJson.Deserialize<T>(text); }
                            catch(Newtonsoft.Json.JsonException) { throw new MemoryApiException("invalid_response","后端返回的数据格式无效。",(int)response.StatusCode); }
                        }
                    } catch(Exception error) when(ct.IsCancellationRequested && IsNetwork(error)) { throw new OperationCanceledException(ct); }
                    catch(Exception error) when(IsNetwork(error)) {
                        throw new MemoryApiException("connection_failed","连接中断；可恢复原请求，不会自动创建新一轮。",0,true,outcomeUnknown:sent && method!=HttpMethod.Get);
                    }
                }
            }
        }
        internal static bool IsNetwork(Exception error) => error is HttpRequestException || error is IOException || error is OperationCanceledException || error is ObjectDisposedException;
        internal static async Task<string> ReadTextAsync(HttpContent content,CancellationToken ct)
        {
            const int limit=8*1024*1024;
            if(content==null || content.Headers.ContentLength>limit) throw new MemoryApiException("response_too_large","后端响应超过大小限制。");
            using(ct.Register(()=>{try{content.Dispose();}catch{}})) using(var stream=await content.ReadAsStreamAsync().ConfigureAwait(false)) using(var bytes=new MemoryStream()) {
                var block=new byte[8192];int n;
                while((n=await stream.ReadAsync(block,0,block.Length,ct).ConfigureAwait(false))>0) {if(bytes.Length+n>limit) throw new MemoryApiException("response_too_large","后端响应超过大小限制。"); bytes.Write(block,0,n);}
                ct.ThrowIfCancellationRequested(); return new UTF8Encoding(false,true).GetString(bytes.ToArray());
            }
        }
        internal static async Task EnsureSuccessAsync(HttpResponseMessage response,CancellationToken ct)
        {
            if(response.IsSuccessStatusCode) return;
            string code="http_error",requestId=null;bool retry=false;
            try {var value=JObject.Parse(await ReadTextAsync(response.Content,ct).ConfigureAwait(false));var error=value["error"] as JObject ?? value["detail"] as JObject ?? value;code=(string)error["code"] ?? code;requestId=(string)error["request_id"];retry=(bool?)error["retryable"] ?? false;} catch(Newtonsoft.Json.JsonException) {}
            if(!System.Text.RegularExpressions.Regex.IsMatch(code,@"^[a-z][a-z0-9_]{0,63}$"))code="http_error";
            throw new MemoryApiException(code,FriendlyError(code),(int)response.StatusCode,retry,requestId);
        }
        public static string FriendlyError(string code)
        {
            switch(code) {
                case "unauthorized":return "登录或会话 token 无效。";
                case "resource_not_accessible":return "当前账号无法访问该资源。";
                case "branch_busy":return "该分支仍在生成回复，可等待或取消原轮次。";
                case "revision_conflict":return "内容已更新，请刷新后再操作。";
                case "idempotency_conflict":return "请求编号已用于不同内容，请检查原请求。";
                case "input_too_large":return "输入过长，请拆分后发送。";
                case "context_compaction_pending":return "上下文正在整理，请稍后显式重试。";
                case "provider_unavailable":return "聊天模型当前不可用，输入已保留。";
                default:return "记忆服务请求失败（"+code+"）。";
            }
        }
        static string Id(string value) {if(string.IsNullOrWhiteSpace(value))throw new ArgumentException("Missing resource ID.");return Uri.EscapeDataString(value);}
        static string Page(string key,string cursor,int limit)
        {
            if(limit<1 || limit>200)throw new ArgumentOutOfRangeException(nameof(limit));
            if(!string.IsNullOrEmpty(cursor) && (!long.TryParse(cursor,out var value) || value<0))throw new ArgumentException("Invalid page cursor.",nameof(cursor));
            return "?limit="+limit+(string.IsNullOrEmpty(cursor)?"":"&"+key+"="+Uri.EscapeDataString(cursor));
        }
        public Task<JObject> ServerInfoAsync(CancellationToken ct=default)=>SendAsync<JObject>(HttpMethod.Get,"/health/live",null,ct);
        public Task<MemoryApiPage<RemoteCharacter>> CharactersAsync(CancellationToken ct=default)=>SendAsync<MemoryApiPage<RemoteCharacter>>(HttpMethod.Get,"/v1/characters",null,ct);
        public Task<MemoryApiPage<RemoteBranch>> BranchesAsync(CancellationToken ct=default)=>SendAsync<MemoryApiPage<RemoteBranch>>(HttpMethod.Get,"/v1/branches",null,ct);
        public Task<RemoteBranch> BranchAsync(string branch,CancellationToken ct=default)=>SendAsync<RemoteBranch>(HttpMethod.Get,"/v1/branches/"+Id(branch),null,ct);
        public Task<RemoteBranch> CreateBranchAsync(string character,string label,string requestId,CancellationToken ct=default)=>SendAsync<RemoteBranch>(HttpMethod.Post,"/v1/branches",new{character_id=character,label,client_request_id=requestId},ct);
        public Task<JObject> LanguageSettingsAsync(string branch,LanguageSettings languages,long revision,CancellationToken ct=default)=>SendAsync<JObject>(new HttpMethod("PATCH"),"/v1/branches/"+Id(branch)+"/settings",new{expected_revision=revision,language_settings=new{reply=languages.Reply,narration=languages.Narration,translation=languages.Translation}},ct);
        public Task<RemoteMessage> MessageAsync(string message,CancellationToken ct=default)=>SendAsync<RemoteMessage>(HttpMethod.Get,"/v1/messages/"+Id(message),null,ct);
        public Task<RemoteAcceptedTurn> SubmitAsync(string branch,RemoteTurnSubmission body,CancellationToken ct=default)=>SendAsync<RemoteAcceptedTurn>(HttpMethod.Post,"/v1/branches/"+Id(branch)+"/turns",body,ct);
        public Task<RemoteTurn> TurnAsync(string turn,CancellationToken ct=default)=>SendAsync<RemoteTurn>(HttpMethod.Get,"/v1/turns/"+Id(turn),null,ct);
        public Task<RemoteTurn> CancelAsync(string turn,CancellationToken ct=default)=>SendAsync<RemoteTurn>(HttpMethod.Post,"/v1/turns/"+Id(turn)+"/cancel",new{},ct);
        public Task<RemoteAcceptedTurn> RetryTurnAsync(string turn,string requestId,long? revision,CancellationToken ct=default)=>SendAsync<RemoteAcceptedTurn>(HttpMethod.Post,"/v1/turns/"+Id(turn)+"/retry",new{client_request_id=requestId,expected_branch_revision=revision},ct);
        public async Task<MemoryApiPage<RemoteMessage>> MessagesAsync(string branch,string cursor=null,CancellationToken ct=default,int limit=100)
        {
            var page=await SendAsync<MemoryApiPage<RemoteMessage>>(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/messages"+Page("before_turn_seq",cursor,limit),null,ct).ConfigureAwait(false);
            if(page.Items.Count==0 || long.TryParse(page.NextCursor,out var oldest) && oldest<=1)page.NextCursor=null;
            return page;
        }
        public async Task<MemoryApiPage<RemoteMemoryItem>> MemoriesAsync(string branch,string cursor=null,CancellationToken ct=default,int limit=50)
        {
            var page=await SendAsync<MemoryApiPage<RemoteMemoryItem>>(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/memories"+Page("offset",cursor,limit),null,ct).ConfigureAwait(false);
            int offset=string.IsNullOrEmpty(cursor)?0:int.Parse(cursor);int next=offset+page.Items.Count;
            page.NextCursor=page.Total.HasValue && next<page.Total.Value?next.ToString(System.Globalization.CultureInfo.InvariantCulture):null;
            return page;
        }
        public Task<RemoteMemoryItem> CorrectAsync(string branch,string memory,string text,long revision,CancellationToken ct=default)=>SendAsync<RemoteMemoryItem>(new HttpMethod("PATCH"),"/v1/branches/"+Id(branch)+"/memories/"+Id(memory),new{text,expected_revision=revision,change_kind="correction"},ct);
        public Task<JObject> ForgetAsync(string branch,string memory,long revision,CancellationToken ct=default)=>SendAsync<JObject>(HttpMethod.Delete,"/v1/branches/"+Id(branch)+"/memories/"+Id(memory)+"?expected_revision="+revision,null,ct);
        public Task<RemoteMemoryItem> AddMemoryAsync(string branch,string text,string canonicalKey,long revision,string requestId,CancellationToken ct=default)=>SendAsync<RemoteMemoryItem>(HttpMethod.Post,"/v1/branches/"+Id(branch)+"/memories",new{client_request_id=requestId,kind="fact",text,canonical_key=canonicalKey,expected_revision=revision},ct);
        public Task<JObject> MemoryStatusAsync(string branch,CancellationToken ct=default)=>SendAsync<JObject>(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/memory-status",null,ct);
        public Task<JObject> MemorySettingsAsync(string branch,bool enabled,long revision,CancellationToken ct=default)=>SendAsync<JObject>(new HttpMethod("PATCH"),"/v1/branches/"+Id(branch)+"/memory-settings",new{auto_extract=enabled,expected_revision=revision},ct);
        public Task<MemoryApiPage<RemoteSnapshot>> SnapshotsAsync(string branch,CancellationToken ct=default)=>SendAsync<MemoryApiPage<RemoteSnapshot>>(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/snapshots",null,ct);
        public Task<RemoteSnapshot> CreateSnapshotAsync(string branch,string label,long revision,string requestId,CancellationToken ct=default)=>SendAsync<RemoteSnapshot>(HttpMethod.Post,"/v1/branches/"+Id(branch)+"/snapshots",new{client_request_id=requestId,label,expected_branch_revision=revision},ct);
        public Task<RemoteFork> ForkAsync(string snapshot,string label,string requestId,CancellationToken ct=default)=>SendAsync<RemoteFork>(HttpMethod.Post,"/v1/snapshots/"+Id(snapshot)+"/fork",new{client_request_id=requestId,label},ct);
        public Task<RemoteSessionAnalytics> AnalyticsAsync(string branch,CancellationToken ct=default)=>SendAsync<RemoteSessionAnalytics>(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/analytics",null,ct);
        public async Task<string> ExportAnalyticsCsvAsync(string branch,CancellationToken ct=default)
        {
            using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                timeout.CancelAfter(TimeSpan.FromSeconds(Math.Max(2,Math.Min(180,Configuration.TimeoutSeconds))));
                using(var request=await RequestAsync(HttpMethod.Get,"/v1/branches/"+Id(branch)+"/analytics.csv",null,timeout.Token).ConfigureAwait(false))
                using(var response=await transport.SendAsync(request,timeout.Token).ConfigureAwait(false)) {
                    await EnsureSuccessAsync(response,timeout.Token).ConfigureAwait(false);
                    return await ReadTextAsync(response.Content,timeout.Token).ConfigureAwait(false);
                }
            }
        }
    }
}
