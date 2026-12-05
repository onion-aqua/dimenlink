using System.Globalization;
using Newtonsoft.Json.Linq;
using UnityEngine.UIElements;

namespace Campus.Story.Editor
{
    public sealed partial class StoryPreviewWindow
    {
        void RenderGeneratedCost(JObject generation)
        {
            var panel = generatedOutline.parent;
            var costs = panel.Q<Foldout>("generatedCost");
            if (costs == null)
            {
                costs = new Foldout { name = "generatedCost", text = "生成用量与费用", value = false };
                panel.Insert(panel.IndexOf(generatedOutline), costs);
            }
            costs.Clear();

            var revision = generation["costSummary"]?["revision"];
            var story = generation["costSummary"]?["story"];
            var legacyModel = generation["generationUsage"];
            var legacyVoice = generation["voice"]?["metrics"];
            costs.Add(Detail($"当前版本  ·  模型调用 {Count(revision, "modelRequests", legacyModel, "requests")}" +
                $"  ·  输入 {Count(revision, "modelInputTokens")} token  ·  输出 {Count(revision, "modelOutputTokens")} token" +
                $"\n语音合成 {Count(revision, "ttsRequests", legacyVoice, "requests")}  ·  " +
                $"音频缓存命中 {Count(revision, "audioCacheHits", legacyVoice, "cacheHits")}" +
                $"  ·  版本音频 {Count(revision, "audioBytes", legacyVoice, "audioBytes")} B"));
            costs.Add(Detail($"模型缓存命中 {Count(revision, "modelCacheHits")}  ·  " +
                $"节省输入 {Count(revision, "savedModelInputTokens")} token  ·  输出 {Count(revision, "savedModelOutputTokens")} token" +
                $"\n语音缓存节省 {Count(revision, "savedTtsCharacters")} 字符  ·  " +
                $"存储缓存 {Count(revision, "cacheAudioBytes", legacyVoice, "cacheBytes")} B" +
                $"\n缓存费用节省 {Amount(revision, "cachedEstimatedSavings", "savedCurrency")}"));
            costs.Add(Detail($"版本估算费用 {Amount(revision, "estimatedCost", "currency")}  ·  " +
                $"计费数据 {((bool?)revision?["costComplete"] == true ? "完整" : "不完整")}" +
                $"\n剧情累计费用 {Amount(story, "estimatedCost", "currency")}  ·  " +
                $"计费数据 {((bool?)story?["costComplete"] == true ? "完整" : "不完整")}"));
        }

        static string Count(JToken data, string key, JToken fallback = null, string fallbackKey = null)
        {
            long? count = (long?)data?[key];
            if (!count.HasValue && fallbackKey != null)
                count = (long?)fallback?[fallbackKey];
            return count?.ToString("N0", CultureInfo.InvariantCulture) ?? "—";
        }

        static string Amount(JToken data, string key, string currencyKey)
        {
            double? amount = (double?)data?[key];
            string currency = (string)data?[currencyKey];
            return amount.HasValue && !string.IsNullOrEmpty(currency)
                ? $"{amount.Value.ToString("G8", CultureInfo.InvariantCulture)} {currency}"
                : "Unknown";
        }
    }
}
