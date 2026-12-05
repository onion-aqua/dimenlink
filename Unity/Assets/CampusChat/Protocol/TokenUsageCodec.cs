using System;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public static class TokenUsageCodec
    {
        public static TokenUsage Parse(JToken source)
        {
            var usage = source as JObject;
            if (usage == null) return new TokenUsage();
            var promptDetails = usage["prompt_tokens_details"];
            var inputDetails = usage["input_tokens_details"] ?? usage["input_details"];
            var outputDetails = usage["completion_tokens_details"] ?? usage["output_tokens_details"] ?? usage["output_details"];
            return new TokenUsage {
                InputTokens = Number(usage, "prompt_tokens", "input_tokens", "total_input_tokens", "promptTokenCount"),
                OutputTokens = Number(usage, "completion_tokens", "output_tokens", "total_output_tokens", "candidatesTokenCount"),
                TotalTokens = Number(usage, "total_tokens", "totalTokenCount"),
                CachedInputTokens = Number(usage, "cached_tokens", "cached_input_tokens", "cache_read_input_tokens", "total_cached_tokens", "cachedContentTokenCount")
                    ?? Number(promptDetails, "cached_tokens", "cached_input_tokens", "cache_read_tokens", "cache_read_input_tokens")
                    ?? Number(inputDetails, "cached_tokens", "cached_input_tokens", "cache_read_tokens", "cache_read_input_tokens"),
                CacheCreationInputTokens = Number(usage, "cache_creation_input_tokens", "cache_write_input_tokens")
                    ?? Number(promptDetails, "cache_creation_input_tokens", "cache_creation_tokens", "cache_write_tokens")
                    ?? Number(inputDetails, "cache_creation_input_tokens", "cache_creation_tokens", "cache_write_tokens"),
                ReasoningTokens = Number(usage, "reasoning_tokens", "total_thought_tokens", "thoughtsTokenCount")
                    ?? Number(outputDetails, "reasoning_tokens", "thinking_tokens")
            };
        }

        public static void Merge(TokenUsage target, TokenUsage update)
        {
            if (target == null || update == null) return;
            target.InputTokens = update.InputTokens ?? target.InputTokens;
            target.OutputTokens = update.OutputTokens ?? target.OutputTokens;
            target.TotalTokens = update.TotalTokens ?? target.TotalTokens;
            target.CachedInputTokens = update.CachedInputTokens ?? target.CachedInputTokens;
            target.CacheCreationInputTokens = update.CacheCreationInputTokens ?? target.CacheCreationInputTokens;
            target.ReasoningTokens = update.ReasoningTokens ?? target.ReasoningTokens;
        }

        public static string CacheState(TokenUsage usage)
        {
            if (usage == null) return "unknown";
            if (usage.CachedInputTokens > 0) return "hit";
            if (usage.CachedInputTokens == 0 || usage.CacheCreationInputTokens > 0) return "miss";
            return "unknown";
        }

        private static long? Number(JToken token, params string[] names)
        {
            if (!(token is JObject)) return null;
            foreach (var name in names)
            {
                var value = token[name];
                if (value != null && value.Type != JTokenType.Null && long.TryParse(value.ToString(), out var result) && result >= 0)
                    return result;
            }
            return null;
        }
    }
}
