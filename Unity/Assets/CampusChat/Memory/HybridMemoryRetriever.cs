using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public sealed class HybridMemoryRetriever
    {
        private IEmbeddingProvider embeddings;
        private int embeddingRevision;
        private readonly SemaphoreSlim embeddingGate = new SemaphoreSlim(1, 1);
        public HybridMemoryRetriever(IEmbeddingProvider embeddingProvider = null) { embeddings = embeddingProvider; }
        public IEmbeddingProvider EmbeddingProvider { get => Volatile.Read(ref embeddings); set { Volatile.Write(ref embeddings, value); Interlocked.Increment(ref embeddingRevision); } }
        public async Task<MemorySearchResult> SearchAsync(ConversationState state, string query, CancellationToken ct = default)
        {
            List<MemorySearchHit> documents; long revision; string session;
            lock (state.Sync)
            {
                revision = state.DataRevision; session = state.SessionId;
                documents = state.Memory.Entries.Select(e => new MemorySearchHit { Id = e.Id, Text = e.Summary, Source = "memory", Sequence = e.Sequence }).ToList();
                documents.AddRange(state.Archive.Where(t => !state.WithdrawnMessageIds.Contains(t.MessageId)).Select(t => new MemorySearchHit { Id = t.MessageId, Text = "用户：" + t.UserText + "\n角色：" + t.AssistantText, Source = "history", Sequence = t.Sequence }));
            }
            var result = new MemorySearchResult();
            var embeddingProvider = EmbeddingProvider; var providerRevision = Volatile.Read(ref embeddingRevision);
            if (string.IsNullOrWhiteSpace(query) || documents.Count == 0) return result;
            var queryTokens = Tokenize(query).Distinct().ToList();
            var tokenized = documents.Select(d => Tokenize(d.Text).ToList()).ToList();
            var averageLength = Math.Max(1, tokenized.Average(t => t.Count));
            var lexical = new double[documents.Count];
            foreach (var token in queryTokens)
            {
                var frequency = tokenized.Count(row => row.Contains(token));
                var idf = Math.Log(1 + (documents.Count - frequency + .5) / (frequency + .5));
                for (var i = 0; i < documents.Count; i++)
                { var count = tokenized[i].Count(t => t == token); if (count > 0) lexical[i] += idf * (count * 2.2) / (count + 1.2 * (.25 + .75 * tokenized[i].Count / averageLength)); }
            }
            var maxLexical = lexical.Max();
            if (maxLexical > 0) for (var i = 0; i < lexical.Length; i++) lexical[i] /= maxLexical;
            var dense = new Dictionary<int, double>();
            if (embeddingProvider != null)
            {
                // Bounded candidate selection keeps a large archive searchable without a large inference burst.
                var candidates = Enumerable.Range(0, documents.Count).OrderByDescending(i => lexical[i]).ThenByDescending(i => documents[i].Sequence).Take(63).ToList();
                using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
                {
                    timeout.CancelAfter(TimeSpan.FromSeconds(3));
                    try
                    {
                        await embeddingGate.WaitAsync(timeout.Token).ConfigureAwait(false);
                        try
                        {
                            var texts = new List<string> { MemoryTimeline.Bound(query, 4096) };
                            texts.AddRange(candidates.Select(i => MemoryTimeline.Bound(documents[i].Text, 4096)));
                            var vectors = await embeddingProvider.EmbedAsync(texts, timeout.Token).ConfigureAwait(false);
                            ValidateVectors(vectors, texts.Count, embeddingProvider.Dimensions);
                            for (var j = 0; j < candidates.Count; j++) dense[candidates[j]] = Cosine(vectors[0], vectors[j + 1]);
                            result.Mode = "hybrid"; result.Detail = "关键词 + " + embeddingProvider.ModelId;
                        }
                        finally { embeddingGate.Release(); }
                    }
                    catch (OperationCanceledException) when (!ct.IsCancellationRequested) { result.Detail = "向量检索超时，使用本地关键词检索"; }
                    catch (Exception error) when (!(error is OperationCanceledException)) { result.Detail = "向量服务不可用，使用本地关键词检索 (" + error.GetType().Name + ")"; }
                }
            }
            ct.ThrowIfCancellationRequested();
            if (providerRevision != Volatile.Read(ref embeddingRevision)) { dense.Clear(); result.Mode = "lexical"; result.Detail = "向量配置已改变，使用本地关键词检索"; }
            lock (state.Sync) if (state.DataRevision != revision || state.SessionId != session) return new MemorySearchResult { Mode = "stale", Detail = "会话已改变，检索结果已丢弃" };
            var scored = new List<MemorySearchHit>();
            for (var i = 0; i < documents.Count; i++)
            {
                var hasDense = dense.TryGetValue(i, out var similarity);
                if (lexical[i] == 0 && (!hasDense || similarity < .35)) continue;
                documents[i].Score = hasDense ? lexical[i] * .58 + Math.Max(0, similarity) * .42 : lexical[i];
                if (documents[i].Text.IndexOf(query, StringComparison.OrdinalIgnoreCase) >= 0) documents[i].Score += .08;
                scored.Add(documents[i]);
            }
            var characters = 0;
            foreach (var hit in scored.OrderByDescending(h => h.Score).ThenByDescending(h => h.Sequence))
            {
                if (hit.Text.Length + characters > 2400) continue;
                result.Hits.Add(hit); characters += hit.Text.Length;
                if (result.Hits.Count == 6) break;
            }
            return result;
        }
        internal static void ValidateVectors(IReadOnlyList<float[]> vectors, int expectedCount, int dimensions)
        {
            if (vectors == null || vectors.Count != expectedCount || dimensions < 1) throw new FormatException("Embedding batch shape mismatch.");
            foreach (var vector in vectors)
                if (vector == null || vector.Length != dimensions || vector.Any(v => float.IsNaN(v) || float.IsInfinity(v)) || vector.Sum(v => (double)v * v) < 1e-18) throw new FormatException("Embedding vector is invalid.");
        }
        private static double Cosine(float[] a, float[] b)
        { double dot = 0, aa = 0, bb = 0; for (var i = 0; i < a.Length; i++) { dot += (double)a[i] * b[i]; aa += (double)a[i] * a[i]; bb += (double)b[i] * b[i]; } return dot / Math.Sqrt(aa * bb); }
        public static IEnumerable<string> Tokenize(string text)
        {
            var normalized = (text ?? "").ToLowerInvariant();
            foreach (Match match in Regex.Matches(normalized, @"[a-z0-9_]+|[\u3040-\u30ff\u3400-\u9fff]+"))
            {
                var value = match.Value;
                if (value[0] <= 127) { if (!Stopwords.Contains(value)) yield return value; }
                else { for (var i = 0; i < value.Length; i++) { if (!Stopwords.Contains(value[i].ToString())) yield return value[i].ToString(); if (i + 1 < value.Length) yield return value.Substring(i, 2); } }
            }
        }
        private static readonly HashSet<string> Stopwords = new HashSet<string> { "a", "an", "the", "to", "of", "is", "are", "and", "i", "you", "的", "了", "是", "在", "我", "你", "は", "の", "に" };
    }
}
