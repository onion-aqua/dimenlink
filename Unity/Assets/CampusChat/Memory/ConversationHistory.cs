using System;
using System.Collections.Generic;
using System.Linq;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public static class ConversationHistory
    {
        public static void BeginTurn(ConversationState state, ChatMessage userMessage)
        {
            if (state == null || userMessage == null || !userMessage.IsUser) throw new ArgumentException("A user message is required.");
            lock (state.Sync)
            {
                if (state.Messages.Any(m => m.Id == userMessage.Id)) throw new ArgumentException("Duplicate message ID.");
                if (string.IsNullOrEmpty(userMessage.TurnId)) userMessage.TurnId = Guid.NewGuid().ToString("N");
                userMessage.TurnSnapshot = new JObject { ["version"] = 1, ["state"] = state.State.DeepClone() };
                state.Messages.Add(userMessage);
                state.DataRevision++;
            }
        }
        public static void CompleteTurn(ConversationState state, ChatMessage assistant)
        {
            if (assistant == null || assistant.Role != "assistant") throw new ArgumentException("An assistant message is required.");
            lock (state.Sync)
            {
                var user = state.Messages.LastOrDefault(m => m.IsUser && (string.IsNullOrEmpty(assistant.TurnId) || m.TurnId == assistant.TurnId));
                if (user == null) throw new InvalidOperationException("No source user turn.");
                assistant.TurnId = user.TurnId;
                var existing = state.Messages.FindIndex(m => m.Id == assistant.Id);
                if (existing >= 0) state.Messages[existing] = assistant; else state.Messages.Add(assistant);
                if (!assistant.IsFailure && !string.IsNullOrWhiteSpace(assistant.Text))
                {
                    if (state.WithdrawnMessageIds.Contains(assistant.Id)) throw new InvalidOperationException("Withdrawn response cannot be restored.");
                    var prior = state.Archive.FirstOrDefault(x => x.MessageId == assistant.Id);
                    if (prior == null) state.Archive.Add(new RagTurn { TurnId = user.TurnId, MessageId = assistant.Id, Sequence = state.Archive.Count == 0 ? 1 : state.Archive.Max(x => x.Sequence) + 1, RecordedAt = assistant.CreatedAt, UserText = user.Text, AssistantText = assistant.Text });
                    else { prior.UserText = user.Text; prior.AssistantText = assistant.Text; }
                }
                if (string.IsNullOrWhiteSpace(assistant.Text) && assistant.ToolCalls.Count == 0) state.Messages.Remove(assistant);
                if (state.Messages.Count > 60) state.Messages.RemoveRange(0, state.Messages.Count - 60);
            }
        }
        public static bool UndoLastTurn(ConversationState state)
        {
            lock (state.Sync)
            {
                state.DataRevision++;
                var start = state.Messages.FindLastIndex(m => m.IsUser);
                if (start < 0) return false;
                var user = state.Messages[start];
                var ids = new HashSet<string>(state.Messages.Skip(start).Select(m => m.Id));
                var turnIds = new HashSet<string>(state.Messages.Skip(start).Select(m => m.TurnId));
                foreach (var entry in state.Archive.Where(a => ids.Contains(a.MessageId) || turnIds.Contains(a.TurnId))) ids.Add(entry.MessageId);
                state.Archive.RemoveAll(a => ids.Contains(a.MessageId));
                state.WithdrawnMessageIds = state.WithdrawnMessageIds.Concat(ids).Distinct().ToList();
                state.Memory.Entries.RemoveAll(e => ids.Contains(e.SourceMessageId ?? "") || e.SourceMessageIds.Any(ids.Contains));
                MemoryTimeline.Rebuild(state.Memory);
                // A batch containing a withdrawn message is no longer reliable, even when older turns remain.
                for (var i = state.RecentCheckpoints.Count - 1; i >= 0; i--)
                {
                    var checkpoint = state.RecentCheckpoints[i];
                    if (checkpoint.UserMessageId != user.Id && !checkpoint.SourceMessageIds.Any(ids.Contains)) continue;
                    var summaryIndex = checkpoint.SummaryIndex >= 0 ? checkpoint.SummaryIndex : state.RecentCheckpoints.Take(i).Count(c => c.Added);
                    if (checkpoint.Added && summaryIndex < state.RecentMemories.Count)
                    {
                        state.RecentMemories.RemoveAt(summaryIndex);
                        if (summaryIndex < state.ConsolidatedCount) state.ConsolidatedCount--;
                        foreach (var other in state.RecentCheckpoints) if (other.SummaryIndex > summaryIndex) other.SummaryIndex--;
                    }
                    state.RecentCheckpoints.RemoveAt(i);
                }
                state.LastRecentMemoryMessageId = state.RecentCheckpoints.LastOrDefault()?.UserMessageId;
                if ((int?)user.TurnSnapshot?["version"] == 1 && user.TurnSnapshot["state"] is JObject snapshot) state.State = (JObject)snapshot.DeepClone();
                state.Messages.RemoveRange(start, state.Messages.Count - start);
                state.MemoryEditRevision++;
                return true;
            }
        }
        public static void Clear(ConversationState state, bool clearMemory = false)
        {
            lock (state.Sync)
            {
                state.DataRevision++;
                state.Messages.Clear(); state.Archive.Clear(); state.WithdrawnMessageIds.Clear();
                state.RecentCheckpoints.Clear(); state.LastRecentMemoryMessageId = null;
                if (clearMemory) { state.Memory = new MemoryDocument(); state.RecentMemories.Clear(); state.ConsolidatedCount = 0; state.MemoryEditRevision++; }
            }
        }
        public static List<ChatMessage> Find(ConversationState state, string query, int limit = 50)
        {
            if (string.IsNullOrWhiteSpace(query)) return new List<ChatMessage>();
            lock (state.Sync)
            {
                return state.Archive.Where(a => (a.UserText + "\n" + a.AssistantText).IndexOf(query, StringComparison.OrdinalIgnoreCase) >= 0)
                    .OrderByDescending(a => a.Sequence).Take(Math.Max(1, Math.Min(200, limit)))
                    .Select(a => new ChatMessage { Id = a.MessageId, TurnId = a.TurnId, Role = "assistant", Text = a.UserText + "\n" + a.AssistantText, CreatedAt = a.RecordedAt }).ToList();
            }
        }
    }
}
