using System;
using System.Collections.Generic;
using System.Linq;

namespace Campus.Story
{
    public sealed class StoryClock
    {
        public double Seconds { get; private set; }

        internal void SetTime(double seconds)
        {
            Seconds = seconds;
        }
    }

    public sealed class StoryScheduledEvent
    {
        public StoryTrack Track { get; }
        public StoryEvent Event { get; }

        internal StoryScheduledEvent(StoryTrack track, StoryEvent performance)
        {
            Track = track;
            Event = performance;
        }
    }

    internal sealed class StoryScheduler
    {
        readonly Dictionary<string, StoryScheduledEvent> byId;
        readonly Dictionary<string, StoryScheduledEvent[]> tracksByScope;
        readonly Dictionary<string, int> cursors = new(StringComparer.Ordinal);
        readonly HashSet<string> consumed = new(StringComparer.Ordinal);

        internal StoryScheduler(IEnumerable<StoryTrack> tracks)
        {
            var performances = tracks.SelectMany(track => track.Events.Select(performance =>
                new StoryScheduledEvent(track, performance)));
            byId = performances.ToDictionary(scheduled => scheduled.Event.EventId, StringComparer.Ordinal);
            tracksByScope = byId.Values.GroupBy(scheduled => Scope(scheduled.Event.BranchScope))
                .ToDictionary(group => group.Key, group => group
                    .OrderBy(scheduled => scheduled.Event.StartSeconds)
                    .ThenBy(scheduled => scheduled.Event.Source?.Line ?? 0)
                    .ThenBy(scheduled => scheduled.Event.Source?.CommandOrdinal ?? 0)
                    .ThenBy(scheduled => scheduled.Event.EventId, StringComparer.Ordinal).ToArray(), StringComparer.Ordinal);
        }

        internal static string Scope(string scope) => string.IsNullOrEmpty(scope) ? "root" : scope;

        internal StoryScheduledEvent Peek(string activeScope)
        {
            StoryScheduledEvent next = null;
            for (string scope = Scope(activeScope); ; scope = ParentScope(scope))
            {
                if (tracksByScope.TryGetValue(scope, out var performances))
                {
                    cursors.TryGetValue(scope, out int index);
                    while (index < performances.Length && consumed.Contains(performances[index].Event.EventId))
                        index++;
                    cursors[scope] = index;
                    if (index < performances.Length && (next == null || Compare(performances[index].Event, next.Event) < 0))
                        next = performances[index];
                }
                if (scope == "root") return next;
            }
        }

        internal StoryScheduledEvent Find(string eventId) =>
            !string.IsNullOrEmpty(eventId) && byId.TryGetValue(eventId, out var item) ? item : null;

        internal bool Consume(string eventId) => consumed.Add(eventId);

        internal bool HasConsumed(string eventId) => consumed.Contains(eventId);

        internal static int CompareSource(StorySourceReference left, StorySourceReference right)
        {
            int byLine = (left?.Line ?? 0).CompareTo(right?.Line ?? 0);
            return byLine != 0 ? byLine : (left?.CommandOrdinal ?? 0).CompareTo(right?.CommandOrdinal ?? 0);
        }

        static int Compare(StoryEvent left, StoryEvent right)
        {
            int byTime = left.StartSeconds.CompareTo(right.StartSeconds);
            if (byTime != 0) return byTime;
            int bySource = CompareSource(left.Source, right.Source);
            return bySource != 0 ? bySource : StringComparer.Ordinal.Compare(left.EventId, right.EventId);
        }

        static string ParentScope(string scope)
        {
            int separator = scope.LastIndexOf('/');
            return separator > 0 ? scope.Substring(0, separator) : "root";
        }
    }
}
