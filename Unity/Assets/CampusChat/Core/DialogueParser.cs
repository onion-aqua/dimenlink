using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

namespace Campus.Chat
{
    /// <summary>Pure incremental-safe conversion of model text into visible dialogue and typed cues.</summary>
    public static class DialogueParser
    {
        private static readonly Regex ControlTag = new Regex(@"\\?<\s*(/?)\s*(think|analysis|answer|tool_call|function_call|code)\b[^<>\r\n]*>", RegexOptions.IgnoreCase);
        private static readonly Regex MetadataLine = new Regex(@"^\s*(?:<\|[^\r\n|]+\|>|\x60{3,}(?:[a-z]+)?|(?:###\s*)?(?:assistant|user|system)\s*:?)\s*$", RegexOptions.IgnoreCase);
        private static readonly Regex CueTag = new Regex(@"\[([^\[\]\r\n]{1,160})\]");
        private static readonly string[] ControlNames = { "think", "analysis", "answer", "tool_call", "function_call", "code" };
        private static readonly HashSet<string> Emotions = Words("neutral relaxed happy curious excited confident surprised worried empathetic calm angry anxious ashamed bored compassionate contemptuous confused delighted depressed determined disappointed disdainful disgusted doubtful embarrassed encouraging enthusiastic envious friendly frustrated grateful guilty hopeful hysterical indifferent jealous lonely moved mysterious nervous nostalgic optimistic pessimistic proud regretful relieved resigned sad sarcastic satisfied scared sympathetic uncertain unhappy upset urgent shy");
        private static readonly HashSet<string> Faces = Words("neutral happy laughing angry sad crying shy tease cuddle surprised worried confused calm smile");
        private static readonly HashSet<string> Actions = Words("none acknowledge disagree think explain excited wave shy surprised comfort playful invite nod bow");
        private static readonly HashSet<string> Postures = Words("standing sitting lying stand sit lie kneel crouch neutral");
        private static readonly HashSet<string> Deliveries = new HashSet<string>(new[] {
            "in a hurry tone", "shouting", "screaming", "whispering", "unvoiced whispering", "whisper", "near-whisper",
            "soft tone", "breathy", "very breathy voice", "extremely breathy voiced speech", "low volume", "low voice",
            "soft intimate voice", "soft breathy voice", "airy voice", "inhale", "exhale", "sigh", "emphasis", "laughing",
            "chuckling", "sobbing", "crying loudly", "sighing", "groaning", "panting", "gasping", "yawning", "snoring",
            "clear throat", "audience laughing", "background laughter", "crowd laughing", "break", "long-break", "pause", "short pause", "soft", "fast", "slow", "stress", "forceful"
        }, StringComparer.OrdinalIgnoreCase);

        public static List<DialogueSegment> Parse(string text, RoleplayProfile profile, bool complete = true)
        {
            profile = profile ?? new RoleplayProfile();
            var visible = FilterControlMarkup(text ?? "", complete);
            if (!complete) visible = HideIncompleteSuffix(visible, profile);
            var segments = new List<DialogueSegment>();
            var prefix = SpeakerPattern(profile);
            var activeKind = SegmentKind.Dialogue;
            var activeCharacter = profile.CharacterId;
            foreach (var rawLine in ExpandLines(visible, prefix))
            {
                var line = rawLine.Trim();
                if (line.Length == 0 || MetadataLine.IsMatch(line)) continue;
                var match = prefix.Match(line);
                if (match.Success && match.Index == 0)
                {
                    var token = match.Value.Trim().TrimEnd(':', '：').Trim().Trim('*', '_').Trim();
                    activeKind = SegmentKind.Dialogue;
                    activeCharacter = profile.CharacterId;
                    if (match.Groups["bracket"].Success)
                    {
                        var label = match.Groups["bracket"].Value.ToLowerInvariant();
                        if (label == "narration" || label == "narrator" || label == "旁白") activeKind = SegmentKind.Narration;
                        else if (label == "translation" || label == "译文") activeKind = SegmentKind.Translation;
                        else if (match.Groups["bracketId"].Success) activeCharacter = match.Groups["bracketId"].Value.Trim();
                    }
                    else if (match.Groups["id"].Success) activeCharacter = match.Groups["id"].Value.Trim();
                    else
                    {
                        var label = token.ToLowerInvariant();
                        if (label == "旁白" || label == "narrator" || label == "narration") activeKind = SegmentKind.Narration;
                        else if (label == "译文" || label == "翻译" || label == "translation") activeKind = SegmentKind.Translation;
                        else if (label == "莱莎" || label == "ryza") activeCharacter = "ryza";
                        else if (label == "苏菲" || label == "ソフィー" || label == "sophie") activeCharacter = "sophie";
                    }
                    line = line.Substring(match.Length).Trim();
                    if (line.Length == 0) continue;
                }
                var kind = activeKind;
                var wrapped = Regex.Match(line, @"^\*(?!\*)(.+?)(?<!\*)\*$|^＿(.+?)＿$");
                if (wrapped.Success)
                {
                    line = wrapped.Groups[1].Success ? wrapped.Groups[1].Value : wrapped.Groups[2].Value;
                    kind = SegmentKind.Narration;
                }
                else if (Regex.IsMatch(line, @"^[（(].*[）)]$")) kind = SegmentKind.Narration;
                var character = kind == SegmentKind.Dialogue ? activeCharacter : "";
                if (kind == SegmentKind.Translation)
                    character = segments.LastOrDefault(s => s.Kind == SegmentKind.Dialogue)?.CharacterId ?? activeCharacter;
                var segment = new DialogueSegment { Index = segments.Count, Kind = kind, CharacterId = character };
                segment.Text = ExtractCues(line, segment).Trim();
                if (segment.Text.Length > 0)
                {
                    if (kind == SegmentKind.Translation && segments.Count > 0 && segments[segments.Count - 1].Kind == SegmentKind.Dialogue)
                        segments[segments.Count - 1].Translation = segment.Text;
                    segments.Add(segment);
                }
                if (wrapped.Success || kind == SegmentKind.Narration && Regex.IsMatch(line, @"^[（(].*[）)]$"))
                { activeKind = SegmentKind.Dialogue; activeCharacter = profile.CharacterId; }
            }
            return segments;
        }

