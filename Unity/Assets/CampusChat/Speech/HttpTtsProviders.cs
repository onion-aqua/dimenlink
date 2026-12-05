using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class SpeechHttpClient : IDisposable
    {
        private readonly SharedHttpTransport transport;
        private readonly SharedHttpTransport audioTransport;
        private readonly bool ownsAudioTransport;
        public SpeechHttpClient(SharedHttpTransport transport, SharedHttpTransport audioDownloadTransport = null)
        {
            this.transport = transport ?? throw new ArgumentNullException(nameof(transport));
            audioTransport = audioDownloadTransport ?? new SharedHttpTransport(new HttpClientHandler { AllowAutoRedirect = false });
            ownsAudioTransport = audioDownloadTransport == null;
        }
        public async Task<byte[]> PostAsync(Uri endpoint, JObject body, SpeechRequest request, CancellationToken ct, IDictionary<string,string> extraHeaders = null, int maximumBytes = AudioEnvelope.MaximumBytes)
        {
            ValidateRequest(request);
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
            using (var message = new HttpRequestMessage(HttpMethod.Post, endpoint))
            {
                timeout.CancelAfter(TimeSpan.FromSeconds(Math.Max(1, Math.Min(600, request.Profile.TimeoutSeconds))));
                if (!string.IsNullOrWhiteSpace(request.ApiKey)) message.Headers.Authorization = new AuthenticationHeaderValue("Bearer", request.ApiKey.Trim());
                message.Content = new StringContent(body.ToString(Newtonsoft.Json.Formatting.None), Encoding.UTF8, "application/json");
                if (extraHeaders != null) foreach (var header in extraHeaders) message.Headers.TryAddWithoutValidation(header.Key, header.Value);
                ct.ThrowIfCancellationRequested();
                try {
                    // Intentionally a single submission. Neither transport errors nor invalid audio repeat this POST.
                    using (var response = await transport.SendAsync(message, timeout.Token).ConfigureAwait(false)) {
                        CheckStatus(response, SpeechSubmissionState.Submitted);
                        return await ReadBoundedAsync(response.Content, maximumBytes, timeout.Token).ConfigureAwait(false);
                    }
                } catch (OperationCanceledException) when (!ct.IsCancellationRequested) {
                    throw new SpeechException(SpeechFailureKind.OutcomeUnknown, "语音请求超时，服务端执行结果未知；未自动重新生成。", SpeechSubmissionState.Submitted);
                } catch (Exception error) when (ct.IsCancellationRequested && (error is HttpRequestException || error is IOException || error is ObjectDisposedException)) {
                    throw new OperationCanceledException(ct);
                } catch (HttpRequestException) {
                    throw new SpeechException(SpeechFailureKind.OutcomeUnknown, "语音连接中断，服务端执行结果未知；未自动重新生成。", SpeechSubmissionState.Submitted);
                } catch (IOException) {
                    throw new SpeechException(SpeechFailureKind.OutcomeUnknown, "语音响应读取中断；未自动重新生成。", SpeechSubmissionState.Submitted);
                } catch (ObjectDisposedException) when (timeout.IsCancellationRequested) { throw new SpeechException(SpeechFailureKind.OutcomeUnknown, "语音响应读取超时；未自动重新生成。", SpeechSubmissionState.Submitted); }
            }
        }
        public async Task<byte[]> DownloadAsync(Uri uri, CancellationToken ct)
        {
            ValidateAudioUri(uri);
            if (audioTransport.Client.DefaultRequestHeaders.Authorization != null)
                throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "音频下载客户端不能携带默认认证信息。", SpeechSubmissionState.Completed);
            for (int attempt = 0; ; attempt++) {
                try { return await DownloadOnceAsync(uri, ct).ConfigureAwait(false); }
                catch (SpeechException error) when (attempt < 2 && error.Kind == SpeechFailureKind.Transport && (error.StatusCode == null || IsRetryable(error.StatusCode.Value))) {
                    await Task.Delay(500 * (attempt + 1), ct).ConfigureAwait(false);
                }
            }
        }
        private async Task<byte[]> DownloadOnceAsync(Uri uri, CancellationToken ct)
        {
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                timeout.CancelAfter(TimeSpan.FromSeconds(60));
                try {
                    for (int redirects = 0; redirects <= 5; redirects++) {
                        ValidateAudioUri(uri);
                        using (var message = new HttpRequestMessage(HttpMethod.Get, uri)) {
                            message.Headers.Accept.ParseAdd("audio/*");
                            using (var response = await audioTransport.SendAsync(message, timeout.Token).ConfigureAwait(false)) {
                                int code = (int)response.StatusCode;
                                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                                    if (redirects == 5 || response.Headers.Location == null) throw new SpeechException(SpeechFailureKind.Protocol, "音频地址重定向异常。", SpeechSubmissionState.Completed);
                                    uri = response.Headers.Location.IsAbsoluteUri ? response.Headers.Location : new Uri(uri, response.Headers.Location); continue;
                                }
                                CheckStatus(response, SpeechSubmissionState.Completed);
                                string mime = response.Content.Headers.ContentType?.MediaType;
                                if (mime != null && !mime.StartsWith("audio/", StringComparison.OrdinalIgnoreCase) && mime != "application/octet-stream" && mime != "binary/octet-stream")
                                    throw new SpeechException(SpeechFailureKind.InvalidAudio, "音频下载返回了非音频内容。", SpeechSubmissionState.Completed);
                                return await ReadBoundedAsync(response.Content, AudioEnvelope.MaximumBytes, timeout.Token).ConfigureAwait(false);
                            }
                        }
                    }
                } catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new SpeechException(SpeechFailureKind.Transport, "音频下载超时；未重复生成。", SpeechSubmissionState.Completed); }
                catch (Exception error) when (ct.IsCancellationRequested && (error is HttpRequestException || error is IOException || error is ObjectDisposedException)) { throw new OperationCanceledException(ct); }
                catch (HttpRequestException) { throw new SpeechException(SpeechFailureKind.Transport, "音频下载连接失败；未重复生成。", SpeechSubmissionState.Completed); }
                catch (IOException) { throw new SpeechException(SpeechFailureKind.Transport, "音频下载被中断；未重复生成。", SpeechSubmissionState.Completed); }
                catch (ObjectDisposedException) when (timeout.IsCancellationRequested) { throw new SpeechException(SpeechFailureKind.Transport, "音频下载超时；未重复生成。", SpeechSubmissionState.Completed); }
            }
            throw new SpeechException(SpeechFailureKind.Protocol, "无法读取音频。", SpeechSubmissionState.Completed);
        }
        internal static async Task<byte[]> ReadBoundedAsync(HttpContent content, int maximumBytes, CancellationToken ct)
        {
            if (content == null || content.Headers.ContentLength > maximumBytes) throw new SpeechException(SpeechFailureKind.InvalidAudio, "响应超过允许大小。", SpeechSubmissionState.Completed);
            using (ct.Register(() => { try { content.Dispose(); } catch { } }))
            using (var stream = await content.ReadAsStreamAsync().ConfigureAwait(false))
            using (var output = new MemoryStream()) {
                var buffer = new byte[16384];
                while (true) {
                    ct.ThrowIfCancellationRequested();
                    int count = await stream.ReadAsync(buffer, 0, buffer.Length, ct).ConfigureAwait(false);
                    if (count == 0) break;
                    if (output.Length + count > maximumBytes) throw new SpeechException(SpeechFailureKind.InvalidAudio, "响应超过允许大小。", SpeechSubmissionState.Completed);
                    output.Write(buffer, 0, count);
                }
                ct.ThrowIfCancellationRequested();
                if (output.Length == 0) throw new SpeechException(SpeechFailureKind.InvalidAudio, "服务返回了空内容。", SpeechSubmissionState.Completed);
                return output.ToArray();
            }
        }
        internal static void CheckStatus(HttpResponseMessage response, SpeechSubmissionState submission)
        {
            if (response.IsSuccessStatusCode) return;
            int status = (int)response.StatusCode;
            var kind = status == 401 || status == 403 ? SpeechFailureKind.Authentication : status == 429 ? SpeechFailureKind.RateLimited : SpeechFailureKind.Transport;
            // Arbitrary provider text may echo secrets or reference audio. Diagnostics retain status only.
            throw new SpeechException(kind, "语音服务请求失败（HTTP " + status + "），未自动重新生成。", submission, status);
        }
        private static bool IsRetryable(int status) => status == 408 || status == 425 || status == 429 || status >= 500;
        internal static void ValidateRequest(SpeechRequest request)
        {
            if (request?.Profile == null) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "缺少语音配置。");
            if (!request.Profile.AllowUnauthenticated && string.IsNullOrWhiteSpace(request.ApiKey)) throw new SpeechException(SpeechFailureKind.Authentication, "尚未配置语音服务密钥。");
            if (string.IsNullOrWhiteSpace(request.Profile.Model)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "请选择语音模型。");
            if (SpeechText.Plain(request.Text).Length == 0) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "没有可朗读的文字。");
            if (request.Text.Length > 32000) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "单段朗读文字过长，请分段。");
            if (double.IsNaN(request.Profile.Speed) || double.IsInfinity(request.Profile.Speed)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "语速无效。");
            if (double.IsNaN(request.Profile.Temperature) || double.IsInfinity(request.Profile.Temperature)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "语音温度参数无效。");
        }
        public static Uri Endpoint(string value, string suffix, string defaultBase)
        {
            value = string.IsNullOrWhiteSpace(value) ? defaultBase : value.Trim();
            var uri = ValidateEndpoint(value);
            if (suffix.Length == 0 || uri.AbsolutePath.TrimEnd('/').EndsWith(suffix, StringComparison.OrdinalIgnoreCase)) return uri;
            return new Uri(value.TrimEnd('/') + suffix);
        }
        public static Uri ValidateEndpoint(string value)
        {
            if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || (uri.Scheme != "https" && !(uri.Scheme == "http" && uri.IsLoopback)) || string.IsNullOrEmpty(uri.Host) || !string.IsNullOrEmpty(uri.UserInfo) || !string.IsNullOrEmpty(uri.Query) || !string.IsNullOrEmpty(uri.Fragment))
                throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "请使用不含账号、查询参数和片段的 HTTPS 服务地址；本机服务可用 HTTP。");
            return uri;
        }
        internal static void ValidateAudioUri(Uri uri)
        {
            if (uri == null || !uri.IsAbsoluteUri || uri.Scheme != "https" && !(uri.Scheme == "http" && uri.IsLoopback) || string.IsNullOrEmpty(uri.Host) || !string.IsNullOrEmpty(uri.UserInfo) || !string.IsNullOrEmpty(uri.Fragment))
                throw new SpeechException(SpeechFailureKind.Protocol, "服务没有返回有效的音频地址。", SpeechSubmissionState.Completed);
        }
        internal static JObject Json(byte[] bytes)
        {
            try { return JObject.Parse(Encoding.UTF8.GetString(bytes)); }
            catch (Newtonsoft.Json.JsonException) { throw new SpeechException(SpeechFailureKind.Protocol, "语音服务返回了无效 JSON。", SpeechSubmissionState.Completed); }
        }
        public void Dispose() { if (ownsAudioTransport) audioTransport.Dispose(); }
    }

    public sealed class FishRestTtsProvider : ITtsProvider
    {
        private readonly SpeechHttpClient http;
        public FishRestTtsProvider(SpeechHttpClient http) { this.http = http; }
        public async Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken)
        {
            RequireVoice(request);
            var p = request.Profile;
            var body = new JObject { ["text"] = SpeechText.Fish(request), ["reference_id"] = p.Voice, ["normalize"] = true,
                ["format"] = p.Format, ["latency"] = p.Latency, ["temperature"] = Math.Max(.1, Math.Min(1, p.Temperature)),
                ["prosody"] = new JObject { ["speed"] = Math.Max(.5, Math.Min(2, p.Speed)), ["volume"] = 0, ["normalize_loudness"] = true } };
            var bytes = await http.PostAsync(SpeechHttpClient.Endpoint(p.BaseUrl, "/tts", "https://api.fish.audio/v1"), body, request, cancellationToken, new Dictionary<string,string> { ["model"] = p.Model }).ConfigureAwait(false);
            cancellationToken.ThrowIfCancellationRequested(); return new AudioResult(bytes, "fish-rest");
        }
        internal static void RequireVoice(SpeechRequest request)
        { if (request?.Profile == null || string.IsNullOrWhiteSpace(request.Profile.Voice)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "请选择语音音色。"); }
    }
    public sealed class GenericOpenAiTtsProvider : ITtsProvider
    {
        private readonly SpeechHttpClient http;
        public GenericOpenAiTtsProvider(SpeechHttpClient http) { this.http = http; }
        public async Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken)
        {
            FishRestTtsProvider.RequireVoice(request); var p = request.Profile;
            var body = new JObject { ["model"] = p.Model, ["input"] = SpeechText.Plain(request.Text), ["voice"] = p.Voice,
                ["response_format"] = p.Format, ["speed"] = Math.Max(.5, Math.Min(2, p.Speed)) };
            if (!string.IsNullOrWhiteSpace(p.Instructions) || p.Model.IndexOf("gpt-4o-mini-tts", StringComparison.OrdinalIgnoreCase) >= 0) body["instructions"] = SpeechText.Instructions(request);
            var bytes = await http.PostAsync(SpeechHttpClient.Endpoint(p.BaseUrl, "/audio/speech", "https://api.openai.com/v1"), body, request, cancellationToken).ConfigureAwait(false);
            cancellationToken.ThrowIfCancellationRequested(); return new AudioResult(bytes, "openai-speech");
        }
    }
    public sealed class DashScopeTtsProvider : ITtsProvider
    {
        private readonly SpeechHttpClient http;
        private static readonly Dictionary<string,string> LegacyLanguages = new Dictionary<string,string> { ["auto"]="Auto",["zh"]="Chinese",["ja"]="Japanese",["en"]="English",["ko"]="Korean",["fr"]="French",["de"]="German",["ru"]="Russian",["pt"]="Portuguese",["es"]="Spanish",["it"]="Italian" };
        public DashScopeTtsProvider(SpeechHttpClient http) { this.http = http; }
        public async Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken)
        {
            FishRestTtsProvider.RequireVoice(request); var p = request.Profile;
            if (p.Model.IndexOf("realtime", StringComparison.OrdinalIgnoreCase) >= 0) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "实时 WebSocket 模型不能用于 HTTP 语音接口。");
            bool modern = p.Model.StartsWith("qwen-audio-", StringComparison.OrdinalIgnoreCase);
            string language = SpeechText.NormalizeLanguage(request.Language);
            if (!LegacyLanguages.ContainsKey(language) && !(modern && new HashSet<string>{"th","id","vi","ms","fil","ar"}.Contains(language))) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "Qwen 模型不支持当前语言。");
            ValidateVoice(p, modern);
            var input = new JObject { ["text"] = SpeechText.Plain(request.Text), ["voice"] = p.Voice.Trim() };
            bool instructions = modern || p.Model.StartsWith("qwen3-tts-instruct-", StringComparison.OrdinalIgnoreCase);
            if (p.Model == "qwen-audio-3.0-tts-flash" && (p.Voice == "loongmary" || p.Voice == "loongeva_v3.6" || p.Voice == "loongjohn")) instructions = false;
            if (modern) {
                if (p.SampleRate != 8000 && p.SampleRate != 16000 && p.SampleRate != 22050 && p.SampleRate != 24000 && p.SampleRate != 44100 && p.SampleRate != 48000 || p.Speed < .5 || p.Speed > 2 || double.IsNaN(p.Pitch) || p.Pitch < .5 || p.Pitch > 2 || p.Volume < 0 || p.Volume > 100) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "Qwen 音频参数超出支持范围。");
                input["format"]="wav"; input["sample_rate"]=p.SampleRate; input["rate"]=p.Speed; input["pitch"]=p.Pitch; input["volume"]=p.Volume;
                if (language != "auto") input["language_hints"] = new JArray(language);
                if (instructions) input["instruction"] = SpeechText.Instructions(request);
            } else {
                input["language_type"] = LegacyLanguages[language];
                if (instructions) { input["instructions"] = SpeechText.Instructions(request); input["optimize_instructions"] = p.OptimizeInstructions; }
            }
            var json = SpeechHttpClient.Json(await http.PostAsync(ResolveEndpoint(p.BaseUrl, modern), new JObject { ["model"]=p.Model,["input"]=input }, request, cancellationToken, maximumBytes: 1024 * 1024).ConfigureAwait(false));
            if (json["error"] != null || json["code"] != null && json["output"] == null) throw new SpeechException(SpeechFailureKind.Protocol, "Qwen 返回了失败状态。", SpeechSubmissionState.Completed);
            string address = (string)json["output"]?["audio"]?["url"] ?? (string)json["output"]?["url"];
            if (!Uri.TryCreate(address, UriKind.Absolute, out var uri)) throw new SpeechException(SpeechFailureKind.Protocol, "Qwen 响应没有音频地址。", SpeechSubmissionState.Completed);
            var bytes = await http.DownloadAsync(uri, cancellationToken).ConfigureAwait(false);
            cancellationToken.ThrowIfCancellationRequested(); return new AudioResult(bytes, "dashscope");
        }
        public static Uri ResolveEndpoint(string configured, bool modern)
        {
            var uri = SpeechHttpClient.ValidateEndpoint(string.IsNullOrWhiteSpace(configured) ? "https://dashscope.aliyuncs.com" : configured);
            if (modern && (uri.Host == "dashscope.aliyuncs.com" || uri.Host == "dashscope-intl.aliyuncs.com" || uri.Host == "dashscope-us.aliyuncs.com")) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "Qwen-Audio 需要业务空间专属 maas HTTPS 地址。");
            string modernPath = "/api/v1/services/audio/tts/SpeechSynthesizer", legacyPath = "/api/v1/services/aigc/multimodal-generation/generation";
            var path = uri.AbsolutePath.TrimEnd('/');
            if (path == "" || path == "/v1" || path == "/api/v1" || path == "/compatible-mode/v1" || path == modernPath || path == legacyPath) return new UriBuilder(uri) { Path = modern ? modernPath : legacyPath }.Uri;
            return uri;
        }
        private static void ValidateVoice(TtsProfile profile, bool modern)
        {
            var legacy = new HashSet<string> { "Cherry","Serena","Ethan","Chelsie","Momo","Vivian","Moon","Maia","Kai","Nofish","Bella","Jennifer","Ryan","Katerina","Aiden","Eldric Sage","Mia","Mochi","Bellona","Vincent","Bunny","Neil","Elias","Arthur","Nini","Ebona","Seren","Pip","Stella","Bodega","Sonrisa","Alek","Dolce","Sohee","Ono Anna","Lenn","Emilien","Andre","Radio Gol","Jada","Dylan","Li","Marcus","Roy","Peter","Sunny","Eric","Rocky","Kiki" };
            if (modern && legacy.Contains(profile.Voice)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "该音色属于旧版 Qwen，不能与 Qwen-Audio 混用。");
            var families = new Dictionary<string,string[]> { ["qwen-audio-3.1-tts-flash"] = new[]{"longanhuan_v3.1","longanlingxin_v3.1","longanfengyue_v3.1","xunanchuan_v3.1"}, ["qwen-audio-3.0-tts-plus"] = new[]{"longanlingxin","longanlufeng"}, ["qwen-audio-3.0-tts-flash"] = new[]{"longanfengyue","longanyuanfei","longanlingxi","longanxiaoxin","longanhuan_v3.6","longjielidou_v3.6","longpaopao_v3.6","longhuohuo_v3.6","longchuanshu_v3.6","loongmary","loongeva_v3.6","loongjohn"} };
            foreach (var family in families) if (profile.Model != family.Key && (Array.IndexOf(family.Value, profile.Voice) >= 0 || profile.Voice.StartsWith(family.Key + "-", StringComparison.Ordinal))) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "Qwen 音色与模型不匹配。");
        }
    }
    public sealed class MimoTtsProvider : ITtsProvider
    {
        private readonly SpeechHttpClient http;
        public MimoTtsProvider(SpeechHttpClient http) { this.http = http; }
        public async Task<AudioResult> SynthesizeAsync(SpeechRequest request, CancellationToken cancellationToken)
        {
            var p = request.Profile;
            string voice = p.Voice;
            if (request.ReferenceAudio != null) {
                var format = AudioEnvelope.DetectFormat(request.ReferenceAudio);
                if (format != "mp3" && format != "wav" || ((long)request.ReferenceAudio.Length + 2) / 3 * 4 > 10000000) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "MiMo 参考音频必须为 MP3/WAV，Base64 编码后不超过 10 MB。");
                voice = "data:" + (format == "wav" ? "audio/wav" : "audio/mpeg") + ";base64," + Convert.ToBase64String(request.ReferenceAudio);
            }
            if (!p.MimoVoiceDesign && string.IsNullOrWhiteSpace(voice)) throw new SpeechException(SpeechFailureKind.InvalidConfiguration, "请选择 MiMo 音色或参考音频。");
            var audio = new JObject { ["format"]="wav" }; if (!p.MimoVoiceDesign) audio["voice"] = voice;
            var body = new JObject { ["model"]=p.Model,["stream"]=false,["audio"]=audio,["messages"]=new JArray(new JObject{["role"]="user",["content"]=SpeechText.Instructions(request)},new JObject{["role"]="assistant",["content"]=SpeechText.Fish(request)}) };
            var json = SpeechHttpClient.Json(await http.PostAsync(SpeechHttpClient.Endpoint(p.BaseUrl, "/chat/completions", "https://api.xiaomimimo.com/v1"), body, request, cancellationToken, maximumBytes: AudioEnvelope.MaximumBytes / 3 * 4 + 65536).ConfigureAwait(false));
            var choices = json["choices"] as JArray;
            string encoded = choices != null && choices.Count > 0 ? (string)choices[0]?["message"]?["audio"]?["data"] : null;
            byte[] bytes;
            try { if (string.IsNullOrEmpty(encoded)) throw new FormatException(); bytes = Convert.FromBase64String(encoded); }
            catch (FormatException) { throw new SpeechException(SpeechFailureKind.Protocol, "MiMo 响应缺少有效 Base64 音频。", SpeechSubmissionState.Completed); }
            if (AudioEnvelope.DetectFormat(bytes) != "wav") throw new SpeechException(SpeechFailureKind.InvalidAudio, "MiMo 没有返回有效 WAV 音频。", SpeechSubmissionState.Completed);
            cancellationToken.ThrowIfCancellationRequested(); return new AudioResult(bytes, "mimo");
        }
    }
}
