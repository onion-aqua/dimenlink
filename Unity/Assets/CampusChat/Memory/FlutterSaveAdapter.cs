using System;
using System.Collections.Generic;
using System.Linq;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    /// <summary>Transfers conversational data only. Flutter gameplay and private credentials are not executable Unity state.</summary>
    public static class FlutterSaveAdapter
    {
        public static ConversationState Import(JObject envelope, string expectedCharacterId)
        {
            var raw = (envelope["snapshot"] as JObject) ?? envelope;
            var format = (string)(envelope["format"] ?? raw["format"]);
            if (format != "agent-atelier-r-save-slot" && format != "agent-atelier-r-game-save" && format != "agent-atelier-r-local-backup" && format != "agent-atelier-r-backup" && format != "ryza-chat-backup") throw new FormatException("Unrecognized Flutter save.");
            if (envelope["version"] != null && (int?)envelope["version"] != 1) throw new FormatException("Unsupported Flutter version.");
            var owner = (string)raw["characterId"] ?? "ryza";
            if (owner != expectedCharacterId) throw new FormatException("Flutter save belongs to another character. Import into its own character profile.");
            var state = new ConversationState { CharacterId = owner, Memory = MemoryTimeline.ParseExisting((string)raw["memorySummary"] ?? ""), MemoryEditRevision = (long?)raw["memoryEditRevision"] ?? 0 };
            var turn = "";
            if (raw["messages"] is JArray messages)
            {
                foreach (var item in messages)
                {
                    if (!(item is JObject row) || row["text"]?.Type != JTokenType.String) throw new FormatException("Invalid Flutter message.");
                    var user = (bool?)row["isUser"] ?? false;
                    var id = (string)row["id"]; if (string.IsNullOrEmpty(id)) id = Guid.NewGuid().ToString("N");
                    if (user) turn = id;
                    var message = new ChatMessage { Id = id, TurnId = turn, Role = user ? "user" : "assistant", Text = (string)row["text"], Translation = (string)row["translatedText"], Status = (bool?)row["isFailure"] == true ? "failed" : "complete" };
                    // Only generic state is safe to restore. Keep legacy snapshots as provenance, not fabricated Unity history.
                    if (row["turnSnapshot"] is JObject oldSnapshot) message.ProviderMetadata["flutterTurnSnapshot"] = oldSnapshot.DeepClone();
                    if (row["attachments"] is JArray attachments)
                        foreach (var attachment in attachments.OfType<JObject>()) message.Attachments.Add(new ChatAttachment { Id = (string)attachment["id"] ?? Guid.NewGuid().ToString("N"), Name = (string)attachment["name"] ?? "附件", MimeType = (string)attachment["mimeType"] ?? "application/octet-stream", Size = (long?)(attachment["size"] ?? attachment["byteLength"]) ?? 0, StorageKey = null });
                    state.Messages.Add(message);
                }
            }
            if (raw["ragMemoryArchive"] is JObject archive)
            {
                if ((int?)archive["version"] != 1 || (string)archive["character_id"] != owner || !(archive["turns"] is JArray)) throw new FormatException("Invalid Flutter archive owner or version.");
                foreach (var row in ((JArray)archive["turns"]).OfType<JObject>()) state.Archive.Add(new RagTurn { TurnId = (string)row["turn_id"], MessageId = (string)row["message_id"], UserText = (string)row["user"], AssistantText = (string)row["assistant"], RecordedAt = (string)row["recorded_at"], Sequence = (long?)row["sequence"] ?? 0 });
                state.WithdrawnMessageIds = ((JArray)archive["withdrawn_message_ids"] ?? new JArray()).Values<string>().ToList();
            }
            else
            {
                foreach (var assistant in state.Messages.Where(m => m.Role == "assistant" && !m.IsFailure))
                { var source = state.Messages.FirstOrDefault(m => m.IsUser && m.TurnId == assistant.TurnId); if (source != null) state.Archive.Add(new RagTurn { TurnId = source.TurnId, MessageId = assistant.Id, UserText = source.Text, AssistantText = assistant.Text, RecordedAt = assistant.CreatedAt, Sequence = state.Archive.Count + 1 }); }
            }
            state.RecentMemories = ((JArray)raw["recentMemories"] ?? new JArray()).Values<string>().ToList();
            state.ConsolidatedCount = (int?)raw["longTermMemoryConsolidatedCount"] ?? 0;
            state.LastRecentMemoryMessageId = (string)raw["lastRecentMemoryMessageId"];
            foreach (var checkpoint in ((JArray)raw["recentMemoryCheckpoints"] ?? new JArray()).OfType<JObject>()) state.RecentCheckpoints.Add(new RecentMemoryCheckpoint { UserMessageId = (string)checkpoint["id"] ?? "", Added = (bool?)checkpoint["added"] ?? false });
            // Flutter bounds its checkpoint list independently of older summaries; align the retained suffix.
            var summaryIndex = Math.Max(0, state.RecentMemories.Count - state.RecentCheckpoints.Count(c => c.Added));
            foreach (var checkpoint in state.RecentCheckpoints) if (checkpoint.Added) checkpoint.SummaryIndex = summaryIndex++;
            // Preserve namespaced facts, but avoid retaining embedded transcripts/credentials twice.
            foreach (var key in new[] { "characterState", "characterMood", "sceneTime", "automaticSceneTime", "storyClock", "storyClockEnabled", "selectedAreaId", "selectedStageId", "roleSettings" }) if (raw[key] != null) state.State["flutter_" + key] = raw[key].DeepClone();
            ConversationRepository.ScrubSecrets(state.State);
            return state;
        }
        public static RoleplayProfile ImportProfile(string json, string expectedCharacterId)
        {
            var envelope = JObject.Parse(json); var raw = (envelope["snapshot"] as JObject) ?? envelope;
            if (((string)raw["characterId"] ?? "ryza") != expectedCharacterId) throw new FormatException("Profile owner mismatch.");
            var settings = (raw["roleSettings"] as JObject) ?? raw;
            var profile = new RoleplayProfile { CharacterId = expectedCharacterId, CharacterPrompt = (string)settings["characterPersona"] ?? "", WorldPrompt = (string)settings["worldSetting"] ?? "", UserPrompt = settings["userProfile"]?.ToString() ?? "" };
            var bank = raw["settingsSlots"] as JObject;
            if (bank != null)
            {
                profile.Settings.User = ReadSlots(bank["user"]);
                profile.Settings.Character = ReadSlots(bank["character"]);
                profile.Settings.World = ReadSlots(bank["world"]);
            }
            var options = raw["settings"] as JObject;
            if (options != null) { profile.MemoryEnabled = (bool?)options["longTermMemoryEnabled"] ?? true; profile.RagEnabled = (bool?)options["ragMemoryEnabled"] ?? true; }
            return profile;
        }
        private static SettingsSlots ReadSlots(JToken raw)
        {
            var slots = new SettingsSlots(); if (!(raw is JObject obj)) return slots;
            slots.Active = Math.Max(0, Math.Min(4, (int?)obj["active"] ?? 0));
            if (obj["entries"] is JArray entries) for (var i = 0; i < Math.Min(5, entries.Count); i++) if (entries[i] is JObject entry) slots.Entries[i] = entry.Properties().Where(p => p.Value.Type == JTokenType.String).ToDictionary(p => p.Name, p => (string)p.Value);
            return slots;
        }
        public static JObject Export(ConversationState state)
        {
            var memory = new JObject { ["schema_version"] = 2, ["engine"] = "append_only_ledger", ["last_sequence"] = state.Memory.LastSequence, ["current_state"] = JObject.Parse(ChatJson.Serialize(state.Memory.CurrentState)), ["entries"] = new JArray(state.Memory.Entries.Select(e => {
                var row = JObject.Parse(ChatJson.Serialize(e));
                foreach (var name in new[] { "stateChange", "sourceMessageId", "observedAt", "keyQuotes" }) if (row[name] != null) { var snake = name == "stateChange" ? "state_change" : name == "sourceMessageId" ? "source_message_id" : name == "observedAt" ? "observed_at" : "key_quotes"; row[snake] = row[name]; row.Remove(name); }
                return row;
            })) };
            var snapshot = new JObject { ["format"] = "agent-atelier-r-game-save", ["version"] = 1, ["characterId"] = state.CharacterId, ["memorySummary"] = memory.ToString(), ["recentMemories"] = new JArray(state.RecentMemories), ["recentMemoryCheckpoints"] = new JArray(state.RecentCheckpoints.Select(c => new JObject { ["id"] = c.UserMessageId, ["added"] = c.Added })), ["lastRecentMemoryMessageId"] = state.LastRecentMemoryMessageId, ["longTermMemoryConsolidatedCount"] = state.ConsolidatedCount, ["memoryEditRevision"] = state.MemoryEditRevision,
                ["messages"] = new JArray(state.Messages.Where(m => m.Role == "user" || m.Role == "assistant").Select(m => new JObject { ["id"] = m.Id, ["text"] = m.Text, ["isUser"] = m.IsUser, ["translatedText"] = m.Translation, ["isFailure"] = m.IsFailure })),
                ["ragMemoryArchive"] = new JObject { ["version"] = 1, ["character_id"] = state.CharacterId, ["withdrawn_message_ids"] = new JArray(state.WithdrawnMessageIds), ["turns"] = new JArray(state.Archive.Select(a => new JObject { ["turn_id"] = a.TurnId, ["message_id"] = a.MessageId, ["user"] = a.UserText, ["assistant"] = a.AssistantText, ["sequence"] = a.Sequence, ["recorded_at"] = a.RecordedAt })) } };
            foreach (var property in state.State.Properties().Where(p => p.Name.StartsWith("flutter_", StringComparison.Ordinal))) snapshot[property.Name.Substring(8)] = property.Value.DeepClone();
            var result = new JObject { ["format"] = "agent-atelier-r-save-slot", ["version"] = 1, ["savedAt"] = DateTimeOffset.UtcNow.ToString("O"), ["name"] = "Unity 聊天导出", ["messageCount"] = state.Messages.Count, ["snapshot"] = snapshot };
            ConversationRepository.ScrubSecrets(result); return result;
        }
    }
}
