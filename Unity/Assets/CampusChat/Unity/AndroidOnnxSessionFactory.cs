using System;
using UnityEngine;

namespace Campus.Chat
{
    public sealed class AndroidOnnxSessionFactory : ILocalOnnxSessionFactory
    {
        public ILocalOnnxSession Create(string modelPath)
        {
#if UNITY_ANDROID && !UNITY_EDITOR
            return new AndroidOnnxSession(modelPath);
#else
            throw new PlatformNotSupportedException("The packaged ONNX Runtime adapter runs on Android; the editor uses lexical retrieval.");
#endif
        }
#if UNITY_ANDROID && !UNITY_EDITOR
        private sealed class AndroidOnnxSession : ILocalOnnxSession
        {
            private AndroidJavaObject bridge;
            internal AndroidOnnxSession(string path)
            {
                AndroidJNI.AttachCurrentThread();
                try { bridge = new AndroidJavaObject("com.campusshowcase.chat.CampusOnnxBridge", path); }
                finally { AndroidJNI.DetachCurrentThread(); }
            }
            public float[][] Run(long[] inputIds, long[] attentionMask, int batchSize, int sequenceLength)
            {
                AndroidJNI.AttachCurrentThread();
                try
                {
                    if (bridge == null) throw new ObjectDisposedException(nameof(AndroidOnnxSession));
                    var flat = bridge.Call<float[]>("run", inputIds, attentionMask, batchSize, sequenceLength);
                    if (flat == null || flat.Length != batchSize * 512) throw new FormatException("Invalid native embedding shape.");
                    var rows = new float[batchSize][];
                    for (var i = 0; i < batchSize; i++) { rows[i] = new float[512]; Array.Copy(flat, i * 512, rows[i], 0, 512); }
                    return rows;
                }
                finally { AndroidJNI.DetachCurrentThread(); }
            }
            public void Dispose()
            {
                AndroidJNI.AttachCurrentThread();
                try { if (bridge != null) { try { bridge.Call("close"); } finally { bridge.Dispose(); bridge = null; } } }
                finally { AndroidJNI.DetachCurrentThread(); }
            }
        }
#endif
    }
}
