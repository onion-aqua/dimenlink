using System;
using System.Linq;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public enum ThinkingAvailability { Unknown, AlwaysOff, Switchable, AlwaysOn }
    public enum ThinkingWireFormat { None, Effort, EnabledType, AdaptiveType, EnableThinking, ChatTemplate, ClaudeBudget, OpenRouter, GeminiInteractions }

    public sealed class ThinkingCapabilities
    {
        public string Family = "Unknown";
        public ThinkingAvailability Availability;
        public ThinkingWireFormat Format;
        public string[] Efforts = Array.Empty<string>();
        public bool SeparateReasoning;
        public bool CanToggle => Availability == ThinkingAvailability.Switchable;
        public bool IsEnabled(bool preference) => Availability == ThinkingAvailability.AlwaysOn || (CanToggle && preference);

        public string NormalizeEffort(string effort)
        {
            if (Efforts.Length == 0) return "medium";
            if (Efforts.Contains(effort)) return effort;
            if (effort == "minimal" || effort == "low") return Efforts[0];
            if (effort == "high") return Efforts[Efforts.Length - 1];
            return Efforts.Contains("medium") ? "medium" : Efforts[0];
        }

        public JObject RequestFields(bool enabled, string effort)
        {
            var fields = new JObject();
            if (Availability == ThinkingAvailability.Unknown || Availability == ThinkingAvailability.AlwaysOff) return fields;
            var on = IsEnabled(enabled);
            var level = NormalizeEffort(effort);
            switch (Format)
            {
                case ThinkingWireFormat.Effort: fields["reasoning_effort"] = on ? level : "none"; break;
                case ThinkingWireFormat.EnabledType: fields["thinking"] = new JObject { ["type"] = on ? "enabled" : "disabled" }; break;
                case ThinkingWireFormat.AdaptiveType: fields["thinking"] = new JObject { ["type"] = on ? "adaptive" : "disabled" }; break;
                case ThinkingWireFormat.EnableThinking: fields["enable_thinking"] = on; break;
                case ThinkingWireFormat.ChatTemplate: fields["chat_template_kwargs"] = new JObject { ["enable_thinking"] = on }; break;
                case ThinkingWireFormat.ClaudeBudget:
                    var budget = level == "minimal" ? 1024 : level == "low" ? 2048 : level == "high" ? 8192 : 4096;
                    fields["thinking"] = new JObject { ["type"] = on ? "enabled" : "disabled" };
                    if (on) { fields["thinking"]["budget_tokens"] = budget; fields["max_tokens"] = budget + 8192; }
                    break;
                case ThinkingWireFormat.OpenRouter:
                    fields["reasoning"] = new JObject { ["enabled"] = on };
                    if (on && Efforts.Length > 0) fields["reasoning"]["effort"] = level;
                    break;
                case ThinkingWireFormat.GeminiInteractions:
                    fields["generation_config"] = new JObject { ["thinking_level"] = on ? level : "low" };
                    break;
            }
            if (SeparateReasoning) fields["reasoning_split"] = true;
            return fields;
        }
    }

    /// <summary>Port of the source model capability table; unknown models receive no guessed parameters.</summary>
    public static class ModelThinkingPolicy
    {
        private static readonly string[] Levels = { "minimal", "low", "medium", "high" };
        private static readonly string[] Standard = { "low", "medium", "high" };

        public static ThinkingCapabilities Identify(string model, string baseUrl = "", bool geminiNative = false)
        {
            var name = (model ?? "").Trim().ToLowerInvariant().Split('/').Last();
            Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri);
            var host = uri?.Host.ToLowerInvariant() ?? "";
            var local = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]";
            var ollama = HostIs(host, "ollama.com") || (local && uri?.Port == 11434);
            var result = new ThinkingCapabilities();

            if (Match(name, @"^gpt-(?:5|6)(?:[.:-]|$)"))
            {
                if (name.Contains("chat") || name.Contains("instant")) result = Ordinary("GPT Chat");
                else if (name.Contains("pro")) result = Fixed("GPT Pro", new[] { "high" });
                else if (name.StartsWith("gpt-6", StringComparison.Ordinal) || name.Contains("codex")) result = Fixed("GPT Reasoning", Standard);
                else if (Match(name, @"^gpt-5\.\d+")) result = Toggle("GPT-5.x", ThinkingWireFormat.Effort, Standard);
                else result = Fixed("GPT-5", Levels);
            }
            else if (Match(name, @"^o[134](?:-|:|$)") || name.StartsWith("gpt-oss", StringComparison.Ordinal)) result = Fixed("OpenAI Reasoning", Standard);
            else if (name.StartsWith("gpt-", StringComparison.Ordinal) || name.StartsWith("chatgpt-", StringComparison.Ordinal)) result = Ordinary("GPT");
            else if (name.StartsWith("gemini-", StringComparison.Ordinal))
            {
                if (Match(name, @"^gemini-3(?:[.:-]|$)"))
                {
                    var levels = name.StartsWith("gemini-3-pro", StringComparison.Ordinal) ? new[] { "low", "high" }
                        : name.Contains("flash") && !Match(name, @"^gemini-3\.[78]") ? Levels : Standard;
                    result = Fixed("Gemini 3", levels);
                    if (geminiNative) result.Format = ThinkingWireFormat.GeminiInteractions;
                }
                else if (name.StartsWith("gemini-2.5", StringComparison.Ordinal) && !geminiNative)
                    result = name.Contains("pro") ? Fixed("Gemini 2.5 Pro", Standard) : Toggle("Gemini 2.5 Flash", ThinkingWireFormat.Effort, Levels);
            }
            else if (name.StartsWith("deepseek-", StringComparison.Ordinal))
            {
                if (name.Contains("reasoner") || Match(name, @"^deepseek-r1")) result = Fixed("DeepSeek Reasoner");
                else if (Match(name, @"^deepseek-(?:chat|flash|pro|v3\.[12]|v4-(?:flash|pro))(?:-|:|$)"))
                    result = Toggle("DeepSeek", host.Contains("dashscope") ? ThinkingWireFormat.EnableThinking : ThinkingWireFormat.EnabledType);
            }
            else if (name.StartsWith("qwq", StringComparison.Ordinal)) result = Fixed("QwQ");
            else if (name.StartsWith("qwen", StringComparison.Ordinal))
            {
                if (name.Contains("thinking")) result = Fixed("Qwen Thinking");
                else if (name.Contains("coder") || name.Contains("instruct")) result = Ordinary("Qwen Instruct / Coder");
                else if (Match(name, @"^qwen(?:3|-(?:plus|turbo|flash|max-latest))")) result = Toggle("Qwen", local && !ollama ? ThinkingWireFormat.ChatTemplate : ThinkingWireFormat.EnableThinking);
                else result = Ordinary("Qwen");
            }
            else if (name.StartsWith("mimo-v2-flash", StringComparison.Ordinal) && local) result = Toggle("MiMo V2 Flash (local)", ThinkingWireFormat.ChatTemplate);
            else if (name.StartsWith("hunyuan-a13b", StringComparison.Ordinal) && local) result = Toggle("Hunyuan A13B (local)", ThinkingWireFormat.ChatTemplate);
            else if (name.StartsWith("glm-", StringComparison.Ordinal))
            {
                if (name.StartsWith("glm-5.3", StringComparison.Ordinal)) result = Fixed("GLM-5.3");
                else if (Match(name, @"^glm-(?:4\.[567]|5)(?:[.:-]|$)")) result = Toggle("GLM", ThinkingWireFormat.EnabledType);
                else if (name.StartsWith("glm-z1", StringComparison.Ordinal)) result = Fixed("GLM-Z1");
            }
            else if (name.StartsWith("kimi-", StringComparison.Ordinal))
            {
                if (name.StartsWith("kimi-k3", StringComparison.Ordinal)) result = Fixed("Kimi K3", new[] { "low", "high" });
                else if (name.Contains("thinking") || name.StartsWith("kimi-k2.7-code", StringComparison.Ordinal)) result = Fixed("Kimi Thinking");
                else if (Match(name, @"^kimi-k2[.-][56]")) result = Toggle("Kimi K2.5 / K2.6", ThinkingWireFormat.EnabledType);
                else result = Ordinary("Kimi");
            }
            else if (name.StartsWith("minimax-", StringComparison.Ordinal))
            {
                if (name.StartsWith("minimax-m3", StringComparison.Ordinal)) result = Toggle("MiniMax M3", ThinkingWireFormat.AdaptiveType, separate: true);
                else if (Match(name, @"^minimax-m[12]")) result = Fixed("MiniMax Reasoning", separate: true);
            }
            else if (name.StartsWith("claude-", StringComparison.Ordinal))
                result = Match(name, @"^claude-(?:3[.-]7|(?:sonnet|opus|haiku)-4|4-(?:sonnet|opus|haiku))")
                    ? Toggle("Claude Extended Thinking", ThinkingWireFormat.ClaudeBudget, Levels) : Ordinary("Claude");
            else if (name.StartsWith("grok-", StringComparison.Ordinal))
            {
                if (name.Contains("non-reasoning")) result = Ordinary("Grok Non-reasoning");
                else if (name.StartsWith("grok-3-mini", StringComparison.Ordinal)) result = Fixed("Grok 3 Mini", new[] { "low", "high" });
                else if (Match(name, @"^grok-4\.[56]")) result = Fixed("Grok 4.5 / 4.6", Standard);
                else if (name.StartsWith("grok-4", StringComparison.Ordinal) || name.Contains("reasoning")) result = Fixed("Grok Reasoning");
                else result = Ordinary("Grok");
            }

            if (geminiNative) return result.Format == ThinkingWireFormat.GeminiInteractions ? result : new ThinkingCapabilities { Family = "Gemini Interactions" };
            if (result.Availability == ThinkingAvailability.Unknown || result.Availability == ThinkingAvailability.AlwaysOff) return result;
            if (HostIs(host, "openrouter.ai"))
            {
                result.Format = ThinkingWireFormat.OpenRouter;
                if (result.Efforts.Length == 0 && result.CanToggle) result.Efforts = Standard;
                result.SeparateReasoning = false;
            }
            else if (ollama)
            {
                result.Format = ThinkingWireFormat.Effort;
                if (result.Efforts.Length == 0) result.Efforts = Standard;
                result.SeparateReasoning = false;
            }
            return result;
        }

        private static bool HostIs(string host, string domain) => host == domain || host.EndsWith("." + domain, StringComparison.Ordinal);
        private static bool Match(string input, string pattern) => Regex.IsMatch(input, pattern, RegexOptions.CultureInvariant);
        private static ThinkingCapabilities Ordinary(string family) => new ThinkingCapabilities { Family = family, Availability = ThinkingAvailability.AlwaysOff };
        private static ThinkingCapabilities Toggle(string family, ThinkingWireFormat format, string[] efforts = null, bool separate = false)
            => new ThinkingCapabilities { Family = family, Availability = ThinkingAvailability.Switchable, Format = format, Efforts = efforts ?? Array.Empty<string>(), SeparateReasoning = separate };
        private static ThinkingCapabilities Fixed(string family, string[] efforts = null, bool separate = false)
            => new ThinkingCapabilities { Family = family, Availability = ThinkingAvailability.AlwaysOn, Format = efforts == null ? ThinkingWireFormat.None : ThinkingWireFormat.Effort, Efforts = efforts ?? Array.Empty<string>(), SeparateReasoning = separate };
    }
}
