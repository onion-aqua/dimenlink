using System;
using System.Threading;
using System.Threading.Tasks;
#if UNITY_ANDROID && !UNITY_EDITOR
using UnityEngine;
#endif

namespace Campus.Chat
{
    /// <summary>Android Keystore encryption; Editor/non-Android credentials remain session-only in memory.</summary>
    public sealed class AndroidCredentialStore : ICredentialStore
    {
#if UNITY_ANDROID && !UNITY_EDITOR
        private readonly SynchronizationContext mainContext;
        public AndroidCredentialStore(SynchronizationContext mainContext)
        { this.mainContext = mainContext ?? throw new ArgumentNullException(nameof(mainContext)); }
        public Task<string> ReadAsync(string id, CancellationToken cancellationToken = default)
            => InvokeAsync("read", id, null, cancellationToken);
        public async Task WriteAsync(string id, string value, CancellationToken cancellationToken = default)
        { await InvokeAsync("write", id, value ?? "", cancellationToken).ConfigureAwait(false); }
        public async Task DeleteAsync(string id, CancellationToken cancellationToken = default)
        { await InvokeAsync("delete", id, null, cancellationToken).ConfigureAwait(false); }
        private Task<string> InvokeAsync(string method, string id, string value, CancellationToken ct)
        {
            if (string.IsNullOrWhiteSpace(id) || id.Length > 200) throw new ArgumentException("密钥标识无效。", nameof(id));
            if (value != null && value.Length > 32768) throw new ArgumentException("密钥内容超过长度限制。", nameof(value));
            ct.ThrowIfCancellationRequested();
            var completion = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
            int state = 0;
            var registration = ct.Register(() => {
                if (Interlocked.CompareExchange(ref state, -1, 0) == 0) completion.TrySetCanceled();
            });
            mainContext.Post(_ => {
                if (Interlocked.CompareExchange(ref state, 1, 0) != 0) return;
                try {
                    using (var unity = new AndroidJavaClass("com.unity3d.player.UnityPlayer"))
                    using (var activity = unity.GetStatic<AndroidJavaObject>("currentActivity"))
                    using (var context = activity.Call<AndroidJavaObject>("getApplicationContext"))
                    using (var bridge = new AndroidJavaClass("com.campusshowcase.chat.CampusChatSecrets")) {
                        if (method == "read") completion.TrySetResult(bridge.CallStatic<string>("read", context, id) ?? "");
                        else { if (method == "write") bridge.CallStatic("write", context, id, value); else bridge.CallStatic("delete", context, id); completion.TrySetResult(""); }
                    }
                } catch (Exception) {
                    // Native exceptions may contain a value supplied by the caller. Do not forward them or fall back to plaintext.
                    completion.TrySetException(new ChatServiceException("credential_store_failed", "无法访问 Android 加密凭据存储；未写入明文配置。"));
                }
            }, null);
            completion.Task.ContinueWith(_ => registration.Dispose(), CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
            return completion.Task;
        }
#else
        private readonly MemoryCredentialStore memory = new MemoryCredentialStore();
        public AndroidCredentialStore(SynchronizationContext mainContext) { }
        public Task<string> ReadAsync(string id, CancellationToken cancellationToken = default) => memory.ReadAsync(id, cancellationToken);
        public Task WriteAsync(string id, string value, CancellationToken cancellationToken = default) => memory.WriteAsync(id, value, cancellationToken);
        public Task DeleteAsync(string id, CancellationToken cancellationToken = default) => memory.DeleteAsync(id, cancellationToken);
#endif
    }
}
