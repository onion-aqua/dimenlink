using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public static class LlmWireCodec
    {
        public const string GeminiStepsKey = "steps";

        public static Uri Endpoint(LlmProfile profile)
        {
            if (profile == null) throw new ArgumentNullException(nameof(profile));
            var gemini = profile.Provider == LlmProviderKind.GeminiInteractions;
            var raw = (profile.BaseUrl ?? "").Trim();
            if (raw.Length == 0) raw = gemini ? "https://generativelanguage.googleapis.com/v1beta/interactions" : "https://api.openai.com/v1";
            if (!Uri.TryCreate(raw, UriKind.Absolute, out var uri) || (uri.Scheme != "http" && uri.Scheme != "https")
                || string.IsNullOrEmpty(uri.Host) || uri.UserInfo.Length != 0 || uri.Query.Length != 0 || uri.Fragment.Length != 0)
                throw new ChatServiceException("invalid_endpoint", "API 地址必须是有效的 HTTP(S) 地址，且不能包含账号、查询参数或密钥。");
            var path = uri.AbsolutePath.TrimEnd('/');
            if (gemini)
            {
                if (path.EndsWith("/chat/completions", StringComparison.Ordinal)) path = path.Substring(0, path.Length - 17);
                if (path.EndsWith("/openai", StringComparison.Ordinal)) path = path.Substring(0, path.Length - 7);
                if (path.Length == 0) path = "/v1beta";
                if (!path.EndsWith("/interactions", StringComparison.Ordinal)) path += "/interactions";
            }
            else if (!path.EndsWith("/chat/completions", StringComparison.Ordinal)) path += "/chat/completions";
            return new UriBuilder(uri) { Path = path }.Uri;
        }

        public static JObject BuildRequest(LlmRequest request)
        {
            if (request?.Profile == null) throw new ArgumentException("请求缺少模型配置。", nameof(request));
            var profile = request.Profile;
            if (string.IsNullOrWhiteSpace(profile.Model)) throw new ChatServiceException("missing_model", "请先设置模型名称。");
            var native = profile.Provider == LlmProviderKind.GeminiInteractions;
            var payload = new JObject();
            // Provider extension fields are generation settings, never a replacement for conversation or auth.
            var reserved = new HashSet<string> { "model", "messages", "input", "system_instruction", "tools", "stream", "store", "api_key", "key", "previous_interaction_id", "continuation_token" };
            if (profile.ExtraParameters != null)
                foreach (var property in profile.ExtraParameters.Properties())
                    if (!reserved.Contains(property.Name)) payload[property.Name] = property.Value.DeepClone();
            payload.Merge(ModelThinkingPolicy.Identify(profile.Model, profile.BaseUrl, native).RequestFields(profile.ThinkingEnabled, profile.ReasoningEffort),
                new JsonMergeSettings { MergeArrayHandling = MergeArrayHandling.Replace });
            payload["model"] = profile.Model.Trim();
            // Native tool rounds require complete opaque steps, including thought signatures.
            payload["stream"] = request.Stream && !(native && request.Tools?.Count > 0);
            if (native) BuildGemini(request, payload); else BuildOpenAi(request, payload);
            return payload;
        }

        private static void BuildOpenAi(LlmRequest request, JObject payload)
        {
            var messages = new JArray();
            if (!string.IsNullOrWhiteSpace(request.SystemPrompt)) messages.Add(new JObject { ["role"] = "system", ["content"] = request.SystemPrompt });
            foreach (var message in request.Messages ?? new List<ChatMessage>())
            {
                if (message == null) continue;
                ValidateRole(message.Role);
                var item = new JObject { ["role"] = message.Role, ["content"] = OpenAiContent(message) };
                if (!string.IsNullOrEmpty(message.Name)) item["name"] = message.Name;
                if (message.Role == "tool")
                {
                    if (string.IsNullOrWhiteSpace(message.ToolCallId)) throw new ChatServiceException("invalid_tool_result", "工具结果缺少对应调用编号。");
                    item["tool_call_id"] = message.ToolCallId;
                }
                if (message.Role == "assistant")
                {
                    foreach (var key in new[] { "reasoning_content", "reasoning_details" })
                        if (message.ProviderMetadata?[key] != null) item[key] = message.ProviderMetadata[key].DeepClone();
                    if (message.ToolCalls?.Count > 0)
                    {
                        item["tool_calls"] = new JArray(message.ToolCalls.Select(OpenAiToolCall));
                        if (string.IsNullOrEmpty(message.Text)) item["content"] = JValue.CreateNull();
                    }
                }
                messages.Add(item);
            }
            payload["messages"] = messages;
            if (request.Profile.Temperature.HasValue) payload["temperature"] = request.Profile.Temperature.Value;
            if (request.Profile.OutputTokenLimit > 0)
            {
                if (payload["max_tokens"] != null)
                {
                    var thinkingBudget = (int?)payload["thinking"]?["budget_tokens"] ?? 0;
                    payload["max_tokens"] = Math.Max(request.Profile.OutputTokenLimit.Value, thinkingBudget + 1);
                }
                else payload["max_completion_tokens"] = request.Profile.OutputTokenLimit.Value;
            }
            if (request.JsonMode) payload["response_format"] = new JObject { ["type"] = "json_object" };
            if (request.Tools?.Count > 0)
                payload["tools"] = new JArray(request.Tools.Select(tool => new JObject { ["type"] = "function", ["function"] = ToolDefinition(tool) }));
        }

        private static void BuildGemini(LlmRequest request, JObject payload)
        {
            var systems = new List<string>();
            if (!string.IsNullOrWhiteSpace(request.SystemPrompt)) systems.Add(request.SystemPrompt);
            var input = new JArray();
            foreach (var message in request.Messages ?? new List<ChatMessage>())
            {
                if (message == null) continue;
                ValidateRole(message.Role);
                if (message.Role == "system" || message.Role == "developer") { systems.Add(message.Text ?? ""); continue; }
                if (message.Role == "tool")
                {
                    if (string.IsNullOrWhiteSpace(message.ToolCallId)) throw new ChatServiceException("invalid_tool_result", "工具结果缺少对应调用编号。");
                    input.Add(new JObject { ["type"] = "function_result", ["call_id"] = message.ToolCallId, ["name"] = message.Name ?? "", ["result"] = message.Text ?? "" });
                    continue;
                }
                if (message.Role == "assistant" && message.ProviderMetadata?[GeminiStepsKey] is JArray steps && steps.Count > 0)
                {
                    foreach (var step in steps) input.Add(step.DeepClone());
                    continue;
                }
                input.Add(new JObject { ["type"] = message.Role == "assistant" ? "model_output" : "user_input", ["content"] = GeminiContent(message) });
                if (message.Role == "assistant" && message.ToolCalls?.Count > 0)
                    foreach (var call in message.ToolCalls)
                        input.Add(new JObject { ["type"] = "function_call", ["id"] = call.Id, ["name"] = call.Name, ["arguments"] = ParseArguments(call.Arguments) });
            }
            payload["system_instruction"] = string.Join("\n\n", systems);
            payload["input"] = input;
            payload["store"] = false;
            var generation = payload["generation_config"] as JObject ?? new JObject();
            if (request.Profile.Temperature.HasValue) generation["temperature"] = request.Profile.Temperature.Value;
            if (request.Profile.OutputTokenLimit > 0) generation["max_output_tokens"] = request.Profile.OutputTokenLimit.Value;
            if (generation.HasValues) payload["generation_config"] = generation;
            // Native Interactions format (googleapis/python-genai _gaos TextResponseFormat).
            if (request.JsonMode) payload["response_format"] = new JObject { ["type"] = "text", ["mime_type"] = "application/json" };
            if (request.Tools?.Count > 0)
                payload["tools"] = new JArray(request.Tools.Select(tool => { var value = ToolDefinition(tool); value["type"] = "function"; return value; }));
        }

        private static JObject ToolDefinition(ToolDefinition tool)
        {
            if (tool == null || string.IsNullOrWhiteSpace(tool.Name)) throw new ChatServiceException("invalid_tool", "工具定义缺少名称。");
            return new JObject { ["name"] = tool.Name, ["description"] = tool.Description ?? "", ["parameters"] = tool.Parameters?.DeepClone() ?? new JObject { ["type"] = "object" } };
        }

        private static JObject OpenAiToolCall(ToolCall call)
        {
            var result = call.ProviderMetadata == null ? new JObject() : (JObject)call.ProviderMetadata.DeepClone();
            result["id"] = call.Id;
            result["type"] = "function";
            result["function"] = new JObject { ["name"] = call.Name, ["arguments"] = call.Arguments ?? "{}" };
            return result;
        }

        private static JToken OpenAiContent(ChatMessage message)
        {
            var parts = new JArray();
            if (!string.IsNullOrEmpty(message.Text)) parts.Add(new JObject { ["type"] = "text", ["text"] = message.Text });
            var attachmentCount = 0;
            foreach (var attachment in message.Attachments ?? new List<ChatAttachment>())
            {
                if (attachment == null || !string.IsNullOrEmpty(attachment.GeneratedImageTaskId)) continue;
                attachmentCount++;
                var mime = attachment.MimeType ?? "application/octet-stream";
                var isImage = mime.StartsWith("image/", StringComparison.OrdinalIgnoreCase);
                var data = attachment.Data == null ? null : "data:" + mime + ";base64," + Convert.ToBase64String(attachment.Data);
                if (data == null && isImage && ValidRemoteUrl(attachment.RemoteUrl)) data = attachment.RemoteUrl;
                if (data == null) { parts.Add(MissingAttachment(attachment)); continue; }
                parts.Add(isImage
                    ? new JObject { ["type"] = "image_url", ["image_url"] = new JObject { ["url"] = data } }
                    : new JObject { ["type"] = "file", ["file"] = new JObject { ["filename"] = attachment.Name, ["file_data"] = data } });
            }
            return attachmentCount == 0 ? new JValue(message.Text ?? "") : parts;
        }

        private static JArray GeminiContent(ChatMessage message)
        {
            var parts = new JArray();
            if (!string.IsNullOrEmpty(message.Text)) parts.Add(new JObject { ["type"] = "text", ["text"] = message.Text });
            foreach (var attachment in message.Attachments ?? new List<ChatAttachment>())
            {
                if (attachment == null || !string.IsNullOrEmpty(attachment.GeneratedImageTaskId)) continue;
                var mime = attachment.MimeType ?? "application/octet-stream";
                if (attachment.Data == null) { parts.Add(MissingAttachment(attachment)); continue; }
                if (mime.StartsWith("text/", StringComparison.OrdinalIgnoreCase) || mime == "application/json")
                    parts.Add(new JObject { ["type"] = "text", ["text"] = new UTF8Encoding(false, true).GetString(attachment.Data) });
                else if (mime.StartsWith("image/", StringComparison.OrdinalIgnoreCase) || mime == "application/pdf")
                    parts.Add(new JObject { ["type"] = mime == "application/pdf" ? "document" : "image", ["mime_type"] = mime, ["data"] = Convert.ToBase64String(attachment.Data) });
                else throw new ChatServiceException("unsupported_attachment", "Gemini 原生接口支持图片、PDF 和 UTF-8 文本，请先转换此附件。");
            }
            if (parts.Count == 0) parts.Add(new JObject { ["type"] = "text", ["text"] = "" });
            return parts;
        }

        private static JObject MissingAttachment(ChatAttachment attachment) => new JObject { ["type"] = "text", ["text"] = "[历史附件不可用：" + (attachment.Name ?? "附件") + "]" };
        private static bool ValidRemoteUrl(string value) => Uri.TryCreate(value, UriKind.Absolute, out var uri) && (uri.Scheme == "https" || uri.Scheme == "http");
        private static void ValidateRole(string role)
        {
            if (role != "user" && role != "assistant" && role != "system" && role != "developer" && role != "tool")
                throw new ChatServiceException("invalid_role", "消息包含不支持的角色类型。");
        }
        private static JToken ParseArguments(string raw)
        {
            try { return JToken.Parse(string.IsNullOrWhiteSpace(raw) ? "{}" : raw); }
            catch (JsonException error) { throw new ChatServiceException("invalid_tool_arguments", "工具调用参数不是有效 JSON。", inner: error); }
        }

        public static LlmResponse ParseResponse(JObject body, LlmProviderKind provider)
        {
            CheckError(body);
            var result = new LlmResponse { ResponseId = (string)body["id"] ?? "" };
            TokenUsageCodec.Merge(result.Usage, TokenUsageCodec.Parse(body["usage"] ?? body["usage_metadata"]));
            if (provider == LlmProviderKind.GeminiInteractions)
            {
                var steps = body["steps"] as JArray ?? body["outputs"] as JArray ?? new JArray();
                result.ProviderMetadata[GeminiStepsKey] = steps.DeepClone();
                result.Text = GeminiText(steps);
                result.FinishReason = (string)body["status"] ?? "completed";
                foreach (var step in steps.OfType<JObject>())
                {
                    if ((string)step["type"] == "function_call") result.ToolCalls.Add(ParseGeminiTool(step));
                    if ((string)step["type"] == "model_output" && step["content"] is JArray content)
                        foreach (var part in content.OfType<JObject>())
                            if ((string)part["type"] == "function_call") result.ToolCalls.Add(ParseGeminiTool(part));
                }
            }
            else
            {
                var choice = body["choices"]?.First as JObject;
                var message = choice?["message"] as JObject;
                result.Text = TextContent(message?["content"]);
                result.FinishReason = (string)choice?["finish_reason"] ?? "";
                foreach (var key in new[] { "reasoning_content", "reasoning_details" })
                    if (message?[key] != null) result.ProviderMetadata[key] = message[key].DeepClone();
                if (message?["tool_calls"] is JArray calls)
                    foreach (var call in calls.OfType<JObject>()) result.ToolCalls.Add(ParseOpenAiTool(call));
            }
            EnsureUsable(result);
            return result;
        }

        public static void CheckError(JObject body)
        {
            var state = ((string)body["status"] ?? "").ToLowerInvariant();
            var eventType = (string)body["event_type"] ?? (string)body["type"] ?? "";
            if (body["error"] != null && body["error"].Type != JTokenType.Null || body["errors"] is JArray errors && errors.Count > 0 || state == "failed" || state == "cancelled" || state == "incomplete"
                || state == "requires_continuation" || eventType == "error" || eventType == "interaction.failed" || eventType == "interaction.cancelled")
                throw new ChatServiceException("provider_error", "模型服务返回失败或未完成状态。", requestMayHaveCompleted: true);
        }

        public static void EnsureUsable(LlmResponse response)
        {
            if (string.IsNullOrWhiteSpace(response.Text) && response.ToolCalls.Count == 0)
                throw new ChatServiceException("empty_response", "模型没有返回可显示的文本或工具调用。", requestMayHaveCompleted: true);
        }

        internal static string TextContent(JToken content)
        {
            if (content == null || content.Type == JTokenType.Null) return "";
            if (content.Type == JTokenType.String) return (string)content;
            if (!(content is JArray array)) return "";
            var output = new StringBuilder();
            foreach (var part in array.OfType<JObject>())
                if ((string)part["type"] == "text" || (string)part["type"] == "output_text") output.Append((string)part["text"] ?? "");
            return output.ToString();
        }

        internal static string GeminiText(JArray steps)
        {
            var output = new StringBuilder();
            foreach (var step in steps.OfType<JObject>())
            {
                if ((string)step["type"] == "text") output.Append((string)step["text"] ?? "");
                if ((string)step["type"] == "model_output") output.Append(TextContent(step["content"]));
            }
            return output.ToString();
        }

        internal static ToolCall ParseOpenAiTool(JObject call)
        {
            var args = call["function"]?["arguments"];
            return new ToolCall { Id = (string)call["id"] ?? "", Name = (string)call["function"]?["name"] ?? "", Arguments = args?.Type == JTokenType.String ? (string)args : args?.ToString(Formatting.None) ?? "{}", ProviderMetadata = (JObject)call.DeepClone() };
        }

        internal static ToolCall ParseGeminiTool(JObject call)
            => new ToolCall { Id = (string)call["id"] ?? (string)call["call_id"] ?? "", Name = (string)call["name"] ?? "", Arguments = call["arguments"]?.ToString(Formatting.None) ?? "{}", ProviderMetadata = (JObject)call.DeepClone() };
    }
}