        public static string VisibleText(IEnumerable<DialogueSegment> segments)
            => string.Join("\n", (segments ?? Enumerable.Empty<DialogueSegment>()).Where(s => s != null).Select(s => s.Text ?? ""));

        public static string ToSpeechMarkup(DialogueSegment segment)
        {
            if (segment == null || segment.Kind != SegmentKind.Dialogue) return "";
            var cues = segment.Cues.Where(c => c.Kind == "emotion" || c.Kind == "delivery").Select(c => "[" + c.Name + "]").Distinct();
            return string.Join("", cues) + segment.Text;
        }

        public static string FilterControlMarkup(string text, bool complete = true)
        {
            text = text ?? "";
            var output = new StringBuilder();
            var hidden = new List<string>();
            var cursor = 0;
            foreach (Match match in ControlTag.Matches(text))
            {
                if (hidden.Count == 0) output.Append(text, cursor, match.Index - cursor);
                var tag = match.Groups[2].Value.ToLowerInvariant();
                var closing = match.Groups[1].Value == "/";
                if (tag == "answer" && !closing && hidden.Count == 1)
                {
                    // Only an explicit answer boundary may recover a missing private closing tag.
                    var remaining = text.Substring(match.Index + match.Length);
                    if (!Regex.IsMatch(remaining, @"<\s*/\s*" + Regex.Escape(hidden[0]) + @"\s*>", RegexOptions.IgnoreCase)) hidden.Clear();
                }
                else if (tag != "answer" && tag != "code")
                {
                    if (closing)
                    {
                        var index = hidden.LastIndexOf(tag);
                        if (index >= 0) hidden.RemoveRange(index, hidden.Count - index);
                    }
                    else if (!match.Value.TrimEnd().EndsWith("/>", StringComparison.Ordinal)) hidden.Add(tag);
                }
                cursor = match.Index + match.Length;
            }
            if (hidden.Count == 0) output.Append(text, cursor, text.Length - cursor);
            var visible = output.ToString();
            visible = Regex.Replace(visible, @"<\|[^|\r\n]*\|>", "");
            visible = Regex.Replace(visible, @"<\|[^>\r\n]*$", "");
            var opening = visible.LastIndexOf('<');
            if (opening >= 0)
            {
                var candidate = visible.Substring(opening);
                var partial = Regex.Match(candidate, @"^<\s*/?\s*([a-z_]*)(?:\s[^<>]*)?$", RegexOptions.IgnoreCase);
                if (partial.Success && ControlNames.Any(name => name.StartsWith(partial.Groups[1].Value, StringComparison.OrdinalIgnoreCase)))
                    visible = visible.Substring(0, opening > 0 && visible[opening - 1] == '\\' ? opening - 1 : opening);
            }
            return visible;
        }

        public static bool HasControlOrSpeakerMarkup(string text, RoleplayProfile profile)
            => FilterControlMarkup(text) != text || CueTag.IsMatch(text ?? "") || SpeakerPattern(profile ?? new RoleplayProfile()).IsMatch(text ?? "");

