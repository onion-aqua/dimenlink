using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class AtomicJsonStore
    {
        private readonly string root;
        private static readonly ConcurrentDictionary<string, SemaphoreSlim> Gates = new ConcurrentDictionary<string, SemaphoreSlim>(StringComparer.OrdinalIgnoreCase);
        public AtomicJsonStore(string rootDirectory) { root = Path.GetFullPath(rootDirectory); Directory.CreateDirectory(root); }
        public string PathFor(string key)
        {
            if (string.IsNullOrWhiteSpace(key) || key.Length > 200 || !Regex.IsMatch(key, @"^[a-zA-Z0-9_/.-]+$") || key.Split('/').Any(p => p == ".." || p == ".") || Path.IsPathRooted(key)) throw new ArgumentException("Invalid storage key.");
            var path = Path.GetFullPath(Path.Combine(root, key.Replace('/', Path.DirectorySeparatorChar) + ".json"));
            if (!path.StartsWith(root.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) throw new ArgumentException("Storage path escaped root.");
            return path;
        }
        public async Task WriteAsync<T>(string key, T value, CancellationToken ct = default)
        {
            var path = PathFor(key); var gate = Gates.GetOrAdd(path, _ => new SemaphoreSlim(1, 1));
            var json = ChatJson.Serialize(value, true);
            await gate.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                ct.ThrowIfCancellationRequested(); Directory.CreateDirectory(Path.GetDirectoryName(path));
                var temporary = path + ".tmp";
                using (var file = new FileStream(temporary, FileMode.Create, FileAccess.Write, FileShare.None))
                {
                    var bytes = Encoding.UTF8.GetBytes(json); await file.WriteAsync(bytes, 0, bytes.Length, ct).ConfigureAwait(false); file.Flush(true);
                }
                ct.ThrowIfCancellationRequested();
                if (File.Exists(path)) File.Replace(temporary, path, path + ".bak", true); else File.Move(temporary, path);
            }
            finally { gate.Release(); }
        }
        public async Task<T> ReadAsync<T>(string key, Func<T, bool> validate = null, CancellationToken ct = default)
        {
            var path = PathFor(key); var gate = Gates.GetOrAdd(path, _ => new SemaphoreSlim(1, 1));
            await gate.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                if (!File.Exists(path) && !File.Exists(path + ".bak")) return default;
                Exception error = null;
                foreach (var candidate in new[] { path, path + ".bak" })
                {
                    if (!File.Exists(candidate)) continue;
                    try
                    {
                        ct.ThrowIfCancellationRequested();
                        if (new FileInfo(candidate).Length > 64 * 1024 * 1024) throw new FormatException("Save exceeds 64 MB.");
                        var value = ChatJson.Deserialize<T>(File.ReadAllText(candidate, Encoding.UTF8));
                        if (value == null || (validate != null && !validate(value))) throw new FormatException("Saved data failed validation.");
                        return value;
                    }
                    catch (Exception exception) when (exception is Newtonsoft.Json.JsonException || exception is FormatException || exception is InvalidDataException || exception is ArgumentException) { error = exception; }
                }
                throw new InvalidDataException("Primary and backup are invalid; originals were preserved.", error);
            }
            finally { gate.Release(); }
        }
        public async Task DeleteAsync(string key, CancellationToken ct = default)
        {
            var path = PathFor(key); var gate = Gates.GetOrAdd(path, _ => new SemaphoreSlim(1, 1)); await gate.WaitAsync(ct).ConfigureAwait(false);
            try { foreach (var suffix in new[] { "", ".bak", ".tmp" }) if (File.Exists(path + suffix)) File.Delete(path + suffix); }
            finally { gate.Release(); }
        }
    }
    public sealed class ConversationRepository
    {
        public const int SaveSlotCount = 6;
        private readonly AtomicJsonStore store;
        public ConversationRepository(string rootDirectory) { store = new AtomicJsonStore(rootDirectory); }
        internal static string CharacterKey(string id)
        {
            if (string.IsNullOrWhiteSpace(id) || id.Length > 100 || !Regex.IsMatch(id, @"^[a-zA-Z0-9_-]+$")) throw new ArgumentException("Invalid character ID.");
            return "characters/" + id;
        }
        public async Task<ConversationState> LoadAsync(string characterId, CancellationToken ct = default)
        {
            return await store.ReadAsync<ConversationState>(CharacterKey(characterId) + "/current", s => Valid(s, characterId), ct).ConfigureAwait(false) ?? new ConversationState { CharacterId = characterId };
        }
        public Task SaveAsync(ConversationState state, CancellationToken ct = default)
        {
            ConversationState snapshot; lock (state.Sync) { Validate(state, state.CharacterId); snapshot = ChatJson.Clone(state); }
            return store.WriteAsync(CharacterKey(snapshot.CharacterId) + "/current", snapshot, ct);
        }
        public Task SaveProfileAsync(RoleplayProfile profile, CancellationToken ct = default)
        { ValidateProfile(profile, profile?.CharacterId); return store.WriteAsync(CharacterKey(profile.CharacterId) + "/profile", profile, ct); }
        public async Task<RoleplayProfile> LoadProfileAsync(string characterId, CancellationToken ct = default) => await store.ReadAsync<RoleplayProfile>(CharacterKey(characterId) + "/profile", p => { try { ValidateProfile(p, characterId); return true; } catch (FormatException) { return false; } }, ct).ConfigureAwait(false) ?? new RoleplayProfile { CharacterId = characterId };
        public static void ValidateProfile(RoleplayProfile profile, string owner)
        {
            if (profile == null || string.IsNullOrWhiteSpace(owner) || profile.CharacterId != owner || profile.Languages == null || profile.Settings == null || profile.Personality == null) throw new FormatException("Invalid roleplay profile.");
            foreach (var slots in new[] { profile.Settings.User, profile.Settings.Character, profile.Settings.World })
                if (slots == null || slots.Active < 0 || slots.Active >= 5 || slots.Entries == null || slots.Entries.Count != 5 || slots.Entries.Any(e => e == null || e.Count > 64 || e.Any(p => p.Key == null || p.Key.Length > 160 || p.Value == null || p.Value.Length > 32000))) throw new FormatException("Invalid five-slot settings bank.");
            var persona = profile.Personality;
            if (persona.SchemaVersion != 1 || !string.IsNullOrEmpty(persona.CharacterId) && persona.CharacterId != owner || persona.BaseAxes == null || persona.Traits == null || persona.Tuning == null || persona.Expression == null || persona.Rules == null || persona.Motives == null || persona.BaseAxes.Any(p => p.Value < -100 || p.Value > 100) || persona.Traits.Any(p => p.Value < 0 || p.Value > 100) || persona.Tuning.Any(p => p.Value < 0 || p.Value > 100) || persona.Rules.Count > 48 || persona.Motives.Count > 12 || persona.Rules.Any(r => r == null || r.Keywords == null || r.Situations == null || r.MinimumCloseness < 0 || r.MaximumCloseness > 100 || r.MinimumCloseness > r.MaximumCloseness)) throw new FormatException("Invalid personality profile.");
        }
        public Task SaveSlotAsync(ConversationState state, int index, string name, CancellationToken ct = default)
        {
            Slot(index); ConversationState snapshot; lock (state.Sync) { Validate(state, state.CharacterId); snapshot = ChatJson.Clone(state); }
            return store.WriteAsync(CharacterKey(snapshot.CharacterId) + "/slot_" + index, new ConversationSaveSlot { Index = index, Name = MemoryTimeline.Bound(name ?? "", 60), Snapshot = snapshot }, ct);
        }
        public async Task<ConversationState> LoadSlotAsync(string characterId, int index, CancellationToken ct = default)
        {
            var slot = await ReadSlotAsync(characterId, index, ct).ConfigureAwait(false);
            if (slot == null) throw new InvalidOperationException("Save slot is empty.");
            var state = ChatJson.Clone(slot.Snapshot); state.DataRevision++; return state;
        }
        public Task<ConversationSaveSlot> ReadSlotAsync(string characterId, int index, CancellationToken ct = default)
        {
            Slot(index); return store.ReadAsync<ConversationSaveSlot>(CharacterKey(characterId) + "/slot_" + index, s => s.Format == "campus-chat-save" && s.Version == 1 && s.Index == index && Valid(s.Snapshot, characterId), ct);
        }
        public Task DeleteSlotAsync(string characterId, int index, CancellationToken ct = default) { Slot(index); return store.DeleteAsync(CharacterKey(characterId) + "/slot_" + index, ct); }
        public async Task<List<ConversationSaveSlot>> ListSlotsAsync(string characterId, CancellationToken ct = default)
        { var list = new List<ConversationSaveSlot>(); for (var i = 0; i < SaveSlotCount; i++) list.Add(await ReadSlotAsync(characterId, i, ct).ConfigureAwait(false)); return list; }
        private static void Slot(int index) { if (index < 0 || index >= SaveSlotCount) throw new ArgumentOutOfRangeException(nameof(index)); }
        public string Export(ConversationState state, bool includeHistory = true)
        {
            var copy = ChatJson.Clone(state); Validate(copy, state.CharacterId);
            if (!includeHistory)
            {
                copy.Messages.Clear(); copy.Archive.Clear(); copy.WithdrawnMessageIds.Clear(); copy.RecentCheckpoints.Clear(); copy.LastRecentMemoryMessageId = null;
                copy.State.Remove("npcChats"); copy.State.Remove("callRecords"); copy.State.Remove("conversationHistory");
            }
            var token = JObject.Parse(ChatJson.Serialize(new ConversationSaveSlot { Snapshot = copy })); ScrubSecrets(token); return token.ToString();
        }
        public ConversationState Import(string json, string expectedCharacterId)
        {
            if (json == null || json.Length > 64 * 1024 * 1024) throw new FormatException("Save is missing or too large.");
            var root = JObject.Parse(json); ScrubSecrets(root);
            ConversationState state;
            if ((string)root["format"] == "campus-chat-save")
            { if ((int?)root["version"] != 1 || !(root["snapshot"] is JObject)) throw new FormatException("Unsupported save envelope."); state = ChatJson.Deserialize<ConversationState>(root["snapshot"].ToString()); }
            else state = FlutterSaveAdapter.Import(root, expectedCharacterId);
            Validate(state, expectedCharacterId); state.DataRevision++; state.MemoryEditRevision++; return state;
        }
        public string ExportFlutter(ConversationState state, bool includeHistory = true) => FlutterSaveAdapter.Export(Import(Export(state, includeHistory), state.CharacterId)).ToString();
        public static void Validate(ConversationState state, string owner)
        {
            CharacterKey(owner);
            if (state == null || state.SchemaVersion != 1 || state.CharacterId != owner || string.IsNullOrWhiteSpace(state.SessionId) || state.Messages == null || state.Archive == null || state.Memory == null || state.State == null || state.RecentMemories == null || state.RecentCheckpoints == null || state.WithdrawnMessageIds == null) throw new FormatException("Invalid or mismatched conversation.");
            if (state.Messages.Count > 100000 || state.Messages.Any(m => m == null || string.IsNullOrEmpty(m.Id) || m.Text == null || m.Text.Length > 200000 || m.Attachments == null || m.ToolCalls == null || m.Segments == null || m.Role != "user" && m.Role != "assistant" && m.Role != "tool" && m.Role != "system") || state.Messages.Select(m => m.Id).Distinct().Count() != state.Messages.Count) throw new FormatException("Invalid messages.");
            if (state.ConsolidatedCount < 0 || state.ConsolidatedCount > state.RecentMemories.Count || state.Memory.Entries == null || state.Memory.Entries.Any(e => e == null || e.Sequence <= 0 || e.Summary == null || e.SourceMessageIds == null || e.Keywords == null)) throw new FormatException("Invalid memory.");
            if (state.Memory.Entries.Select(e => e.Sequence).Distinct().Count() != state.Memory.Entries.Count || state.Archive.Any(a => a == null || a.Sequence <= 0 || string.IsNullOrEmpty(a.MessageId) || a.UserText == null || a.AssistantText == null || state.WithdrawnMessageIds.Contains(a.MessageId)) || state.Archive.Select(a => a.MessageId).Distinct().Count() != state.Archive.Count || state.Archive.Select(a => a.Sequence).Distinct().Count() != state.Archive.Count) throw new FormatException("Invalid archive identity.");
        }
        private static bool Valid(ConversationState state, string owner) { try { Validate(state, owner); return true; } catch (FormatException) { return false; } }
        internal static void ScrubSecrets(JToken token)
        {
            if (token is JObject obj)
            {
                foreach (var property in obj.Properties().ToList())
                {
                    var key = Regex.Replace(property.Name.ToLowerInvariant(), "[^a-z]", "");
                    if (key.Contains("apikey") || key == "authorization" || key == "bearertoken" || key == "accesstoken" || key == "refreshtoken" || key == "password" || key == "secret" || key == "credentials") property.Remove(); else ScrubSecrets(property.Value);
                }
            }
            else if (token is JArray array) foreach (var child in array) ScrubSecrets(child);
        }
    }
    public sealed class ConversationCollectionStore
    {
        private readonly AtomicJsonStore store;
        private readonly SemaphoreSlim gate = new SemaphoreSlim(1, 1);
        public ConversationCollectionStore(string rootDirectory) { store = new AtomicJsonStore(rootDirectory); }
        public async Task<List<ConversationFavorite>> ListAsync(string characterId, CancellationToken ct = default) => await store.ReadAsync<List<ConversationFavorite>>(ConversationRepository.CharacterKey(characterId) + "/favorites", l => l.All(x => x != null && x.CharacterId == characterId), ct).ConfigureAwait(false) ?? new List<ConversationFavorite>();
        public async Task SaveAsync(ConversationFavorite favorite, CancellationToken ct = default)
        { await gate.WaitAsync(ct).ConfigureAwait(false); try { var entries = await ListAsync(favorite.CharacterId, ct).ConfigureAwait(false); entries.RemoveAll(e => e.Id == favorite.Id); entries.Add(ChatJson.Clone(favorite)); await store.WriteAsync(ConversationRepository.CharacterKey(favorite.CharacterId) + "/favorites", entries, ct).ConfigureAwait(false); } finally { gate.Release(); } }
        public async Task DeleteAsync(string characterId, string id, CancellationToken ct = default)
        { await gate.WaitAsync(ct).ConfigureAwait(false); try { var entries = await ListAsync(characterId, ct).ConfigureAwait(false); entries.RemoveAll(e => e.Id == id); await store.WriteAsync(ConversationRepository.CharacterKey(characterId) + "/favorites", entries, ct).ConfigureAwait(false); } finally { gate.Release(); } }
        public string Export(ConversationFavorite favorite) { var token = JObject.Parse(ChatJson.Serialize(favorite)); ConversationRepository.ScrubSecrets(token); return token.ToString(); }
    }
}
