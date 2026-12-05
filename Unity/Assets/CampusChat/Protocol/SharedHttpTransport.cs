using System;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    /// <summary>Reusable transport; callers own deadlines, response disposal and retry policy.</summary>
    public sealed class SharedHttpTransport : IDisposable
    {
        public HttpClient Client { get; }
        private readonly bool ownsClient;

        public SharedHttpTransport(HttpMessageHandler handler = null, bool disposeHandler = true)
        {
            Client = handler == null ? new HttpClient() : new HttpClient(handler, disposeHandler);
            Client.Timeout = Timeout.InfiniteTimeSpan;
            ownsClient = true;
        }

        public SharedHttpTransport(HttpClient client)
        {
            Client = client ?? throw new ArgumentNullException(nameof(client));
            ownsClient = false;
        }

        public Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
            => Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellationToken);

        public void Dispose() { if (ownsClient) Client.Dispose(); }
    }
}
