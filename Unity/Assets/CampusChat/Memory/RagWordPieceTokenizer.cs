using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text;

namespace Campus.Chat
{
    public sealed class RagTokenizedText
    {
        public long[] Ids;
        public long[] Mask;
    }
    /// <summary>Cased BERT basic tokenizer + greedy WordPiece, including supplementary CJK scalars.</summary>
    public sealed class RagWordPieceTokenizer
    {
        private readonly Dictionary<string, int> vocabulary = new Dictionary<string, int>(StringComparer.Ordinal);
        public RagWordPieceTokenizer(string text)
        {
            var lines = text.Split('\n');
            for (var i = 0; i < lines.Length; i++) vocabulary[lines[i].TrimEnd('\r')] = i;
            foreach (var special in new[] { "[PAD]", "[UNK]", "[CLS]", "[SEP]" }) if (!vocabulary.ContainsKey(special)) throw new FormatException("Incomplete BERT vocabulary.");
        }
        private static bool Chinese(int c) => c >= 0x4e00 && c <= 0x9fff || c >= 0x3400 && c <= 0x4dbf || c >= 0x20000 && c <= 0x2a6df || c >= 0x2a700 && c <= 0x2b73f || c >= 0x2b740 && c <= 0x2b81f || c >= 0x2b820 && c <= 0x2ceaf || c >= 0xf900 && c <= 0xfaff || c >= 0x2f800 && c <= 0x2fa1f;
        private static List<string> Scalars(string text)
        { var result = new List<string>(); for (var i = 0; i < text.Length; i++) { var length = char.IsHighSurrogate(text[i]) && i + 1 < text.Length && char.IsLowSurrogate(text[i + 1]) ? 2 : 1; result.Add(text.Substring(i, length)); i += length - 1; } return result; }
        public List<int> Tokenize(string text)
        {
            var words = new List<string>(); var current = new StringBuilder();
            Action flush = () => { if (current.Length > 0) { words.Add(current.ToString()); current.Clear(); } };
            foreach (var scalar in Scalars(text ?? ""))
            {
                var rune = scalar.Length == 2 ? char.ConvertToUtf32(scalar, 0) : scalar[0];
                var category = CharUnicodeInfo.GetUnicodeCategory(scalar, 0);
                if (rune == 0 || rune == 0xfffd) continue;
                if (char.IsWhiteSpace(scalar, 0)) flush();
                else if (category == UnicodeCategory.Control || category == UnicodeCategory.Format || category == UnicodeCategory.Surrogate || category == UnicodeCategory.PrivateUse || category == UnicodeCategory.OtherNotAssigned) continue;
                else if (Chinese(rune) || rune >= 33 && rune <= 47 || rune >= 58 && rune <= 64 || rune >= 91 && rune <= 96 || rune >= 123 && rune <= 126 || category == UnicodeCategory.ConnectorPunctuation || category == UnicodeCategory.DashPunctuation || category == UnicodeCategory.OpenPunctuation || category == UnicodeCategory.ClosePunctuation || category == UnicodeCategory.InitialQuotePunctuation || category == UnicodeCategory.FinalQuotePunctuation || category == UnicodeCategory.OtherPunctuation)
                { flush(); words.Add(scalar); }
                else current.Append(scalar);
            }
            flush(); var ids = new List<int>();
            foreach (var word in words)
            {
                var chars = Scalars(word); if (chars.Count > 100) { ids.Add(vocabulary["[UNK]"]); continue; }
                var pieces = new List<int>(); var start = 0;
                while (start < chars.Count)
                {
                    var end = chars.Count; var found = false; var id = 0;
                    while (end > start)
                    { var piece = (start == 0 ? "" : "##") + string.Concat(chars.Skip(start).Take(end - start)); if (vocabulary.TryGetValue(piece, out id)) { found = true; break; } end--; }
                    if (!found) { pieces.Clear(); pieces.Add(vocabulary["[UNK]"]); break; }
                    pieces.Add(id); start = end;
                }
                ids.AddRange(pieces);
            }
            return ids;
        }
        public RagTokenizedText Encode(string text, int maximumTokens = 128, int? padTo = null)
        {
            if (maximumTokens < 2 || maximumTokens > 512 || padTo.HasValue && (padTo.Value < 2 || padTo.Value > maximumTokens)) throw new ArgumentOutOfRangeException(nameof(maximumTokens));
            var ids = new List<long> { vocabulary["[CLS]"] }; ids.AddRange(Tokenize(text).Take((padTo ?? maximumTokens) - 2).Select(id => (long)id)); ids.Add(vocabulary["[SEP]"]);
            var mask = Enumerable.Repeat(1L, ids.Count).ToList();
            while (padTo.HasValue && ids.Count < padTo.Value) { ids.Add(vocabulary["[PAD]"]); mask.Add(0); }
            return new RagTokenizedText { Ids = ids.ToArray(), Mask = mask.ToArray() };
        }
    }
}
