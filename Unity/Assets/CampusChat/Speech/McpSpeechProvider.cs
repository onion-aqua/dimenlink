using System;
using System.Collections.Generic;
using System.Net.Http;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class McpToolDescriptor
    {
        public string Name;
        public JObject InputSchema;
    }
    public interface IMcpSession
    {
        bool IsReady { get; }
        IReadOnlyList<McpToolDescriptor> Tools { get; }
        Task<JObject> CallToolAsync(string name, JObject arguments, CancellationToken cancellationToken);
    }
    public interface IMcpStudioSpeechSession : IMcpSession
    {
        bool SupportsModel(string model);
        Task<JObject> GenerateSpeechAsync(SpeechRequest request, string compiledText, CancellationToken cancellationToken);
    }

    /// <summary>Uses an already authenticated/initialized MCP HTTP session. It does not perform OAuth or implicit login.</summary>
    public sealed class HttpJsonRpcMcpSession : IMcpSession
    {
        private readonly SharedHttpTransport transport;
        private readonly Uri endpoint;
        private readonly Func<CancellationToken, Task<IDictionary<string,string>>> authenticatedHeaders;
        private readonly List<McpToolDescriptor> tools = new List<McpToolDescriptor>();
        private int nextId;
        public bool IsReady { get; private set; }
        public IReadOnlyList<McpToolDescriptor> Tools => tools.AsReadOnly();
        public HttpJsonRpcMcpSession(SharedHttpTransport transport, string endpoint,
            Func<CancellationToken, Task<IDictionary<string,string>>> authenticatedHeaders)
        {
            this.transport = transport ?? throw new ArgumentNullException(nameof(transport));
            this.endpoint = SpeechHttpClient.ValidateEndpoint(endpoint);
            this.authenticatedHeaders = authenticatedHeaders ?? throw new ArgumentNullException(nameof(authenticatedHeaders));
        }
        public async Task RefreshToolsAsync(CancellationToken ct)
        {
            IsReady = false; var discovered = new List<McpToolDescriptor>(); string cursor = null;
            for (int page = 0; page < 16; page++) {
                var args = new JObject(); if (cursor != null) args["cursor"] = cursor;
                var result = await InvokeAsync("tools/list", args, false, ct).ConfigureAwait(false);
                if (!(result["tools"] is JArray list)) throw new SpeechException(SpeechFailureKind.Protocol, "MCP tools/list 响应无效。");
                foreach (JObject item in list) {
                    var name = (string)item["name"];
                    if (!string.IsNullOrWhiteSpace(name) && item["inputSchema"] is JObject schema) discovered.Add(new McpToolDescriptor { Name = name, InputSchema = (JObject)schema.DeepClone() });
                }
                cursor = (string)result["nextCursor"];
                if (string.IsNullOrEmpty(cursor)) { tools.Clear(); tools.AddRange(discovered); IsReady = true; return; }
            }
            throw new SpeechException(SpeechFailureKind.Protocol, "MCP 工具分页超出上限。");
        }
        public Task<JObject> CallToolAsync(string name, JObject arguments, CancellationToken cancellationToken)
        {
            if (!IsReady) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP session 尚未读取 tools/list。");
            bool found = false; foreach (var tool in tools) if (tool.Name == name) found = true;
            if (!found) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP session 未声明所选工具。");
            return InvokeAsync("tools/call", new JObject { ["name"] = name, ["arguments"] = arguments }, true, cancellationToken);
        }
        private async Task<JObject> InvokeAsync(string method, JObject arguments, bool mayGenerate, CancellationToken ct)
        {
            var headers = await authenticatedHeaders(ct).ConfigureAwait(false);
            ct.ThrowIfCancellationRequested();
            if (headers == null) throw new SpeechException(SpeechFailureKind.Authentication, "已认证 MCP session 不可用。");
            int id = Interlocked.Increment(ref nextId);
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            using (var message = new HttpRequestMessage(HttpMethod.Post, endpoint)) {
                timeout.CancelAfter(TimeSpan.FromSeconds(mayGenerate ? 120 : 30));
                message.Headers.Accept.ParseAdd("application/json"); message.Headers.Accept.ParseAdd("text/event-stream");
                foreach (var header in headers) message.Headers.TryAddWithoutValidation(header.Key, header.Value);
                message.Content = new StringContent(new JObject { ["jsonrpc"]="2.0",["id"]=id,["method"]=method,["params"]=arguments }.ToString(Newtonsoft.Json.Formatting.None), Encoding.UTF8, "application/json");
                try {
                    using (var response = await transport.SendAsync(message, timeout.Token).ConfigureAwait(false)) {
                        SpeechHttpClient.CheckStatus(response, mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted);
                        JObject envelope = null;
                        if (response.Content.Headers.ContentType?.MediaType == "text/event-stream") {
                            using (var stream = await response.Content.ReadAsStreamAsync().ConfigureAwait(false)) {
                                await SseReader.ReadAsync(stream, frame => {
                                    JObject item; try { item = JObject.Parse(frame.Data); } catch (Newtonsoft.Json.JsonException) { return false; }
                                    if ((string)item["id"] != id.ToString(System.Globalization.CultureInfo.InvariantCulture)) return false;
                                    envelope = item; return true;
                                }, timeout.Token).ConfigureAwait(false);
                            }
                        } else envelope = SpeechHttpClient.Json(await SpeechHttpClient.ReadBoundedAsync(response.Content, AudioEnvelope.MaximumBytes / 3 * 4 + 65536, timeout.Token).ConfigureAwait(false));
                        if (envelope == null || (string)envelope["id"] != id.ToString(System.Globalization.CultureInfo.InvariantCulture) || envelope["error"] != null || !(envelope["result"] is JObject result))
                            throw new SpeechException(SpeechFailureKind.Protocol, "MCP 响应标识或结果无效，未重新提交。", mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted);
                        return result;
                    }
                } catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new SpeechException(mayGenerate ? SpeechFailureKind.OutcomeUnknown : SpeechFailureKind.Transport, "MCP 请求超时，未自动重放。", mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted); }
                catch (Exception error) when (ct.IsCancellationRequested && (error is HttpRequestException || error is System.IO.IOException || error is ObjectDisposedException)) { throw new OperationCanceledException(ct); }
                catch (HttpRequestException) { throw new SpeechException(mayGenerate ? SpeechFailureKind.OutcomeUnknown : SpeechFailureKind.Transport, "MCP 连接中断，未自动重放。", mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted); }
                catch (System.IO.IOException) { throw new SpeechException(mayGenerate ? SpeechFailureKind.OutcomeUnknown : SpeechFailureKind.Transport, "MCP 响应中断，未自动重放。", mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted); }
                catch (ObjectDisposedException) when (timeout.IsCancellationRequested) { throw new SpeechException(mayGenerate ? SpeechFailureKind.OutcomeUnknown : SpeechFailureKind.Transport, "MCP 响应读取超时，未自动重放。", mayGenerate ? SpeechSubmissionState.Submitted : SpeechSubmissionState.NotSubmitted); }
            }
        }
    }
    public sealed class FishMcpTtsProvider : ITtsProvider
    {
        private readonly IMcpSession session;
        private readonly SpeechHttpClient http;
        private readonly string toolName;
        public FishMcpTtsProvider(IMcpSession session, SpeechHttpClient http, string toolName)
        { this.session = session; this.http = http; this.toolName = toolName; }
        public async Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken ct)
        {
            ct.ThrowIfCancellationRequested();
            if (session == null || !session.IsReady) throw new SpeechException(SpeechFailureKind.Unavailable, "Fish MCP 已认证 session 尚未就绪。");
            if (SpeechText.Plain(request.Text).Length == 0) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "没有可朗读的文字。");
            if (double.IsNaN(request.Profile.Speed) || double.IsInfinity(request.Profile.Speed) || request.Profile.Speed < .5 || request.Profile.Speed > 2) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "MCP 语速需为 0.5–2。");
            string text = SpeechText.Fish(request, true); JObject result;
            if (session is IMcpStudioSpeechSession studio && studio.SupportsModel(request.Profile.Model)) {
                result = await studio.GenerateSpeechAsync(request, text, ct).ConfigureAwait(false);
            } else {
                McpToolDescriptor selected = null; foreach (var tool in session.Tools) if (tool.Name == toolName) selected = tool;
                if (selected == null) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP 未声明所选语音工具。");
                var args = BuildArguments(selected.InputSchema, request, text);
                ct.ThrowIfCancellationRequested(); result = await session.CallToolAsync(selected.Name, args, ct).ConfigureAwait(false);
            }
            ct.ThrowIfCancellationRequested();
            if ((bool?)result["isError"] == true) throw new SpeechException(SpeechFailureKind.Protocol, "Fish MCP 工具返回失败，未重新提交。", SpeechSubmissionState.Submitted);
            var candidate = FindAudio(result["structuredContent"], 0);
            if (candidate == null && result["content"] is JArray contents) foreach (var item in contents) {
                string type = (string)item["type"];
                if (type == "audio") candidate = new AudioCandidate { Base64 = (string)item["data"] };
                else if (type == "resource_link") candidate = new AudioCandidate { Url = (string)item["uri"] };
                else if (type == "resource") candidate = FindAudio(item["resource"], 0);
                else if (type == "text") { try { candidate = FindAudio(JToken.Parse((string)item["text"] ?? ""), 0); } catch (Newtonsoft.Json.JsonException) { } }
                if (candidate != null) break;
            }
            if (candidate == null) throw new SpeechException(SpeechFailureKind.InvalidAudio, "MCP 结果中没有音频；未重新生成。", SpeechSubmissionState.Completed);
            byte[] bytes;
            if (!string.IsNullOrEmpty(candidate.Base64)) {
                if (candidate.Base64.Length > AudioEnvelope.MaximumBytes / 3 * 4 + 4) throw new SpeechException(SpeechFailureKind.InvalidAudio, "MCP 音频超过大小限制。", SpeechSubmissionState.Completed);
                try { bytes = Convert.FromBase64String(candidate.Base64); }
                catch (FormatException) { throw new SpeechException(SpeechFailureKind.InvalidAudio, "MCP 音频编码无效。", SpeechSubmissionState.Completed); }
            } else {
                if (!Uri.TryCreate(candidate.Url, UriKind.Absolute, out var uri)) throw new SpeechException(SpeechFailureKind.Protocol, "MCP 音频地址无效。", SpeechSubmissionState.Completed);
                bytes = await http.DownloadAsync(uri, ct).ConfigureAwait(false);
            }
            ct.ThrowIfCancellationRequested(); return new AudioResult(bytes, "fish-mcp");
        }
        private static JObject BuildArguments(JObject schema, SpeechRequest request, string text)
        {
            var properties = schema?["properties"] as JObject ?? new JObject(); var args = new JObject();
            bool Set(string[] keys, JToken value) { foreach (var key in keys) if (properties[key] != null) { args[key] = value; return true; } return false; }
            if (!Set(new[]{"text","input","content"}, text)) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP 工具没有兼容的文本参数。");
            if (!string.IsNullOrWhiteSpace(request.Profile.Voice) && !Set(new[]{"voice","voice_id","reference_id","referenceId"}, request.Profile.Voice)) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP 工具不能选择音色。");
            if (!string.IsNullOrWhiteSpace(request.Profile.Model) && !Set(new[]{"model","model_id","modelId"}, request.Profile.Model)) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP 工具未声明模型参数；请接入 Studio session 或使用明确的服务默认配置。");
            bool speed = Set(new[]{"speed","prosody_speed"}, request.Profile.Speed);
            if (!speed && Math.Abs(request.Profile.Speed - 1) > .0001) throw new SpeechException(SpeechFailureKind.Unavailable, "此 MCP 工具不支持语速；当前未注册无变调变速处理器。");
            Set(new[]{"language","language_code"}, SpeechText.NormalizeLanguage(request.Language)); Set(new[]{"format","output_format"}, request.Profile.Format);
            if (schema?["required"] is JArray required) foreach (var key in required) if (args[(string)key] == null) throw new SpeechException(SpeechFailureKind.Unavailable, "MCP 工具存在尚未支持的必填参数。");
            return args;
        }
        private sealed class AudioCandidate { public string Base64; public string Url; }
        private static AudioCandidate FindAudio(JToken token, int depth)
        {
            if (depth > 5 || !(token is JObject value)) return null;
            string base64 = (string)value["base64"] ?? (string)value["audio_base64"] ?? (string)value["blob"];
            if (base64 != null) return new AudioCandidate { Base64 = base64 };
            string url = (string)value["audio_url"] ?? (string)value["url"] ?? (string)value["uri"];
            if (url != null) return new AudioCandidate { Url = url };
            if ((string)value["type"] == "audio" && value["data"]?.Type == JTokenType.String) return new AudioCandidate { Base64 = (string)value["data"] };
            foreach (var key in new[]{"audio","output","result","data"}) { var nested = FindAudio(value[key], depth + 1); if (nested != null) return nested; }
            return null;
        }
    }
}
