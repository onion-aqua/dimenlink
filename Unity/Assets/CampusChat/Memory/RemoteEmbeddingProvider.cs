using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    /// <summary>Optional genuine remote embeddings. Disabled unless explicitly injected into retrieval.</summary>
    public sealed class RemoteEmbeddingProvider : IEmbeddingProvider
    {
        private readonly SharedHttpTransport transport;
        private readonly LlmProfile profile;
        private readonly ICredentialStore credentials;
        public string ModelId => profile.Model;
        public int Dimensions { get; }
        public RemoteEmbeddingProvider(SharedHttpTransport http, LlmProfile embeddingProfile, ICredentialStore credentialStore, int dimensions)
        {
            if (dimensions < 1 || dimensions > 32768) throw new ArgumentOutOfRangeException(nameof(dimensions));
            transport = http ?? throw new ArgumentNullException(nameof(http)); profile = ChatJson.Clone(embeddingProfile ?? throw new ArgumentNullException(nameof(embeddingProfile))); credentials = credentialStore; Dimensions = dimensions;
        }
        public async Task<IReadOnlyList<float[]>> EmbedAsync(IReadOnlyList<string> texts, CancellationToken ct)
        {
            if (texts == null || texts.Count == 0) return new List<float[]>();
            if (texts.Count > 64 || texts.Any(t => t == null || MemoryTimeline.Codepoints(t) > 4096)) throw new ArgumentException("Embedding input must be bounded chunks.");
            if (string.IsNullOrWhiteSpace(profile.Model)) throw new InvalidOperationException("Embedding model is not configured.");
            var url = profile.BaseUrl.TrimEnd('/');
            if (url.EndsWith("/chat/completions", StringComparison.OrdinalIgnoreCase)) url = url.Substring(0, url.Length - "/chat/completions".Length);
            if (!url.EndsWith("/embeddings", StringComparison.OrdinalIgnoreCase)) url += "/embeddings";
            if (!Uri.TryCreate(url, UriKind.Absolute, out var endpoint) || endpoint.Scheme != "https" && !(endpoint.Scheme == "http" && endpoint.IsLoopback)) throw new ArgumentException("Embedding endpoint requires HTTPS (or local loopback HTTP).");
            var secret = credentials == null ? "" : await credentials.ReadAsync(profile.SecretId, ct).ConfigureAwait(false);
            if (string.IsNullOrWhiteSpace(secret) && !profile.AllowUnauthenticated) throw new InvalidOperationException("Embedding credential is not configured.");
            using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct))
            using (var request = new HttpRequestMessage(HttpMethod.Post, endpoint))
            {
                deadline.CancelAfter(TimeSpan.FromSeconds(Math.Max(1, profile.TimeoutSeconds)));
                if (!string.IsNullOrEmpty(secret)) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", secret);
                request.Content = new StringContent(new JObject { ["model"] = profile.Model, ["input"] = new JArray(texts), ["encoding_format"] = "float" }.ToString(), Encoding.UTF8, "application/json");
                using (var response = await transport.SendAsync(request, deadline.Token).ConfigureAwait(false))
                {
                    if (!response.IsSuccessStatusCode) throw new ChatServiceException("embedding_http_error", "Embedding request failed.", (int)response.StatusCode, (int)response.StatusCode == 429 || (int)response.StatusCode >= 500);
                    if (response.Content.Headers.ContentLength > 16 * 1024 * 1024) throw new FormatException("Embedding response is too large.");
                    string json;
                    using (var input = await response.Content.ReadAsStreamAsync().ConfigureAwait(false))
                    using (var output = new MemoryStream())
                    {
                        var buffer = new byte[8192]; int read;
                        while ((read = await input.ReadAsync(buffer, 0, buffer.Length, deadline.Token).ConfigureAwait(false)) > 0)
                        { if (output.Length + read > 16 * 1024 * 1024) throw new FormatException("Embedding response is too large."); output.Write(buffer, 0, read); }
                        json = Encoding.UTF8.GetString(output.ToArray());
                    }
                    deadline.Token.ThrowIfCancellationRequested();
                    var data = JObject.Parse(json)["data"] as JArray;
                    if (data == null || data.Count != texts.Count) throw new FormatException("Embedding response count mismatch.");
                    var vectors = new float[texts.Count][];
                    foreach (var item in data)
                    {
                        if (!(item is JObject row) || row["index"]?.Type != JTokenType.Integer || !(row["embedding"] is JArray array)) throw new FormatException("Invalid embedding result.");
                        var index = (int)row["index"];
                        if (index < 0 || index >= vectors.Length || vectors[index] != null || array.Any(v => v.Type != JTokenType.Float && v.Type != JTokenType.Integer)) throw new FormatException("Invalid embedding index or numeric values.");
                        vectors[index] = array.Values<float>().ToArray();
                    }
                    HybridMemoryRetriever.ValidateVectors(vectors, texts.Count, Dimensions); return vectors;
                }
            }
        }
    }
}
