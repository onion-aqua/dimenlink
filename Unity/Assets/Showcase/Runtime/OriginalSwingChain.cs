using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Managed transcription of ProcessChainBoneSmoothing (0x6577788).
    /// The caller supplies the contiguous same-depth segment batch from the native chain cursor.
    /// Original processing order is segment collision, smoothing, then segment collision again when true.
    /// </summary>
    public static class OriginalSwingChain
    {
        // Exact float stored at original ELF VA 0x276eb00.
        public const float SmoothingThreshold = 0.00001f;

        /// <summary>Native batch semantics: gate/coefficient/perimeter come only from the first segment.
        /// positions contains each segment's from position, followed by the final to position only if
        /// the final segment is open. Do not split a same-depth batch at source-layer boundaries.
        /// After this call write positions[i] back to segment i's from node in sequence, and the extra
        /// position back to the final to node when open; duplicated nodes are overwritten in that order.
        /// All segment endpoints must be active, as in the current extracted configurations.</summary>
        public static bool SmoothBatch(Vector3[] positions, bool[] segmentCollided, bool[] segmentAround,
            Vector3[] scratch, int segmentCount, float firstSmoothing, float firstInitialLoopLength)
        {
            if (segmentCount <= 0) return false;
            if (segmentAround == null || segmentAround.Length < segmentCount)
                throw new ArgumentException("Supply the around field of every native segment.", nameof(segmentAround));
            if (!segmentAround[0] || firstSmoothing < SmoothingThreshold) return false;
            int pointCount = segmentCount + (segmentAround[segmentCount - 1] ? 0 : 1);
            if (positions == null || positions.Length < pointCount || pointCount < 2)
                throw new ArgumentException("Native batch positions are incomplete.", nameof(positions));
            if (scratch == null || scratch.Length < pointCount || ReferenceEquals(scratch, positions))
                throw new ArgumentException("Supply distinct reusable batch smoothing storage.", nameof(scratch));
            if (segmentCollided == null || segmentCollided.Length < segmentCount)
                throw new ArgumentException("Supply one collision flag per native segment.", nameof(segmentCollided));
            SmoothPositions(positions, scratch, pointCount, firstSmoothing, firstInitialLoopLength);
            for (int i = 0; i < segmentCount; i++)
                if (segmentCollided[i])
                {
                    int next = i + 1;
                    if (next >= pointCount) next = segmentAround[i] ? 0 : i;
                    scratch[next] = positions[next];
                    scratch[i] = positions[i];
                }
            Array.Copy(scratch, positions, pointCount);
            // Native returns true after a successful pass even when every point was collision-locked.
            return true;
        }

        /// <param name="around">The runtime job field. CampusActorAnimationJob.CreateSwingSkeleton explicitly copies
        /// serialized layer.around to it (0xdd32e60..0xdd32e70); the generic base constructor does not.</param>
        /// <param name="segmentCollided">Entry i is collision.hitCheckCount != 0 for segment i to (i+1)%count.</param>
        /// <param name="scratch">Dedicated reusable storage, at least positions.Length, distinct from positions.</param>
        public static bool SmoothClosedLayer(Vector3[] positions, bool[] segmentCollided,
            Vector3[] scratch, float smoothing, bool around, float initialLoopLength)
        {
            if (!around || smoothing < SmoothingThreshold) return false;
            if (positions == null || positions.Length < 2) throw new ArgumentException("A complete active chain layer requires at least two positions.", nameof(positions));
            if (scratch == null || scratch.Length < positions.Length || ReferenceEquals(scratch, positions))
                throw new ArgumentException("Supply distinct reusable smoothing storage.", nameof(scratch));
            if (segmentCollided != null && segmentCollided.Length != positions.Length)
                throw new ArgumentException("Collision flags must follow the same closed chain order.", nameof(segmentCollided));
            int count = positions.Length;
            SmoothPositions(positions, scratch, count, smoothing, initialLoopLength);
            // Restore both endpoints of colliding segments after perimeter restoration, exactly as the native loop.
            if (segmentCollided != null)
                for (int i = 0; i < count; i++)
                    if (segmentCollided[i])
                    {
                        scratch[i] = positions[i];
                        int next = (i + 1) % count;
                        scratch[next] = positions[next];
                    }
            Array.Copy(scratch, positions, count);
            return true;
        }

        static void SmoothPositions(Vector3[] positions, Vector3[] scratch, int count, float smoothing, float initialLoopLength)
        {
            for (int i = 0; i < count; i++)
            {
                Vector3 current = positions[i];
                Vector3 previous = positions[(i + count - 1) % count];
                Vector3 next = positions[(i + 1) % count];
                // Preserve original multiply order: ((previous-current)+(next-current)) * .5 * smoothing.
                scratch[i] = current + ((previous - current) + (next - current)) * .5f * smoothing;
            }
            float perimeter = LoopLength(scratch, count);
            if (perimeter < initialLoopLength)
            {
                if (perimeter <= 0) throw new InvalidOperationException("Original smoothing perimeter is zero; cannot restore the configured nonzero loop length.");
                Vector3 centroid = Vector3.zero;
                for (int i = 0; i < count; i++) centroid += scratch[i];
                centroid /= count;
                float scale = initialLoopLength / perimeter;
                for (int i = 0; i < count; i++) scratch[i] = centroid + (scratch[i] - centroid) * scale;
            }
        }

        public static float LoopLength(Vector3[] positions, int count)
        {
            if (positions == null || count < 2 || count > positions.Length) throw new ArgumentOutOfRangeException(nameof(count));
            float result = 0;
            for (int i = 0; i < count; i++)
            {
                Vector3 delta = positions[(i + 1) % count] - positions[i];
                result += (float)Math.Sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z);
            }
            return result;
        }
    }
}
