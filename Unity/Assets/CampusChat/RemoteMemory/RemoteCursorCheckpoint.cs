using System;
using System.Collections.Generic;
using System.IO;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    /// <summary>Persistence contains no accepted dialogue. Only an unresolved POST retains its input.</summary>
    public static class RemoteCursorCheckpoint
    {
        public static RemoteTurnCursor Sanitize(RemoteTurnCursor cursor)
        {
            var copy=ChatJson.Clone(cursor);if(copy==null)return null;
            if(!string.IsNullOrEmpty(copy.TurnId) || copy.Status!="pending" && copy.Status!="queued" && copy.Status!="running")copy.SubmittedText="";
            copy.DraftText="";copy.EventId=0;copy.TextHash=null;copy.FinalMessageId=null;
            return copy;
        }
        public static async Task SaveAsync(AtomicJsonStore store,string key,RemoteTurnCursor cursor,CancellationToken ct=default)
        {
            await store.WriteAsync(key,Sanitize(cursor),ct).ConfigureAwait(false);
            // AtomicJsonStore otherwise preserves the previous unsanitized input in .bak.
            // These are disposable network checkpoints, not player save backups.
            var backup=store.PathFor(key)+".bak";if(File.Exists(backup))File.Delete(backup);
        }
        public static async Task<RemoteTurnCursor> ReadAsync(AtomicJsonStore store,string key,string branch,CancellationToken ct=default)
        {
            var cursor=await store.ReadAsync<RemoteTurnCursor>(key,c=>c!=null && c.BranchId==branch && !string.IsNullOrWhiteSpace(c.ClientRequestId),ct).ConfigureAwait(false);
            if(cursor==null)return null;var safe=Sanitize(cursor);await SaveAsync(store,key,safe,ct).ConfigureAwait(false);return safe;
        }
        public static async Task ScrubExistingAsync(AtomicJsonStore store,CancellationToken ct=default)
        {
            var directory=Path.GetDirectoryName(store.PathFor("checkpoint_probe"));var keys=new HashSet<string>(StringComparer.Ordinal);
            foreach(var file in Directory.EnumerateFiles(directory,"turn_*.json*",SearchOption.TopDirectoryOnly)) {
                var name=Path.GetFileName(file);int ending=name.IndexOf(".json",StringComparison.Ordinal);if(ending>0)keys.Add(name.Substring(0,ending));
            }
            foreach(var key in keys) {
                ct.ThrowIfCancellationRequested();
                var cursor=await store.ReadAsync<RemoteTurnCursor>(key,c=>c!=null && !string.IsNullOrWhiteSpace(c.BranchId),ct).ConfigureAwait(false);
                if(cursor!=null)await SaveAsync(store,key,cursor,ct).ConfigureAwait(false);
                var temporary=store.PathFor(key)+".tmp";if(File.Exists(temporary))File.Delete(temporary);
            }
        }
    }
}
