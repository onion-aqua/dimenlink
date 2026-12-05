using System;
using System.IO;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    public sealed class SseFrame
    {
        public string Event = "";
        public string Data = "";
    }

    /// <summary>Incremental UTF-8, multiline SSE, CRLF, BOM and final EOF frame support.</summary>
    public static class SseReader
    {
        public const int MaximumFrameCharacters = 4 * 1024 * 1024;

        public static async Task ReadAsync(Stream stream, Func<SseFrame, bool> onFrame, CancellationToken cancellationToken)
        {
            if (stream == null) throw new ArgumentNullException(nameof(stream));
            if (onFrame == null) throw new ArgumentNullException(nameof(onFrame));
            var data = new StringBuilder();
            var eventName = "";
            // Unity's netstandard StreamReader has no cancellation overload for ReadLineAsync.
            using (cancellationToken.Register(() => { try { stream.Dispose(); } catch { } }))
            using (var reader = new StreamReader(stream, new UTF8Encoding(false, true), true, 4096, true))
            {
                while (true)
                {
                    cancellationToken.ThrowIfCancellationRequested();
                    var line = await reader.ReadLineAsync().ConfigureAwait(false);
                    cancellationToken.ThrowIfCancellationRequested();
                    if (line == null)
                    {
                        if (data.Length > 0) onFrame(new SseFrame { Event = eventName, Data = data.ToString().TrimEnd('\n') });
                        return;
                    }
                    line = line.Replace("\uFEFF", "").Replace("\0", "");
                    if (line.Length == 0)
                    {
                        if (data.Length > 0 && onFrame(new SseFrame { Event = eventName, Data = data.ToString().TrimEnd('\n') })) return;
                        data.Clear();
                        eventName = "";
                        continue;
                    }
                    if (line[0] == ':') continue;
                    var colon = line.IndexOf(':');
                    var field = colon < 0 ? line : line.Substring(0, colon);
                    var value = colon < 0 ? "" : line.Substring(colon + 1);
                    if (value.StartsWith(" ", StringComparison.Ordinal)) value = value.Substring(1);
                    if (field == "event") eventName = value;
                    if (field != "data") continue;
                    if (data.Length + value.Length + 1 > MaximumFrameCharacters)
                        throw new ChatServiceException("response_too_large", "模型流式帧超过大小限制。", requestMayHaveCompleted: true);
                    data.Append(value).Append('\n');
                }
            }
        }
    }
}
