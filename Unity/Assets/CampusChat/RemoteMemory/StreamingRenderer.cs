using System;

namespace Campus.Chat
{
    /// <summary>Thread-safe latest-text mailbox. A main-thread Update drains it at a bounded rate.</summary>
    public sealed class StreamingRenderer
    {
        readonly object gate = new object();
        readonly double interval;
        string scope, turnId, text;
        bool pending;
        double nextFlush;
        public StreamingRenderer(double updatesPerSecond = 20)
        {
            if(updatesPerSecond <= 0 || updatesPerSecond > 60)throw new ArgumentOutOfRangeException(nameof(updatesPerSecond));
            interval = 1.0 / updatesPerSecond;
        }
        public void Queue(string currentScope,string currentTurnId,string latestText)
        { lock(gate){scope=currentScope;turnId=currentTurnId;text=latestText??"";pending=true;} }
        public bool TryFlush(string currentScope,double now,out string currentTurnId,out string latestText)
        {
            lock(gate) {
                currentTurnId=null;latestText=null;
                if(!pending)return false;
                if(!string.Equals(scope,currentScope,StringComparison.Ordinal)){ClearLocked();return false;}
                if(now<nextFlush)return false;
                currentTurnId=turnId;latestText=text;pending=false;nextFlush=now+interval;return true;
            }
        }
        public void Clear(){lock(gate){ClearLocked();nextFlush=0;}}
        void ClearLocked(){scope=turnId=text=null;pending=false;}
    }
}
