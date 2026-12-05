using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    internal sealed class LlmStreamDecoder
    {
        private readonly LlmProviderKind provider;
        private readonly Action<LlmDelta> onDelta;
        private readonly StringBuilder text = new StringBuilder();
        private readonly SortedDictionary<int, JObject> toolCalls = new SortedDictionary<int, JObject>();
        private readonly SortedDictionary<int, JObject> reasoningDetails = new SortedDictionary<int, JObject>();
        private readonly LlmResponse result = new LlmResponse();
        private bool complete;

        public LlmStreamDecoder(LlmProviderKind provider, Action<LlmDelta> onDelta)
        { this.provider = provider; this.onDelta = onDelta; }

        public bool Accept(SseFrame frame)
        {
            var data = frame.Data.Trim();
            if (data.Length == 0) return false;
            if (data.Equals("[DONE]", StringComparison.OrdinalIgnoreCase)) { complete = true; return true; }
            var item = LlmHttpProvider.ParseObject(data);
            if (item["event_type"] == null && frame.Event.Length > 0) item["event_type"] = frame.Event;
            LlmWireCodec.CheckError(item);
            if (item["id"] != null) result.ResponseId = (string)item["id"];
            ReadUsage(item);
            if (provider == LlmProviderKind.GeminiInteractions) return AcceptGemini(item);
            AcceptOpenAi(item);
            return false;
        }

        private void AcceptOpenAi(JObject item)
        {
            var choice = item["choices"]?.First as JObject;
            var delta = choice?["delta"] as JObject;
            if (delta != null)
            {
                Emit(LlmWireCodec.TextContent(delta["content"]));
                if (delta["reasoning_content"] != null)
                    result.ProviderMetadata["reasoning_content"] = ((string)result.ProviderMetadata["reasoning_content"] ?? "") + (string)delta["reasoning_content"];
                if (delta["reasoning_details"] is JArray details)
                    foreach (var detail in details.OfType<JObject>())
                    {
                        var index = (int?)detail["index"] ?? reasoningDetails.Count;
                        if (!reasoningDetails.TryGetValue(index, out var aggregate)) reasoningDetails[index] = aggregate = new JObject();
                        MergeFragment(aggregate, detail, "text", "data", "summary");
                    }
                if (delta["tool_calls"] is JArray calls)
                    foreach (var call in calls.OfType<JObject>())
                    {
                        var index = (int?)call["index"] ?? 0;
                        if (!toolCalls.TryGetValue(index, out var aggregate)) toolCalls[index] = aggregate = new JObject();
                        if (call["id"] != null) aggregate["id"] = call["id"].DeepClone();
                        if (call["type"] != null) aggregate["type"] = call["type"].DeepClone();
                        if (!(aggregate["function"] is JObject function)) aggregate["function"] = function = new JObject();
                        if (call["function"] is JObject functionDelta) MergeFragment(function, functionDelta, "name", "arguments");
                    }
            }
            // Compatibility with gateways using an output-text event on this endpoint.
            if ((string)item["type"] == "response.output_text.delta" && item["delta"]?.Type == JTokenType.String) Emit((string)item["delta"]);
            if (choice?["finish_reason"] != null && choice["finish_reason"].Type != JTokenType.Null)
            {
                complete = true;
                result.FinishReason = (string)choice["finish_reason"];
            }
        }

        private bool AcceptGemini(JObject item)
        {
            var type = (string)item["event_type"] ?? (string)item["type"] ?? "";
            if (item["interaction"] is JObject interaction)
            {
                LlmWireCodec.CheckError(interaction);
                if (interaction["id"] != null) result.ResponseId = (string)interaction["id"];
                ReadUsage(interaction);
                if (type == "interaction.completed")
                {
                    var steps = interaction["steps"] as JArray ?? interaction["outputs"] as JArray;
                    if (steps != null)
                    {
                        result.ProviderMetadata[LlmWireCodec.GeminiStepsKey] = steps.DeepClone();
                        if (text.Length == 0) Emit(LlmWireCodec.GeminiText(steps));
                        foreach (var step in steps.OfType<JObject>())
                            if ((string)step["type"] == "function_call") result.ToolCalls.Add(LlmWireCodec.ParseGeminiTool(step));
                    }
                }
            }
            if (type == "interaction.completed") { complete = true; result.FinishReason = "completed"; return true; }
            if ((type == "step.delta" || type == "content.delta") && item["delta"] is JObject delta && (string)delta["type"] == "text")
                Emit((string)delta["text"] ?? "");
            return false;
        }

        private void ReadUsage(JObject item)
        {
            var token = item["usage"] ?? item["usage_metadata"];
            if (token == null) return;
            var usage = TokenUsageCodec.Parse(token);
            TokenUsageCodec.Merge(result.Usage, usage);
            onDelta?.Invoke(new LlmDelta { Kind = "usage", Usage = usage });
        }

        private void Emit(string value)
        {
            if (string.IsNullOrEmpty(value)) return;
            if (text.Length + value.Length > LlmHttpProvider.MaximumResponseBytes)
                throw new ChatServiceException("response_too_large", "模型输出超过大小限制。", requestMayHaveCompleted: true);
            text.Append(value);
            onDelta?.Invoke(new LlmDelta { Text = value });
        }

        public LlmResponse Finish()
        {
            if (!complete) throw new ChatServiceException("truncated_stream", "模型流式连接在完成标记之前结束。", requestMayHaveCompleted: true);
            result.Text = text.ToString();
            if (reasoningDetails.Count > 0) result.ProviderMetadata["reasoning_details"] = new JArray(reasoningDetails.Values);
            foreach (var call in toolCalls.Values) result.ToolCalls.Add(LlmWireCodec.ParseOpenAiTool(call));
            LlmWireCodec.EnsureUsable(result);
            foreach (var call in result.ToolCalls) onDelta?.Invoke(new LlmDelta { Kind = "tool_call", ToolCall = call });
            return result;
        }

        private static void MergeFragment(JObject target, JObject fragment, params string[] concatenate)
        {
            foreach (var property in fragment.Properties())
            {
                if (concatenate.Contains(property.Name) && property.Value.Type == JTokenType.String)
                    target[property.Name] = ((string)target[property.Name] ?? "") + (string)property.Value;
                else target[property.Name] = property.Value.DeepClone();
            }
        }
    }
}
