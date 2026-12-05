using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public sealed class MemoryCredentialStore : ICredentialStore
    {
        readonly Dictionary<string,string> values = new Dictionary<string,string>();
        public Task<string> ReadAsync(string id, CancellationToken ct = default) { ct.ThrowIfCancellationRequested(); lock(values) return Task.FromResult(values.TryGetValue(id ?? "", out var value) ? value : ""); }
        public Task WriteAsync(string id,string value,CancellationToken ct = default) { ct.ThrowIfCancellationRequested(); lock(values) values[id] = value; return Task.CompletedTask; }
        public Task DeleteAsync(string id,CancellationToken ct = default) { ct.ThrowIfCancellationRequested(); lock(values) values.Remove(id); return Task.CompletedTask; }
    }
    [Serializable] public sealed class ChatConfiguration
    {
        public int SchemaVersion = 1;
        public string ActiveProfileId = "default";
        public List<LlmProfile> Models = new List<LlmProfile> { new LlmProfile() };
        public TtsProfile Speech = new TtsProfile();
        public bool AutoSpeak;
        public RemoteMemoryConfiguration RemoteMemory = new RemoteMemoryConfiguration();
        public string RetrievalMode = "lexical";
        public LlmProfile EmbeddingModel;
        public int EmbeddingDimensions = 512;
        [Newtonsoft.Json.JsonIgnore] public LlmProfile ActiveModel => Models.FirstOrDefault(p => p.Id == ActiveProfileId) ?? Models.First();
    }
    public sealed class ChatConfigurationStore
    {
        readonly AtomicJsonStore store;
        public ChatConfigurationStore(string root) { store = new AtomicJsonStore(root); }
        public async Task<ChatConfiguration> LoadAsync(CancellationToken ct = default) => await store.ReadAsync<ChatConfiguration>("configuration", Valid, ct).ConfigureAwait(false) ?? new ChatConfiguration();
        public Task SaveAsync(ChatConfiguration config, CancellationToken ct = default)
        { if (!Valid(config)) throw new FormatException("Invalid chat configuration."); return store.WriteAsync("configuration", config, ct); }
        public static void Validate(ChatConfiguration config) { if(!Valid(config)) throw new FormatException("Invalid chat configuration."); }
        static bool Valid(ChatConfiguration c)
        {
            try { MemoryApiClient.ValidateConfiguration(c?.RemoteMemory); } catch(ArgumentException) { return false; }
            if (c?.SchemaVersion != 1 || c.Models == null || c.Models.Count < 1 || c.Models.Count > 20 || c.Models.Any(p => p == null || string.IsNullOrWhiteSpace(p.Id)) || c.Models.Select(p => p.Id).Distinct().Count() != c.Models.Count || !c.Models.Any(p => p.Id == c.ActiveProfileId)) return false;
            if(!new[] { "lexical", "local", "remote" }.Contains(c.RetrievalMode) || c.EmbeddingDimensions < 1 || c.EmbeddingDimensions > 8192 || c.RetrievalMode == "remote" && c.EmbeddingModel == null) return false;
            foreach (var p in c.Models.Concat(c.EmbeddingModel == null ? Enumerable.Empty<LlmProfile>() : new[] { c.EmbeddingModel }))
            {
                if (!Uri.TryCreate(p.BaseUrl, UriKind.Absolute, out var uri) || uri.Scheme != "https" && uri.Scheme != "http" || uri.UserInfo.Length > 0 || uri.Query.Length > 0 || uri.Fragment.Length > 0) return false;
                var original = ChatJson.Serialize(p.ExtraParameters); var copy = p.ExtraParameters?.DeepClone(); ConversationRepository.ScrubSecrets(copy);
                if (ChatJson.Serialize(copy) != original) return false;
            }
            return c.Speech != null && Uri.TryCreate(c.Speech.BaseUrl,UriKind.Absolute,out var speechUri) && (speechUri.Scheme == "https" || speechUri.Scheme == "http") && speechUri.UserInfo.Length == 0 && speechUri.Query.Length == 0 && speechUri.Fragment.Length == 0;
        }
    }
    public sealed class BoundedChatDiagnostics : IChatDiagnostics
    {
        readonly Queue<DiagnosticEntry> entries = new Queue<DiagnosticEntry>();
        readonly HashSet<string> secrets = new HashSet<string>();
        public int Capacity { get; }
        public BoundedChatDiagnostics(int capacity = 250) { Capacity = Math.Max(1, Math.Min(2000, capacity)); }
        public void RegisterSecret(string value) { if (!string.IsNullOrEmpty(value)) lock(entries) secrets.Add(value); }
        public void Record(DiagnosticEntry entry)
        {
            if (entry == null) return;
            lock(entries)
            {
                var safe = ChatJson.Clone(entry); safe.Operation = Redact(safe.Operation); safe.Code = Redact(safe.Code);
                safe.Properties = safe.Properties.Where(p => new[] { "provider", "model", "mode", "status", "attempt", "count" }.Contains(p.Key)).ToDictionary(p => p.Key, p => Redact(p.Value));
                entries.Enqueue(safe); while(entries.Count > Capacity) entries.Dequeue();
            }
        }
        string Redact(string text) { text = text ?? ""; foreach(var value in secrets) text = text.Replace(value,"[redacted]"); return text.Length > 240 ? text.Substring(0,240) : text; }
        public List<DiagnosticEntry> Snapshot() { lock(entries) return ChatJson.Clone(entries.ToList()); }
    }
    public sealed class ChatAttachmentStore
    {
        public const int MaximumBytes = 32 * 1024 * 1024;
        readonly string root;
        public ChatAttachmentStore(string rootDirectory) { root = Path.GetFullPath(Path.Combine(rootDirectory,"attachments")); Directory.CreateDirectory(root); }
        string PathFor(string key)
        { if (key == null || !System.Text.RegularExpressions.Regex.IsMatch(key,@"^[a-f0-9]{64}$")) throw new ArgumentException("Invalid attachment key."); return Path.Combine(root,key); }
        public async Task<ChatAttachment> AddAsync(string name,string mime,byte[] data,CancellationToken ct = default)
        {
            if (data == null || data.Length == 0 || data.Length > MaximumBytes) throw new ArgumentException("Attachment must contain 1 byte to 32 MiB.");
            string key; using(var sha = SHA256.Create()) key = BitConverter.ToString(sha.ComputeHash(data)).Replace("-","").ToLowerInvariant();
            var path = PathFor(key);
            if (!File.Exists(path))
            {
                var temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
                try
                {
                    using(var file = new FileStream(temporary,FileMode.CreateNew,FileAccess.Write,FileShare.None)) { await file.WriteAsync(data,0,data.Length,ct).ConfigureAwait(false); file.Flush(true); }
                    ct.ThrowIfCancellationRequested();
                    try { File.Move(temporary,path); } catch(IOException) { if (!File.Exists(path)) throw; }
                }
                finally { if(File.Exists(temporary)) File.Delete(temporary); }
            }
            return new ChatAttachment { Name = Path.GetFileName(name ?? "附件"), MimeType = mime ?? "application/octet-stream", Size = data.Length, StorageKey = key };
        }
        public byte[] Read(ChatAttachment attachment)
        {
            var path = PathFor(attachment.StorageKey); if(!File.Exists(path)) return null;
            var length = new FileInfo(path).Length; if(length > MaximumBytes || length != attachment.Size) throw new InvalidDataException("Attachment length mismatch.");
            var bytes = File.ReadAllBytes(path); string hash; using(var sha = SHA256.Create()) hash = BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-","").ToLowerInvariant();
            if(hash != attachment.StorageKey) throw new InvalidDataException("Attachment integrity mismatch."); return bytes;
        }
        public void Hydrate(IEnumerable<ChatMessage> messages)
        {
            long total = 0;
            foreach(var a in messages.SelectMany(m => m.Attachments ?? new List<ChatAttachment>()))
            {
                if(!string.IsNullOrEmpty(a.GeneratedImageTaskId) || string.IsNullOrEmpty(a.StorageKey)) continue;
                total += a.Size; if(total > 64L * 1024 * 1024) throw new InvalidDataException("Context attachments exceed 64 MiB.");
                a.Data = Read(a);
            }
        }
    }
    internal static class ChatCancellation
    {
        // Also releases the coordinator if an application adapter ignores cancellation.
        public static async Task<T> WaitAsync<T>(Task<T> task, CancellationToken ct)
        {
            if (!ct.CanBeCanceled) return await task.ConfigureAwait(false);
            var cancelled = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            using(ct.Register(() => cancelled.TrySetResult(true)))
            {
                if(await Task.WhenAny(task,cancelled.Task).ConfigureAwait(false) != task)
                { _ = task.ContinueWith(t => { var ignored = t.Exception; }, TaskContinuationOptions.OnlyOnFaulted); throw new OperationCanceledException(ct); }
                ct.ThrowIfCancellationRequested(); return await task.ConfigureAwait(false);
            }
        }
    }
}
