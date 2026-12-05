using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    /// <summary>One server turn, including its original user/assistant boundaries.</summary>
    public sealed class ChatTimelineTurn
    {
        public string Key = "";
        public string TurnId = "";
        public string UserText = "";
        public string AssistantText = "";
        public string Status = "";
        public string CreatedAt = "";
        public long Sequence;
        public bool IsStreaming;
    }

    /// <summary>
    /// Read-only window of the newest 50 turns for the currently bound character and branch. Construct and
    /// consume on the Unity main thread, like CampusChatRuntime's dispatched events. This
    /// class never connects a backend, submits a turn or changes persistence.
    /// </summary>
    public sealed class CampusChatTimeline : IDisposable
    {
        public const int MaximumTurns = 50;
        readonly CampusChatRuntime runtime;
        readonly Dictionary<string, RemoteMessage> messages = new Dictionary<string, RemoteMessage>(StringComparer.Ordinal);
        readonly Dictionary<string, ChatTimelineTurn> observedTurns = new Dictionary<string, ChatTimelineTurn>(StringComparer.Ordinal);
        readonly List<ChatTimelineTurn> turns = new List<ChatTimelineTurn>();
        readonly IReadOnlyList<ChatTimelineTurn> view;
        CancellationTokenSource scopeCancellation;
        MemoryApiClient api;
        string characterId, branchId;
        long generation, fetchedRevision = -1;
        bool disposed, initialLoaded, refreshPending;
        Task operation = Task.CompletedTask;

        public IReadOnlyList<ChatTimelineTurn> Turns => view;
        public event Action Changed;
        public bool IsLoading { get; private set; }
        // Older raw turns belong to server-side memory organization, not this home rail.
        public bool HasOlder => false;
        public string Error { get; private set; } = "";
        public RemoteHistoryWindow HistoryWindow { get; private set; }

        public CampusChatTimeline(CampusChatRuntime runtime)
        {
            this.runtime = runtime ?? throw new ArgumentNullException(nameof(runtime));
            view = turns.AsReadOnly();
            runtime.RemoteChanged += OnRemoteChanged;
            runtime.ChatChanged += OnChatChanged;
            SynchronizeScope();
            if (api != null) _ = RefreshAsync();
        }

        public Task RefreshAsync(bool force = false)
        {
            if (disposed) return Task.CompletedTask;
            SynchronizeScope();
            if (api == null) return Task.CompletedTask;
            long revision = runtime.ActiveBranch?.Revision ?? -1;
            if (!force && initialLoaded && fetchedRevision == revision) return operation;
            refreshPending = true;
            return StartOperation();
        }

        public Task LoadOlderAsync()
        {
            return Task.CompletedTask;
        }

        Task StartOperation()
        {
            if (IsLoading) return operation;
            IsLoading = true;
            Error = "";
            var version = generation;
            var source = scopeCancellation;
            var selectedApi = api;
            var selectedBranch = branchId;
            Changed?.Invoke();
            operation = FetchWindowAsync(version, selectedApi, selectedBranch, source.Token);
            return operation;
        }

        async Task FetchWindowAsync(long version, MemoryApiClient selectedApi, string selectedBranch, CancellationToken token)
        {
            try
            {
                while (IsCurrent(version, selectedApi, selectedBranch) && refreshPending)
                {
                    refreshPending = false;
                    long revision = runtime.ActiveBranch?.Revision ?? -1;
                    // The endpoint pages whole turns: limit=100 means 50 complete user/assistant
                    // pairs, not a 50-message slice that could split the oldest visible turn.
                    var result = await selectedApi.MessagesAsync(selectedBranch, null, token, MaximumTurns * 2);
                    if (!IsCurrent(version, selectedApi, selectedBranch)) return;
                    HistoryWindow = result.HistoryWindow;
                    messages.Clear();
                    foreach (var message in result.Items)
                    {
                        // The current endpoint scopes rows by URL and omits branch_id in its
                        // JSON. Reject an explicit mismatch, but do not discard those valid rows.
                        if (message == null || !string.IsNullOrEmpty(message.BranchId) && !string.Equals(message.BranchId, selectedBranch, StringComparison.Ordinal)) continue;
                        messages[MessageKey(message)] = message;
                    }
                    initialLoaded = true;
                    fetchedRevision = revision;
                    Error = "";
                    RetirePersistedObservations();
                    Rebuild();
                    Changed?.Invoke();
                }
            }
            catch (OperationCanceledException) { }
            catch (MemoryApiException error)
            {
                if (IsCurrent(version, selectedApi, selectedBranch)) Error = error.Message;
            }
            catch (Exception)
            {
                if (IsCurrent(version, selectedApi, selectedBranch)) Error = "暂时无法读取历史消息，请重试。";
            }
            finally
            {
                if (IsCurrent(version, selectedApi, selectedBranch))
                {
                    IsLoading = false;
                    refreshPending = false;
                    Changed?.Invoke();
                }
            }
        }

        void OnRemoteChanged()
        {
            if (disposed) return;
            SynchronizeScope();
            if (api == null) return;
            RestorePendingCursor();
            _ = RefreshAsync();
        }

        void OnChatChanged(ChatEvent evt)
        {
            if (disposed || evt == null) return;
            SynchronizeScope();
            if (api == null || string.IsNullOrEmpty(evt.TurnId) || !string.Equals(evt.CharacterId, characterId, StringComparison.Ordinal)) return;
            var cursor = runtime.RemoteChat?.Cursor;
            // Runtime dispatches on the main thread; this additional guard rejects an old
            // branch's delayed event even if both branches belong to the same character.
            if (cursor == null || cursor.BranchId != branchId || cursor.TurnId != evt.TurnId) return;
            var turn = Observe(cursor);
            if (evt.Segments != null) turn.AssistantText = string.Join("\n", evt.Segments.Where(s => s != null).Select(s => s.Text ?? ""));
            if (!string.IsNullOrEmpty(evt.Status)) turn.Status = NormalizeStatus(evt.Status);
            if (evt.Kind == "reconnecting") turn.Status = "reconnecting";
            turn.IsStreaming = evt.Kind != "finished" && IsActiveStatus(turn.Status);
            Rebuild();
            Changed?.Invoke();
            if (evt.Kind == "started" || evt.Kind == "finished") _ = RefreshAsync(true);
        }

        void RestorePendingCursor()
        {
            var cursor = runtime.RemoteChat?.Cursor;
            if (cursor == null || cursor.BranchId != branchId || string.IsNullOrEmpty(cursor.TurnId)) return;
            // Completed history comes from server messages; an unfinished, restored cursor
            // remains explicitly labelled, never promoted to a completed history message.
            if (RemoteChatController.IsTerminal(cursor.Status) && !observedTurns.ContainsKey(cursor.TurnId)) return;
            Observe(cursor);
            Rebuild();
            Changed?.Invoke();
        }

        ChatTimelineTurn Observe(RemoteTurnCursor cursor)
        {
            if (!observedTurns.TryGetValue(cursor.TurnId, out var turn))
            {
                // Only the runtime's current cursor needs an overlay. Previous terminal
                // turns are already represented by server messages in the bounded window.
                observedTurns.Clear();
                var persisted = messages.Values.FirstOrDefault(m => m.TurnId == cursor.TurnId);
                turn = new ChatTimelineTurn
                {
                    Key = cursor.TurnId,
                    TurnId = cursor.TurnId,
                    Sequence = persisted?.TurnSeq ?? (messages.Count == 0 ? 1 : messages.Values.Max(m => m.TurnSeq) + 1),
                    CreatedAt = persisted?.CreatedAt ?? ""
                };
                observedTurns.Add(cursor.TurnId, turn);
            }
            // Only actual submitted/cursor output text is shown; no placeholder is saved as content.
            if (!string.IsNullOrEmpty(cursor.SubmittedText)) turn.UserText = cursor.SubmittedText;
            if (!string.IsNullOrEmpty(cursor.DraftText)) turn.AssistantText = cursor.DraftText;
            turn.Status = NormalizeStatus(cursor.Status);
            turn.IsStreaming = IsActiveStatus(turn.Status);
            return turn;
        }

        void RetirePersistedObservations()
        {
            foreach (string id in observedTurns.Keys.ToArray())
            {
                var recorded = messages.Values.Where(m => m.TurnId == id).ToArray();
                if (recorded.Any(m => m.Deleted) || recorded.Any(m => m.Role == "assistant" && RemoteChatController.IsTerminal(NormalizeStatus(m.TurnStatus ?? m.Status))))
                    observedTurns.Remove(id);
            }
        }

        void Rebuild()
        {
            turns.Clear();
            foreach (var group in messages.Values.GroupBy(TurnKey).OrderBy(g => g.Min(m => m.TurnSeq)).ThenBy(g => g.Key, StringComparer.Ordinal))
            {
                var ordered = group.OrderBy(m => m.Ordinal).ThenBy(m => m.CreatedAt, StringComparer.Ordinal).ThenBy(m => m.Id, StringComparer.Ordinal).ToArray();
                var visible = ordered.Where(m => !m.Deleted && (m.Role == "user" || m.Role == "assistant")).ToArray();
                if (visible.Length == 0) continue;
                string status = ordered.Select(m => m.TurnStatus).FirstOrDefault(s => !string.IsNullOrEmpty(s))
                    ?? ordered.LastOrDefault(m => m.Role == "assistant")?.Status ?? ordered.Last().Status;
                var turn = new ChatTimelineTurn
                {
                    Key = group.Key,
                    TurnId = ordered.First().TurnId ?? "",
                    Sequence = ordered.Min(m => m.TurnSeq),
                    CreatedAt = ordered.Select(m => m.CreatedAt).FirstOrDefault(s => !string.IsNullOrEmpty(s)) ?? "",
                    UserText = string.Join("\n", visible.Where(m => m.Role == "user").Select(m => m.Content ?? "")),
                    AssistantText = string.Join("\n", visible.Where(m => m.Role == "assistant").Select(m => m.Content ?? "")),
                    Status = NormalizeStatus(status),
                    IsStreaming = IsActiveStatus(NormalizeStatus(status))
                };
                turns.Add(turn);
            }
            foreach (var observed in observedTurns.Values)
            {
                var persisted = turns.FirstOrDefault(t => t.TurnId == observed.TurnId);
                if (persisted == null)
                {
                    if (observed.IsStreaming) observed.Sequence = turns.Count == 0 ? 1 : turns.Max(t => t.Sequence) + 1;
                    turns.Add(observed);
                }
                else
                {
                    observed.Sequence = persisted.Sequence;
                    if (string.IsNullOrEmpty(persisted.UserText)) persisted.UserText = observed.UserText;
                    if (!string.IsNullOrEmpty(observed.AssistantText)) persisted.AssistantText = observed.AssistantText;
                    persisted.Status = observed.Status;
                    persisted.IsStreaming = observed.IsStreaming;
                }
            }
            turns.Sort((a, b) => a.Sequence != b.Sequence ? a.Sequence.CompareTo(b.Sequence) : string.CompareOrdinal(a.Key, b.Key));
            if (turns.Count > MaximumTurns) turns.RemoveRange(0, turns.Count - MaximumTurns);
            // Bound the backing dictionaries too, including while a 51st turn streams.
            var retained = new HashSet<string>(turns.Select(t => t.Key), StringComparer.Ordinal);
            foreach (string key in messages.Keys.Where(key => !retained.Contains(TurnKey(messages[key]))).ToArray()) messages.Remove(key);
            foreach (string key in observedTurns.Keys.Where(key => !retained.Contains(key)).ToArray()) observedTurns.Remove(key);
        }

        bool SynchronizeScope()
        {
            string nextCharacter = runtime.CurrentCharacter?.CharacterId;
            string nextBranch = runtime.IsConnected ? runtime.ActiveBranch?.Id : null;
            var nextApi = string.IsNullOrEmpty(nextBranch) || string.IsNullOrEmpty(nextCharacter) ? null : runtime.RemoteApi;
            if (nextApi == api && nextBranch == branchId && nextCharacter == characterId) return false;
            generation++;
            scopeCancellation?.Cancel();
            scopeCancellation?.Dispose();
            scopeCancellation = new CancellationTokenSource();
            api = nextApi;
            characterId = nextCharacter;
            branchId = nextBranch;
            messages.Clear(); observedTurns.Clear(); turns.Clear();
            Error = ""; HistoryWindow = null; fetchedRevision = -1;
            initialLoaded = refreshPending = IsLoading = false;
            operation = Task.CompletedTask;
            Changed?.Invoke();
            return true;
        }

        bool IsCurrent(long version, MemoryApiClient selectedApi, string selectedBranch) => !disposed && version == generation &&
            selectedApi == api && selectedApi == runtime.RemoteApi && selectedBranch == branchId &&
            selectedBranch == runtime.ActiveBranch?.Id && characterId == runtime.CurrentCharacter?.CharacterId && runtime.IsConnected;
        static string MessageKey(RemoteMessage message) => !string.IsNullOrEmpty(message.Id) ? message.Id :
            TurnKey(message) + ":" + message.Ordinal + ":" + message.Role;
        static string TurnKey(RemoteMessage message) => !string.IsNullOrEmpty(message.TurnId) ? message.TurnId :
            message.TurnSeq > 0 ? "sequence:" + message.TurnSeq : "message:" + message.Id;
        static string NormalizeStatus(string status) => status == "complete" ? "completed" : string.IsNullOrEmpty(status) ? "unknown" : status;
        static bool IsActiveStatus(string status) => status == "pending" || status == "queued" || status == "running" || status == "reconnecting";

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            generation++;
            runtime.RemoteChanged -= OnRemoteChanged;
            runtime.ChatChanged -= OnChatChanged;
            scopeCancellation?.Cancel(); scopeCancellation?.Dispose(); scopeCancellation = null;
            messages.Clear(); observedTurns.Clear(); turns.Clear(); HistoryWindow = null; IsLoading = false; Changed = null;
        }
    }
}
