using System;
using System.IO;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    /// <summary>
    /// OpenAI-compatible Chat Completions and native Gemini Interactions.
    /// Tool execution is deliberately owned by the conversation coordinator.
    /// Callbacks run on the transport continuation thread; presentation must dispatch to Unity's main thread.
    /// </summary>
    public sealed class LlmHttpProvider : ILlmProvider, IDisposable
    {
        public const int MaximumResponseBytes = 16 * 1024 * 1024;
        private readonly SharedHttpTransport transport;
        private readonly bool ownsTransport;
        private readonly int retryCount;
        private readonly TimeSpan retryBaseDelay;

        public LlmHttpProvider(SharedHttpTransport transport = null, int retryCount = 3, TimeSpan? retryBaseDelay = null)
        {
            this.transport = transport ?? new SharedHttpTransport();
            ownsTransport = transport == null;
            this.retryCount = Math.Max(0, Math.Min(3, retryCount));
            this.retryBaseDelay = retryBaseDelay ?? TimeSpan.FromMilliseconds(500);
        }

        public LlmHttpProvider(HttpMessageHandler handler, int retryCount = 3, TimeSpan? retryBaseDelay = null)
            : this(new SharedHttpTransport(handler), retryCount, retryBaseDelay) { ownsTransport = true; }

        public async Task<LlmResponse> GenerateAsync(LlmRequest request, Action<LlmDelta> onDelta, CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (request?.Profile == null) throw new ArgumentNullException(nameof(request));
            var key = (request.ApiKey ?? "").Trim();
            if (key.Length == 0 && !request.Profile.AllowUnauthenticated) throw new ChatServiceException("missing_api_key", "请先配置 API 密钥。");
            if (key.IndexOfAny(new[] { '\r', '\n' }) >= 0) throw new ChatServiceException("invalid_api_key", "API 密钥包含无效换行符。");
            var uri = LlmWireCodec.Endpoint(request.Profile);
            var payload = LlmWireCodec.BuildRequest(request);
            var body = payload.ToString(Formatting.None);
            var providerKind = request.Profile.Provider;
            var native = providerKind == LlmProviderKind.GeminiInteractions;
            var streamRequested = (bool)payload["stream"];
            var requestStarted = false;
            using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken))
            {
                deadline.CancelAfter(TimeSpan.FromSeconds(Math.Max(1, Math.Min(900, request.Profile.TimeoutSeconds))));
                var token = deadline.Token;
                try
                {
                    for (var attempt = 0; ; attempt++)
                    {
                        token.ThrowIfCancellationRequested();
                        HttpResponseMessage response = null;
                        try
                        {
                            using (var httpRequest = new HttpRequestMessage(HttpMethod.Post, uri))
                            {
                                httpRequest.Content = new StringContent(body, Encoding.UTF8, "application/json");
                                httpRequest.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue(streamRequested ? "text/event-stream" : "application/json"));
                                if (key.Length > 0)
                                {
                                    if (native) httpRequest.Headers.Add("x-goog-api-key", key);
                                    else httpRequest.Headers.Authorization = new AuthenticationHeaderValue("Bearer", key);
                                }
                                requestStarted = true;
                                response = await transport.SendAsync(httpRequest, token).ConfigureAwait(false);
                            }
                        }
                        catch (HttpRequestException) when (attempt < retryCount && !token.IsCancellationRequested)
                        {
                            await Delay(attempt, null, token).ConfigureAwait(false);
                            continue;
                        }
                        catch (IOException) when (attempt < retryCount && !token.IsCancellationRequested)
                        {
                            await Delay(attempt, null, token).ConfigureAwait(false);
                            continue;
                        }
                        using (response)
                        {
                            if (!response.IsSuccessStatusCode)
                            {
                                var status = (int)response.StatusCode;
                                var retryable = IsRetryable(status);
                                if (retryable && attempt < retryCount)
                                {
                                    var retryAfter = response.Headers.RetryAfter?.Delta;
                                    response.Dispose();
                                    await Delay(attempt, retryAfter, token).ConfigureAwait(false);
                                    continue;
                                }
                                // Error bodies may echo prompts or credentials; do not put them in diagnostics/UI.
                                throw new ChatServiceException(status == 401 || status == 403 ? "authentication_failed" : "http_error",
                                    "模型请求失败（HTTP " + status + "）。", status, retryable, requestMayHaveCompleted: false);
                            }
                            // No retries after successful response headers: never replay a partly consumed answer.
                            using (token.Register(() => { try { response.Dispose(); } catch { } }))
                            using (var responseStream = await response.Content.ReadAsStreamAsync().ConfigureAwait(false))
                            using (token.Register(() => { try { responseStream.Dispose(); } catch { } }))
                            {
                                token.ThrowIfCancellationRequested();
                                Action<LlmDelta> guardedCallback = delta => { token.ThrowIfCancellationRequested(); onDelta?.Invoke(delta); };
                                var contentType = response.Content.Headers.ContentType?.MediaType ?? "";
                                if (contentType.Equals("text/event-stream", StringComparison.OrdinalIgnoreCase))
                                {
                                    var decoder = new LlmStreamDecoder(providerKind, guardedCallback);
                                    await SseReader.ReadAsync(responseStream, decoder.Accept, token).ConfigureAwait(false);
                                    token.ThrowIfCancellationRequested();
                                    return decoder.Finish();
                                }
                                var json = await ReadBody(responseStream, token).ConfigureAwait(false);
                                token.ThrowIfCancellationRequested();
                                var result = LlmWireCodec.ParseResponse(ParseObject(json), providerKind);
                                if (result.Text.Length > 0) guardedCallback(new LlmDelta { Text = result.Text });
                                guardedCallback(new LlmDelta { Kind = "usage", Usage = result.Usage });
                                foreach (var call in result.ToolCalls) guardedCallback(new LlmDelta { Kind = "tool_call", ToolCall = call });
                                return result;
                            }
                        }
                    }
                }
                catch (Exception error) when (token.IsCancellationRequested)
                {
                    if (cancellationToken.IsCancellationRequested) throw new OperationCanceledException("模型请求已取消。", error, cancellationToken);
                    throw new ChatServiceException("timeout", "模型请求超时，请检查网络或调整超时时间。", isTransient: true, requestMayHaveCompleted: requestStarted, inner: error);
                }
                catch (ChatServiceException) { throw; }
                catch (JsonException error) { throw new ChatServiceException("invalid_response", "模型服务返回的 JSON 格式无效。", requestMayHaveCompleted: requestStarted, inner: error); }
                catch (DecoderFallbackException error) { throw new ChatServiceException("invalid_encoding", "模型服务返回了无效的 UTF-8 数据。", requestMayHaveCompleted: requestStarted, inner: error); }
                catch (HttpRequestException error) { throw new ChatServiceException("network_error", "连接模型服务失败。", isTransient: true, requestMayHaveCompleted: requestStarted, inner: error); }
                catch (IOException error) { throw new ChatServiceException("network_error", "读取模型响应时连接中断。", isTransient: true, requestMayHaveCompleted: requestStarted, inner: error); }
            }
        }

        public static bool IsRetryable(int status) => status == 408 || status == 425 || status == 429 || status >= 500 && status <= 599;

        private Task Delay(int attempt, TimeSpan? retryAfter, CancellationToken token)
        {
            var milliseconds = retryAfter?.TotalMilliseconds ?? retryBaseDelay.TotalMilliseconds * Math.Pow(2, attempt);
            return Task.Delay(TimeSpan.FromMilliseconds(Math.Max(0, Math.Min(10000, milliseconds))), token);
        }

        internal static JObject ParseObject(string json)
        {
            using (var reader = new JsonTextReader(new StringReader(json)) { DateParseHandling = DateParseHandling.None, MaxDepth = 64 })
            {
                var result = JObject.Load(reader);
                if (reader.Read()) throw new JsonReaderException("Unexpected data after response object.");
                return result;
            }
        }

        private static async Task<string> ReadBody(Stream stream, CancellationToken token)
        {
            using (var buffer = new MemoryStream())
            {
                var bytes = new byte[8192];
                while (true)
                {
                    var read = await stream.ReadAsync(bytes, 0, bytes.Length, token).ConfigureAwait(false);
                    token.ThrowIfCancellationRequested();
                    if (read == 0) break;
                    if (buffer.Length + read > MaximumResponseBytes) throw new ChatServiceException("response_too_large", "模型响应超过大小限制。", requestMayHaveCompleted: true);
                    buffer.Write(bytes, 0, read);
                }
                return new UTF8Encoding(false, true).GetString(buffer.GetBuffer(), 0, (int)buffer.Length).TrimStart('\uFEFF');
            }
        }

        public void Dispose() { if (ownsTransport) transport.Dispose(); }
    }
}
