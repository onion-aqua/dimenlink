using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public static class MemoryTimeline
    {
        public static readonly HashSet<string> ProtectedCategories = new HashSet<string> { "promise", "confession", "deep_hurt", "relationship_turning_point", "major_life_event" };
        public static string CleanJson(string text) => Regex.Replace(Regex.Replace((text ?? "").Trim(), @"^```(?:json)?\s*", "", RegexOptions.IgnoreCase), @"\s*```$", "");
        public static MemoryDocument ParseExisting(string text)
        {
            if (string.IsNullOrWhiteSpace(text)) return new MemoryDocument();
            try
            {
                var obj = JObject.Parse(CleanJson(text));
                var array = obj["entries"] as JArray;
                if (array == null) throw new FormatException();
                var document = new MemoryDocument { LastSequence = (long?)(obj["lastSequence"] ?? obj["last_sequence"]) ?? 0 };
                foreach (var raw in array.OfType<JObject>())
                {
                    var entry = ParseEntry(raw, allowLegacy: true);
                    entry.Sequence = (long?)raw["sequence"] ?? document.LastSequence + 1;
                    if (entry.Sequence <= 0 || document.Entries.Any(e => e.Sequence == entry.Sequence)) throw new FormatException("Duplicate sequence.");
                    document.LastSequence = Math.Max(document.LastSequence, entry.Sequence);
                    document.Entries.Add(entry);
                }
                Rebuild(document);
                return document;
            }
            catch (Exception error) when (error is Newtonsoft.Json.JsonException || error is FormatException || error is InvalidCastException || error is ArgumentException)
            {
                // A legacy prose memory is evidence: retain it instead of silently dropping it.
                var legacy = new MemoryDocument { LastSequence = 1 };
                legacy.Entries.Add(new MemoryEntry { Sequence = 1, Category = "legacy", Importance = 5, Summary = text });
                Rebuild(legacy); return legacy;
            }
        }
        public static MemoryDocument Append(MemoryDocument previous, string candidate, IEnumerable<string> sourceMessageIds = null)
        {
            var raw = JObject.Parse(CleanJson(candidate));
            if (!(raw["entries"] is JArray entries) || entries.Count > 128) throw new FormatException("Expected a bounded entries array.");
            var result = ChatJson.Clone(previous ?? new MemoryDocument());
            var sourceIds = sourceMessageIds?.Where(s => !string.IsNullOrEmpty(s)).Distinct().ToList() ?? new List<string>();
            foreach (var item in entries)
            {
                if (!(item is JObject row)) throw new FormatException("Invalid memory entry.");
                var sequence = (long?)row["sequence"];
                var id = (string)row["id"];
                // Existing facts, including manually removed sequence tombstones, cannot be rewritten by the model.
                if ((sequence.HasValue && sequence.Value > 0 && sequence.Value <= result.LastSequence) || (!string.IsNullOrEmpty(id) && result.Entries.Any(e => e.Id == id))) continue;
                var next = ParseEntry(row);
                if (IsDuplicate(result.Entries, next)) continue;
                next.Sequence = ++result.LastSequence;
                next.SourceMessageIds = sourceIds.ToList();
                if (sourceIds.Count > 0) next.SourceMessageId = sourceIds.Last();
                next.Source = "consolidation";
                result.Entries.Add(next);
            }
            Rebuild(result); return result;
        }
        public static void Delete(ConversationState state, long sequence)
        {
            lock (state.Sync) { state.Memory.Entries.RemoveAll(e => e.Sequence == sequence); Rebuild(state.Memory); state.MemoryEditRevision++; }
        }
        public static void Edit(ConversationState state, long sequence, MemoryEntry replacement)
        {
            if (replacement == null) throw new ArgumentNullException(nameof(replacement));
            var normalized = ParseEntry(JObject.Parse(ChatJson.Serialize(replacement)));
            lock (state.Sync)
            {
                var index = state.Memory.Entries.FindIndex(e => e.Sequence == sequence);
                if (index < 0) throw new ArgumentException("Unknown memory sequence.");
                normalized.Sequence = sequence;
                normalized.Source = "manual";
                state.Memory.Entries[index] = normalized;
                Rebuild(state.Memory); state.MemoryEditRevision++;
            }
        }
        public static void Rebuild(MemoryDocument document)
        {
            document.Entries = document.Entries.OrderBy(e => e.Sequence).ToList();
            document.CurrentState = new Dictionary<string, MemoryState>();
            var latest = new Dictionary<string, MemoryEntry>();
            for (var i = 0; i < document.Entries.Count; i++)
            {
                var entry = document.Entries[i];
                document.LastSequence = Math.Max(document.LastSequence, entry.Sequence);
                entry.Id = "AM" + (i + 1).ToString("D4", CultureInfo.InvariantCulture);
                entry.Status = "active";
                if (entry.StateChange == null) continue;
                if (latest.TryGetValue(entry.StateChange.Domain, out var prior)) prior.Status = "superseded";
                latest[entry.StateChange.Domain] = entry;
                document.CurrentState[entry.StateChange.Domain] = new MemoryState { Value = entry.StateChange.To, Since = entry.Id };
            }
            document.UpdatedAt = DateTimeOffset.UtcNow.ToString("O");
        }
        public static List<MemoryEntry> Select(MemoryDocument document, string query, int limit = 12)
        {
            var tokens = HybridMemoryRetriever.Tokenize(query).Distinct().ToArray();
            return document.Entries.OrderByDescending(e => tokens.Sum(t => (e.Summary + " " + string.Join(" ", e.Keywords)).IndexOf(t, StringComparison.OrdinalIgnoreCase) >= 0 ? 3 : 0)
                + e.Importance * .55 + (ProtectedCategories.Contains(e.Category) ? 4 : 0) + (e.Status == "active" ? .35 : 0) + e.Sequence / 100000.0)
                .Take(limit).OrderBy(e => e.Sequence).Select(ChatJson.Clone).ToList();
        }
        private static MemoryEntry ParseEntry(JObject row, bool allowLegacy = false)
        {
            var summary = (string)row["summary"];
            var category = (string)row["category"] ?? "fact";
            if (string.IsNullOrWhiteSpace(summary) || (Codepoints(summary) > 400 && !(allowLegacy && category == "legacy"))) throw new FormatException("Memory summary is empty or too long.");
            var entry = new MemoryEntry { Summary = summary.Trim(), Category = Bound(category, 40), Date = (string)row["date"] ?? DateTime.Now.ToString("yyyy-MM-dd"), Importance = Math.Max(1, Math.Min(5, (int?)row["importance"] ?? 3)), Translation = Bound((string)row["translation"], 1200), Source = (string)row["source"], SourceMessageId = (string)(row["sourceMessageId"] ?? row["source_message_id"]), ObservedAt = (string)(row["observedAt"] ?? row["observed_at"]), Confidence = (double?)row["confidence"] };
            var transition = (row["stateChange"] ?? row["state_change"]) as JObject;
            if (transition != null)
            {
                var domain = (string)transition["domain"]; var from = (string)transition["from"] ?? ""; var to = (string)transition["to"];
                if (string.IsNullOrWhiteSpace(domain) || string.IsNullOrWhiteSpace(to) || Codepoints(domain) > 40 || Codepoints(from) > 60 || Codepoints(to) > 60) throw new FormatException("Invalid state change.");
                entry.StateChange = new StateChange { Domain = domain, From = from, To = to }; entry.Importance = 5;
            }
            entry.Keywords = ReadStrings(row["keywords"], 8, 30);
            entry.SourceMessageIds = ReadStrings(row["sourceMessageIds"], 128, 160);
            if (entry.Importance >= 4 || ProtectedCategories.Contains(category)) entry.KeyQuotes = ReadStrings(row["keyQuotes"] ?? row["key_quotes"], 2, 100);
            return entry;
        }
        private static List<string> ReadStrings(JToken value, int count, int length) => value is JArray a ? a.Where(t => t.Type == JTokenType.String).Select(t => Bound((string)t, length)).Where(t => !string.IsNullOrEmpty(t)).Take(count).ToList() : new List<string>();
        private static bool IsDuplicate(List<MemoryEntry> old, MemoryEntry candidate)
        {
            if (candidate.StateChange != null)
            {
                var latest = old.LastOrDefault(e => e.StateChange?.Domain == candidate.StateChange.Domain);
                if (latest != null && latest.StateChange.From == candidate.StateChange.From && latest.StateChange.To == candidate.StateChange.To) return true;
            }
            var right = Normalize(candidate.Summary);
            foreach (var entry in old.Where(e => e.Date == candidate.Date && e.StateChange == null && candidate.StateChange == null))
            {
                var left = Normalize(entry.Summary);
                if (left == right || (Math.Min(left.Length, right.Length) >= 8 && (left.Contains(right) || right.Contains(left)))) return true;
                var a = Bigrams(left); var b = Bigrams(right);
                if (a.Count + b.Count > 0 && 2.0 * a.Intersect(b).Count() / (a.Count + b.Count) >= .72) return true;
            }
            return false;
        }
        private static HashSet<string> Bigrams(string s) => new HashSet<string>(Enumerable.Range(0, Math.Max(0, s.Length - 1)).Select(i => s.Substring(i, 2)));
        private static string Normalize(string s) => Regex.Replace(s ?? "", @"[\s\p{P}\p{S}]", "").ToLowerInvariant();
        internal static int Codepoints(string text) { var n = 0; for (var i = 0; i < (text?.Length ?? 0); i++, n++) if (char.IsHighSurrogate(text[i]) && i + 1 < text.Length && char.IsLowSurrogate(text[i + 1])) i++; return n; }
        internal static string Bound(string text, int length)
        {
            if (text == null || text.Length <= length) return text;
            if (length > 0 && char.IsHighSurrogate(text[length - 1])) length--;
            return text.Substring(0, length);
        }
    }
}
