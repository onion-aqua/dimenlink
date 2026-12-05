using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public interface ILocalOnnxSession : IDisposable
    {
        float[][] Run(long[] inputIds, long[] attentionMask, int batchSize, int sequenceLength);
    }
    public interface ILocalOnnxSessionFactory { ILocalOnnxSession Create(string modelPath); }
    public static class LocalEmbeddingModelInstaller
    {
        public const string ModelId = "distiluse-multilingual-cased-v2-int8-mean-dense512-v1";
        public const string ModelSha256 = "b95155143f47c18ede95257def30b0097478d0b472a150bd7e247b2e276dfe8f";
        public const string VocabularySha256 = "fe0fda7c425b48c516fc8f160d594c8022a0808447475c1a7c6d6479763f310c";
        public static async Task InstallAsync(string sourceDirectory, string targetDirectory, CancellationToken ct = default)
        {
            await Task.Run(() => Validate(sourceDirectory, ct), ct).ConfigureAwait(false);
            Directory.CreateDirectory(targetDirectory);
            foreach (var name in new[] { "model.onnx", "vocab.txt", "LICENSE.txt", "manifest.json" })
            {
                var source = Path.GetFullPath(Path.Combine(sourceDirectory, name)); var target = Path.GetFullPath(Path.Combine(targetDirectory, name));
                if (!File.Exists(source) || string.Equals(source, target, StringComparison.OrdinalIgnoreCase)) continue;
                var temporary = target + "." + Guid.NewGuid().ToString("N") + ".tmp";
                try
                {
                    using (var input = File.OpenRead(source)) using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None)) { await input.CopyToAsync(output, 81920, ct).ConfigureAwait(false); output.Flush(true); }
                    ct.ThrowIfCancellationRequested();
                    if (name == "model.onnx") CheckHash(temporary, ModelSha256, ct); else if (name == "vocab.txt") CheckHash(temporary, VocabularySha256, ct);
                    if (File.Exists(target)) File.Replace(temporary, target, null); else File.Move(temporary, target);
                }
                finally { if (File.Exists(temporary)) File.Delete(temporary); }
            }
            await Task.Run(() => Validate(targetDirectory, ct), ct).ConfigureAwait(false);
        }
        public static void Validate(string directory, CancellationToken ct = default)
        { CheckHash(Path.Combine(directory, "model.onnx"), ModelSha256, ct); CheckHash(Path.Combine(directory, "vocab.txt"), VocabularySha256, ct); }
        private static void CheckHash(string path, string expected, CancellationToken ct)
        {
            using (var input = File.OpenRead(path)) using (var sha = SHA256.Create())
            {
                var buffer = new byte[81920]; int read;
                while ((read = input.Read(buffer, 0, buffer.Length)) > 0) { ct.ThrowIfCancellationRequested(); sha.TransformBlock(buffer, 0, read, null, 0); }
                sha.TransformFinalBlock(Array.Empty<byte>(), 0, 0);
                var actual = BitConverter.ToString(sha.Hash).Replace("-", "").ToLowerInvariant();
                if (actual != expected) throw new InvalidDataException("Local embedding file failed SHA256 validation: " + Path.GetFileName(path));
            }
        }
    }
    public sealed class LocalOnnxEmbeddingProvider : IEmbeddingProvider, IDisposable
    {
        private readonly string directory;
        private readonly ILocalOnnxSessionFactory factory;
        private readonly SemaphoreSlim gate = new SemaphoreSlim(1, 1);
        private ILocalOnnxSession session;
        private RagWordPieceTokenizer tokenizer;
        private readonly Dictionary<string, float[]> cache = new Dictionary<string, float[]>(StringComparer.Ordinal);
        private readonly Queue<string> cacheOrder = new Queue<string>();
        private volatile bool disposed;
        public string ModelId => LocalEmbeddingModelInstaller.ModelId;
        public int Dimensions => 512;
        public bool IsInitialized => session != null && !disposed;
        public LocalOnnxEmbeddingProvider(string modelDirectory, ILocalOnnxSessionFactory sessionFactory)
        { directory = Path.GetFullPath(modelDirectory); factory = sessionFactory ?? throw new ArgumentNullException(nameof(sessionFactory)); }
        public async Task InitializeAsync(CancellationToken ct = default)
        {
            await gate.WaitAsync(ct).ConfigureAwait(false);
            try { await Task.Run(() => Initialize(ct), ct).ConfigureAwait(false); }
            finally { gate.Release(); }
        }
        private void Initialize(CancellationToken ct)
        {
            if (disposed) throw new ObjectDisposedException(nameof(LocalOnnxEmbeddingProvider));
            if (session != null) return;
            LocalEmbeddingModelInstaller.Validate(directory, ct);
            var parsed = new RagWordPieceTokenizer(File.ReadAllText(Path.Combine(directory, "vocab.txt")));
            ct.ThrowIfCancellationRequested(); var created = factory.Create(Path.Combine(directory, "model.onnx"));
            if (ct.IsCancellationRequested || disposed) { created.Dispose(); ct.ThrowIfCancellationRequested(); throw new ObjectDisposedException(nameof(LocalOnnxEmbeddingProvider)); }
            tokenizer = parsed; session = created;
        }
        public async Task<IReadOnlyList<float[]>> EmbedAsync(IReadOnlyList<string> texts, CancellationToken ct)
        {
            if (texts == null || texts.Count == 0) return new List<float[]>();
            if (texts.Count > 64 || texts.Any(t => t == null || MemoryTimeline.Codepoints(t) > 4096)) throw new ArgumentException("Embed bounded chunks only.");
            await gate.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                return await Task.Run<IReadOnlyList<float[]>>(() =>
                {
                    Initialize(ct);
                    var missing = texts.Where(t => !cache.ContainsKey(t)).Distinct(StringComparer.Ordinal).ToList();
                    for (var start = 0; start < missing.Count; start += 4)
                    {
                        ct.ThrowIfCancellationRequested();
                        var batch = missing.Skip(start).Take(4).ToList(); var length = batch.Max(t => tokenizer.Encode(t).Ids.Length);
                        var encoded = batch.Select(t => tokenizer.Encode(t, padTo: length)).ToArray();
                        var output = session.Run(encoded.SelectMany(t => t.Ids).ToArray(), encoded.SelectMany(t => t.Mask).ToArray(), batch.Count, length);
                        ct.ThrowIfCancellationRequested(); HybridMemoryRetriever.ValidateVectors(output, batch.Count, Dimensions);
                        for (var rowIndex = 0; rowIndex < output.Length; rowIndex++)
                        {
                            var row = output[rowIndex]; var norm = Math.Sqrt(row.Sum(v => (double)v * v));
                            cache[batch[rowIndex]] = row.Select(v => (float)(v / norm)).ToArray(); cacheOrder.Enqueue(batch[rowIndex]);
                        }
                    }
                    var vectors = texts.Select(t => (float[])cache[t].Clone()).ToList();
                    while (cacheOrder.Count > 4096) cache.Remove(cacheOrder.Dequeue());
                    return vectors;
                }, ct).ConfigureAwait(false);
            }
            finally { gate.Release(); }
        }
        public void Dispose()
        {
            disposed = true;
            // A native run owns the gate until it really returns, including after caller cancellation.
            gate.Wait(); try { session?.Dispose(); session = null; tokenizer = null; cache.Clear(); cacheOrder.Clear(); } finally { gate.Release(); }
        }
    }
}
