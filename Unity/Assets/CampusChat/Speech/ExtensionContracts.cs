using System;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;

namespace Campus.Chat
{
    // Deliberate capability boundaries. Implementations register only after their native/network dependencies are available.
    public interface IChatExtensionCapability { bool IsAvailable { get; } string UnavailableReason { get; } }
    public interface IRealtimeCallExtension : IChatExtensionCapability
    {
        Task StartAsync(string scopeId, string characterId, CancellationToken cancellationToken);
        Task InterruptAsync(CancellationToken cancellationToken);
        Task StopAsync(CancellationToken cancellationToken);
        event Action<string, string> CompletedExchange;
    }
    public interface IContinuousSpeechExtension : IChatExtensionCapability
    {
        Task RunAsync(IReadOnlyList<SpeechRequest> script, TimeSpan duration, CancellationToken cancellationToken);
        void Stop();
    }
    public interface IPcRelayExtension : IChatExtensionCapability
    {
        Task<string> PairAsync(string userConfirmedPairingEnvelope, CancellationToken cancellationToken);
        Task<string> SubmitAsync(string deviceId, string userConfirmedRequest, string idempotencyKey, CancellationToken cancellationToken);
        Task UnpairAsync(string deviceId, CancellationToken cancellationToken);
    }
    public interface IStreamingPcmOutput
    {
        Task StartAsync(int sampleRate, int channels, CancellationToken cancellationToken);
        Task WriteAsync(byte[] pcm16, int offset, int count, CancellationToken cancellationToken);
        Task DrainAsync(CancellationToken cancellationToken);
        Task StopAsync(CancellationToken cancellationToken);
    }
}
