using System;
using System.Collections.Generic;
using System.Text;
using System.Text.RegularExpressions;

namespace Campus.Chat
{
    public static class SpeechText
    {
        private static readonly Regex Cue = new Regex(@"\[([^\[\]\r\n]{1,160})\]", RegexOptions.Compiled);
        private static readonly Regex DramaTag = new Regex(@"<\s*/?\s*(?:whisper|emphasis|soft|fast|slow|stress|forceful)\s*>", RegexOptions.IgnoreCase);
        private static readonly Regex Breath = new Regex(@"\b(?:breath\w*|inhale|exhale|panting|gasp\w*|wheezing|airy|sigh\w*|groaning|sobbing|yawning|snoring)\b|喘息|喘气|吸气|呼气|气声|呼吸|叹气|呻吟|息遣い|吐息|ため息", RegexOptions.IgnoreCase);
        private static readonly HashSet<string> Emotions = new HashSet<string>(StringComparer.OrdinalIgnoreCase) {
            "happy", "sad", "angry", "relaxed", "calm", "curious", "worried", "hopeful", "excited", "confident", "shy", "surprised", "empathetic", "friendly", "grateful", "relieved", "nervous", "sarcastic", "neutral"
        };
        private static readonly Dictionary<string, string> LanguageNames = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) {
            ["chinese"]="zh", ["中文"]="zh", ["japanese"]="ja", ["jp"]="ja", ["日语"]="ja", ["日本語"]="ja", ["english"]="en", ["英语"]="en", ["korean"]="ko", ["french"]="fr", ["german"]="de", ["russian"]="ru", ["portuguese"]="pt", ["spanish"]="es", ["italian"]="it", ["thai"]="th", ["indonesian"]="id", ["vietnamese"]="vi", ["malay"]="ms", ["filipino"]="fil", ["arabic"]="ar", ["自动"]="auto", ["自动识别"]="auto"
        };
        public static string NormalizeLanguage(string value)
        {
            value = (value ?? "").Trim().ToLowerInvariant().Replace('_', '-');
            if (value.Length == 0) return "auto";
            if (LanguageNames.TryGetValue(value, out var code)) return code;
            return value.Split('-')[0];
        }
        public static string Plain(string text) => Cue.Replace(DramaTag.Replace(NormalizeJapanese(text ?? ""), ""), "").Trim();
        public static string NormalizeJapanese(string text)
        {
            const string gap = @"(?:[ \t\u3000\u200B-\u200D\uFEFF]|\[[^\[\]\r\n]{1,80}\])";
            var result = Regex.Replace(text ?? "", "((?:…+|⋯+|‥+|[.．]{2,})" + gap + "*)((?:[っつッツ]" + gap + "*)+)", match => {
                var tail = match.Groups[2].Value;
                int end = match.Index + match.Length;
                var tokens = Regex.Matches(tail, @"(\[[^\[\]\r\n]{1,80}\])|[っつッツ]");
                Match lastTsu = null; foreach (Match token in tokens) if (!token.Groups[1].Success) lastTsu = token;
                var after = lastTsu == null ? "" : Cue.Replace(tail.Substring(lastTsu.Index + lastTsu.Length), "");
                if (end < text.Length && Regex.IsMatch(text.Substring(end, 1), @"[\p{L}\p{M}\p{N}々ー]") && !Regex.IsMatch(after, @"[ \t\u3000]")) return match.Value;
                return match.Groups[1].Value + Regex.Replace(tail, @"(\[[^\[\]\r\n]{1,80}\])|[っつッツ]", m => m.Groups[1].Value);
            });
            return Regex.Replace(result, "((?:^|[\\s：:、，,。.!?！？…⋯‥])" + gap + @"*)[っッ]+(?=$|[\s、，,。.!?！？…⋯‥])", "$1", RegexOptions.Multiline);
        }
        public static string Fish(SpeechRequest request, bool mcp = false)
        {
            string input = NormalizeJapanese(SynthesisText(request));
            input = Regex.Replace(input, @"([.!?。！？…~～、，,：:；;])\1+", m => new string(m.Groups[1].Value[0], m.Groups[1].Value == "." ? 3 : m.Groups[1].Value == "…" ? 2 : 1));
            bool whisper = false; int pauses = 0, effects = 0, directions = 0;
            int budget = request.CueDensity == SpeechCueDensity.Off ? 0 : request.CueDensity == SpeechCueDensity.Sparse ? 1 : request.CueDensity == SpeechCueDensity.Rich ? 8 : 3;
            input = Cue.Replace(input, match => {
                string name = Regex.Replace(match.Groups[1].Value.Trim(), @"\s+", " "), lower = name.ToLowerInvariant();
                if (name.Contains(":")) return "";
                bool emotional = Emotions.Contains(lower);
                if (emotional) {
                    if (request.EmotionIntensity <= 0) return "";
                    if (match.Index > 0 && directions++ >= budget) return "";
                    return "[" + (request.EmotionIntensity > 1.2f ? "very " : "") + name + "]";
                }
                if (Breath.IsMatch(lower)) return "";
                if (lower.Contains("whisper")) {
                    if (whisper || budget == 0) return ""; whisper = true; return "[whispering]";
                }
                if (Regex.IsMatch(lower, @"^(?:(?:short|long)[ -]?)?(?:pause|break)$")) {
                    if (budget == 0 || pauses++ >= 3 || Plain(input.Substring(match.Index + match.Length)).Length == 0) return "";
                    return "[short pause]";
                }
                if (Regex.IsMatch(lower, @"^(laughing|chuckling|crying|screaming|shouting)$")) return budget > 0 && effects++ == 0 ? "[" + name + "]" : "";
                if (request.CueDensity == SpeechCueDensity.Off || directions++ >= budget) return "";
                return "[" + name + "]";
            });
            if (request.Asmr && !whisper) input = "[whispering]" + input;
            if (mcp && request.Profile.SentencePauseMs > 0) input = AddSentencePauses(input, request.Profile.SentencePauseMs);
            var model = (request.Profile.Model ?? "").Trim().ToLowerInvariant();
            if (model == "drama-3") input = CompileDrama3(input);
            else if (model == "s2-pro" || model == "s2.1-pro" || model == "s2.1-pro-free")
                input = Regex.Replace(input, @"\[whispering\]", "[whispering intimately into the microphone, hushed and clearly articulated throughout]", RegexOptions.IgnoreCase);
            return input.Trim();
        }
        public static string AddSentencePauses(string text, int milliseconds)
        {
            if (milliseconds <= 0) return text;
            string pause = milliseconds < 400 ? "[short pause]" : milliseconds < 700 ? "[pause]" : "[long pause]";
            int count = 0;
            // Latin dots are left untouched to preserve abbreviations, decimals and URLs.
            return Regex.Replace(text, @"[。！？!?]+(?:[」』”’）)】]*)", m => {
                var tail = text.Substring(m.Index + m.Length);
                if (count >= 3 || Plain(tail).Length == 0 || Regex.IsMatch(tail, @"^\s*\[(?:(?:short|long) )?pause\]", RegexOptions.IgnoreCase)) return m.Value;
                count++; return m.Value + pause;
            });
        }
        public static string CompileDrama3(string input)
        {
            var aliases = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) {
                ["whisper"]="whisper", ["whispering"]="whisper", ["near-whisper"]="whisper", ["soft"]="soft", ["soft tone"]="soft", ["low volume"]="soft", ["emphasis"]="emphasis", ["stress"]="stress", ["forceful"]="forceful", ["fast"]="fast", ["slow"]="slow", ["slow speech"]="slow"
            };
            // Normalize official wrappers into scope cues; never send malformed/unbalanced XML-like controls.
            input = Regex.Replace(input, @"<\s*(/?)\s*(whisper|emphasis|soft|fast|slow|stress|forceful)\s*>", m => m.Groups[1].Value == "/" ? "[delivery:end]" : "[" + m.Groups[2].Value.ToLowerInvariant() + "]", RegexOptions.IgnoreCase);
            var output = new StringBuilder(); string active = null;
            foreach (Match token in Regex.Matches(input, @"\[[^\[\]\r\n]+\]|[^\[]+|\["))
            {
                var value = token.Value;
                if (value.StartsWith("[") && value.EndsWith("]")) {
                    var name = value.Substring(1, value.Length - 2).Trim();
                    if (name == "delivery:end" || aliases.TryGetValue(name, out _)) {
                        if (active != null) output.Append("</").Append(active).Append('>');
                        active = name == "delivery:end" ? null : aliases[name];
                        if (active != null) output.Append('<').Append(active).Append('>');
                    } else output.Append(value);
                } else output.Append(value);
            }
            if (active != null) output.Append("</").Append(active).Append('>');
            return output.ToString();
        }
        public static string Instructions(SpeechRequest request)
        {
            var emotion = new StringBuilder();
            if (request.EmotionIntensity > 0 && request.Cues != null) foreach (var cue in request.Cues)
                if (cue.Kind == "emotion" && cue.StartSeconds <= 0 && Emotions.Contains(cue.Name ?? "")) emotion.Append(" Express ").Append(cue.Name).Append(" naturally.");
            return ((request.Profile.Instructions ?? "") + "\nRead only the supplied dialogue in its original language (" + NormalizeLanguage(request.Language) + "). Do not read control tags, translate, or add words." + emotion +
                (request.EmotionIntensity <= 0 ? " Use neutral delivery." : request.EmotionIntensity > 1.2f ? " Express the stated emotion clearly while keeping the same voice." : " Keep emotion natural and continuous.") +
                (request.CueDensity == SpeechCueDensity.Off ? " Do not add extra breaths, laughs, or sighs." : "") +
                (request.Asmr ? " Maintain a clear close whisper without adding breathing sounds or switching to normal voiced speech." : "")).Trim();
        }
        private static string SynthesisText(SpeechRequest request)
        {
            var prefix = new StringBuilder(); var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (request.Cues != null) foreach (var cue in request.Cues) {
                if (cue == null || cue.StartSeconds > 0 || cue.Kind != "emotion" && cue.Kind != "delivery" || !Regex.IsMatch(cue.Name ?? "", @"^[A-Za-z][A-Za-z -]{0,60}$") || !seen.Add(cue.Name)) continue;
                prefix.Append('[').Append(cue.Name).Append(']');
            }
            return prefix + (request.Text ?? "");
        }
        public static string ApplyCues(string immutableText, IReadOnlyList<TextSpeechCue> cues)
        {
            immutableText = immutableText ?? "";
            if (cues == null || cues.Count == 0) return immutableText;
            if (cues.Count > 64) throw new ArgumentException("每句最多 64 个语音提示。");
            var ordered = new List<TextSpeechCue>(cues); ordered.Sort((a,b) => a.Utf16Offset.CompareTo(b.Utf16Offset));
            var builder = new StringBuilder(); int previous = 0;
            foreach (var cue in ordered) {
                int index = cue.Utf16Offset;
                if (index < previous || index > immutableText.Length || index > 0 && index < immutableText.Length && char.IsHighSurrogate(immutableText[index - 1]) && char.IsLowSurrogate(immutableText[index])) throw new ArgumentException("语音提示位置无效。");
                if (!Regex.IsMatch(cue.Name ?? "", @"^[A-Za-z][A-Za-z -]{0,60}$")) throw new ArgumentException("语音提示格式无效。");
                builder.Append(immutableText, previous, index - previous).Append('[').Append(cue.Name).Append(']'); previous = index;
            }
            return builder.Append(immutableText, previous, immutableText.Length - previous).ToString();
        }
    }
    public sealed class TextSpeechCue { public int Utf16Offset; public string Name; }
}