        private static string ExtractCues(string value, DialogueSegment segment)
        {
            return CueTag.Replace(value, match => {
                var name = Regex.Replace(match.Groups[1].Value.Trim(), @"\s+", " ").ToLowerInvariant();
                string kind = null;
                var strength = 1f;
                if (name.StartsWith("slightly ", StringComparison.Ordinal)) { strength = .5f; name = name.Substring(9); }
                else if (name.StartsWith("very ", StringComparison.Ordinal) && Emotions.Contains(name.Substring(5))) { strength = 1.4f; name = name.Substring(5); }
                else if (name.StartsWith("extremely ", StringComparison.Ordinal) && Emotions.Contains(name.Substring(10))) { strength = 1.8f; name = name.Substring(10); }
                if (Emotions.Contains(name) || name == "warm and happy") kind = "emotion";
                else if (Deliveries.Contains(name)) kind = "delivery";
                else
                {
                    var app = Regex.Match(name, @"^(face|action|posture|emotion|delivery)\s*:\s*(.+)$");
                    if (!app.Success) return match.Value;
                    kind = app.Groups[1].Value;
                    name = app.Groups[2].Value.Trim();
                    var valid = kind == "face" ? Faces.Contains(name) : kind == "action" ? Actions.Contains(name) : kind == "posture" ? Postures.Contains(name) : kind == "emotion" ? Emotions.Contains(name) : Deliveries.Contains(name);
                    if (!valid) return "";
                }
                if (segment.Kind == SegmentKind.Dialogue)
                    segment.Cues.Add(new PerformanceCue { Kind = kind, Name = name, Intensity = strength, CharacterId = segment.CharacterId });
                return "";
            });
        }

        private static Regex SpeakerPattern(RoleplayProfile profile)
        {
            var labels = new List<string> { "旁白", "narrator", "narration", "译文", "翻译", "translation", "莱莎", "ryza", "苏菲", "ソフィー", "sophie" };
            if (!string.IsNullOrWhiteSpace(profile.DisplayName)) labels.Add(profile.DisplayName);
            if (!string.IsNullOrWhiteSpace(profile.CharacterId)) labels.Add(profile.CharacterId);
            var names = string.Join("|", labels.Distinct().OrderByDescending(x => x.Length).Select(Regex.Escape));
            return new Regex(@"(?:\[\s*(?<bracket>narration|narrator|旁白|translation|译文|character|dialogue)(?:\s*:\s*(?<bracketId>[^\]\r\n]+))?\s*\]\s*[:：]?\s*|(?:角色|character)\s*\[\s*(?<id>[^\]\r\n]+?)\s*\]\s*[:：]\s*|(?:\*\*|__)?(?:" + names + @")(?:\*\*|__)?\s*[:：]\s*(?:\*\*|__)?)", RegexOptions.IgnoreCase);
        }

        private static IEnumerable<string> ExpandLines(string text, Regex prefix)
        {
            foreach (var line in text.Replace("\r\n", "\n").Replace('\r', '\n').Split('\n'))
            {
                var start = 0;
                foreach (Match match in prefix.Matches(line))
                {
                    if (match.Index == 0 || IsQuoted(line, match.Index)) continue;
                    if (line.Substring(start, match.Index - start).Trim().Length == 0) continue;
                    yield return line.Substring(start, match.Index - start);
                    start = match.Index;
                }
                yield return line.Substring(start);
            }
        }

        private static bool IsQuoted(string line, int end)
        {
            var depth = 0;
            var asciiQuote = false;
            for (var index = 0; index < end; index++)
            {
                var c = line[index];
                if (c == '"' && (index == 0 || line[index - 1] != '\\')) asciiQuote = !asciiQuote;
                if (c == '「' || c == '『' || c == '“') depth++;
                if (c == '」' || c == '』' || c == '”') depth = Math.Max(0, depth - 1);
            }
            return asciiQuote || depth > 0;
        }

        private static string HideIncompleteSuffix(string text, RoleplayProfile profile)
        {
            var bracket = text.LastIndexOf('[');
            if (bracket >= 0 && text.IndexOf(']', bracket) < 0)
            {
                var tail = text.Substring(bracket + 1).Trim().ToLowerInvariant();
                var known = new[] { "narration", "narrator", "character", "dialogue", "translation", "face:", "action:", "posture:", "emotion:", "delivery:" }.Concat(Emotions).Concat(Deliveries);
                if (tail.Length == 0 || known.Any(name => name.StartsWith(tail, StringComparison.Ordinal) || tail.StartsWith(name, StringComparison.Ordinal))) text = text.Substring(0, bracket);
            }
            var lineStart = text.LastIndexOf('\n') + 1;
            var line = text.Substring(lineStart).Trim();
            if (Regex.IsMatch(line, @"^(?:角色|character)\s*\[[^\]\r\n]*$", RegexOptions.IgnoreCase))
                return text.Substring(0, lineStart);
            var labels = new[] { "旁白", "译文", "translation", "narrator", "narration", "角色[", "character[", profile.DisplayName ?? "", profile.CharacterId ?? "" };
            if (line.Length > 0 && labels.Any(name => name.StartsWith(line, StringComparison.OrdinalIgnoreCase))) text = text.Substring(0, lineStart);
            return text;
        }

        private static HashSet<string> Words(string value) => new HashSet<string>(value.Split(' '), StringComparer.OrdinalIgnoreCase);
    }
}
