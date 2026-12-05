using System;
using System.Numerics;

namespace Campus.Showcase
{
    /// <summary>
    /// Application-side spring and constraint math, not the recovered game's solver.
    /// Uses no Unity APIs. The caller owns fixed substeps, constraint order and velocity corrections.
    /// </summary>
    public static class ShowcaseSpringMath
    {
        const double DirectionEpsilonSquared = 1e-24;

        public static bool Finite(float value) => !float.IsNaN(value) && !float.IsInfinity(value);
        public static bool Finite(Vector3 value) => Finite(value.X) && Finite(value.Y) && Finite(value.Z);

        /// <summary>Returns a finite value; invalid bounds become zero/min, reversed bounds are swapped.</summary>
        public static float Clamp(float value, float min, float max, float fallback = 0f)
        {
            if (!Finite(min)) min = 0;
            if (!Finite(max)) max = min;
            if (max < min) { float swap = min; min = max; max = swap; }
            if (!Finite(value)) value = Finite(fallback) ? fallback : min;
            return Math.Max(min, Math.Min(max, value));
        }

        /// <summary>
        /// Exact damped-spring step for a target held constant during dt.
        /// Zero/invalid frequency means free motion; negative/invalid damping means no damping.
        /// Invalid/nonpositive dt does not advance time, but nonfinite state is repaired.
        /// An invalid target retains the finite position (or zero if both are invalid).
        /// </summary>
        public static void Integrate(ref Vector3 position, ref Vector3 velocity, Vector3 target,
                                     float dt, float frequencyHz, float dampingRatio)
        {
            if (!Finite(target)) target = Finite(position) ? position : Vector3.Zero;
            if (!Finite(position)) position = target;
            if (!Finite(velocity)) velocity = Vector3.Zero;
            if (!Finite(dt) || dt <= 0) return;

            double omega = NonNegative(frequencyHz) * (2 * Math.PI);
            double damping = NonNegative(dampingRatio);
            double pp, pv, vp, vv;
            if (omega == 0)
            {
                pp = vv = 1; pv = dt; vp = 0;
            }
            else if (damping < 1)
            {
                double decayRate = damping * omega;
                double oscillation = omega * Math.Sqrt(1 - damping * damping);
                double angle = oscillation * dt;
                double sineOverFrequency;
                if (Math.Abs(angle) < 1e-5)
                {
                    double squared = angle * angle;
                    sineOverFrequency = dt * (1 - squared / 6 + squared * squared / 120);
                }
                else sineOverFrequency = Math.Sin(angle) / oscillation;
                double decay = Math.Exp(-decayRate * dt), cosine = Math.Cos(angle);
                pp = decay * (cosine + decayRate * sineOverFrequency);
                pv = decay * sineOverFrequency;
                vp = -omega * omega * pv;
                vv = decay * (cosine - decayRate * sineOverFrequency);
            }
            else if (damping == 1)
            {
                double scaledTime = omega * dt, decay = Math.Exp(-scaledTime);
                pp = decay * (1 + scaledTime); pv = decay * dt;
                vp = -omega * omega * pv; vv = decay * (1 - scaledTime);
            }
            else
            {
                // The rationalized slow root avoids cancellation for large damping.
                double sum = damping + Math.Sqrt(damping * damping - 1);
                double slow = -omega / sum, fast = -omega * sum;
                double slowDecay = Math.Exp(slow * dt), fastDecay = Math.Exp(fast * dt);
                // expm1 preserves the difference near critical damping and at tiny dt.
                pv = slowDecay * -ExpMinusOne((fast - slow) * dt) / (slow - fast);
                pp = slowDecay - slow * pv;
                vp = -omega * omega * pv;
                vv = fastDecay + slow * pv;
            }

            // Double intermediates avoid overflow in finite position-target differences.
            double x = (double)position.X - target.X;
            double y = (double)position.Y - target.Y;
            double z = (double)position.Z - target.Z;
            Vector3 priorVelocity = velocity;
            position = MakeVector(target.X + pp * x + pv * priorVelocity.X,
                                  target.Y + pp * y + pv * priorVelocity.Y,
                                  target.Z + pp * z + pv * priorVelocity.Z);
            velocity = MakeVector(vp * x + vv * priorVelocity.X,
                                  vp * y + vv * priorVelocity.Y,
                                  vp * z + vv * priorVelocity.Z);
        }

        /// <summary>Projects a point onto a fixed-length sphere; zero length returns anchor.</summary>
        public static Vector3 ProjectLength(Vector3 position, Vector3 anchor, float length, Vector3 fallbackDirection)
        {
            if (!Finite(anchor)) anchor = Vector3.Zero;
            if (!Finite(position)) position = anchor;
            double requestedLength = NonNegative(length);
            if (requestedLength == 0) return anchor;
            double x = (double)position.X - anchor.X;
            double y = (double)position.Y - anchor.Y;
            double z = (double)position.Z - anchor.Z;
            if (x * x + y * y + z * z <= DirectionEpsilonSquared)
            {
                Vector3 fallback = Finite(fallbackDirection) ? fallbackDirection : Vector3.UnitY;
                x = fallback.X; y = fallback.Y; z = fallback.Z;
            }
            Normalize(ref x, ref y, ref z);
            return MakeVector(anchor.X + x * requestedLength,
                              anchor.Y + y * requestedLength,
                              anchor.Z + z * requestedLength);
        }

        /// <summary>
        /// Radial penetration depth for an approximate tapered capsule, including point radius.
        /// Radius is linearly interpolated at the point's closest axial projection; this is not
        /// the exact signed distance to a swept cone. A degenerate segment uses the larger end sphere.
        /// Invalid/negative radii become zero, invalid a becomes zero, invalid b becomes a.
        /// </summary>
        public static float CapsulePenetration(Vector3 position, Vector3 a, Vector3 b,
                                               float radiusA, float radiusB, float pointRadius)
        {
            var contact = SampleCapsule(position, a, b, radiusA, radiusB, pointRadius);
            return ToFinite(Math.Max(0, contact.Radius - contact.Distance));
        }

        /// <summary>
        /// Pushes an interior point onto the approximate capsule boundary; exterior points stay put.
        /// On-axis points use a fallback perpendicular to the axis so projection does not shift
        /// the interpolated radius. Zero/parallel fallback directions choose a deterministic normal.
        /// </summary>
        public static Vector3 ProjectCapsule(Vector3 position, Vector3 a, Vector3 b,
                                             float radiusA, float radiusB, float pointRadius,
                                             Vector3 fallbackDirection)
        {
            var contact = SampleCapsule(position, a, b, radiusA, radiusB, pointRadius);
            if (contact.Distance >= contact.Radius) return contact.Position;
            double x = contact.X, y = contact.Y, z = contact.Z;
            if (contact.Distance * contact.Distance <= DirectionEpsilonSquared)
            {
                Vector3 fallback = Finite(fallbackDirection) ? fallbackDirection : Vector3.UnitY;
                x = fallback.X; y = fallback.Y; z = fallback.Z;
                Normalize(ref x, ref y, ref z);
                if (contact.AxisSquared > DirectionEpsilonSquared)
                {
                    double ax = contact.AxisX, ay = contact.AxisY, az = contact.AxisZ;
                    Normalize(ref ax, ref ay, ref az);
                    double dot = x * ax + y * ay + z * az;
                    x -= dot * ax; y -= dot * ay; z -= dot * az;
                    if (x * x + y * y + z * z <= DirectionEpsilonSquared)
                    {
                        // Cross with a nonparallel cardinal axis.
                        if (Math.Abs(ay) < .9) { x = -az; y = 0; z = ax; }
                        else { x = 0; y = az; z = -ay; }
                    }
                }
            }
            Normalize(ref x, ref y, ref z);
            return MakeVector(contact.CenterX + x * contact.Radius,
                              contact.CenterY + y * contact.Radius,
                              contact.CenterZ + z * contact.Radius);
        }

        struct CapsuleSample
        {
            public Vector3 Position;
            public double CenterX, CenterY, CenterZ, X, Y, Z, Distance, Radius;
            public double AxisX, AxisY, AxisZ, AxisSquared;
        }

        static CapsuleSample SampleCapsule(Vector3 position, Vector3 a, Vector3 b,
                                           float radiusA, float radiusB, float pointRadius)
        {
            if (!Finite(a)) a = Vector3.Zero;
            if (!Finite(b)) b = a;
            if (!Finite(position)) position = a;
            double dx = (double)b.X - a.X, dy = (double)b.Y - a.Y, dz = (double)b.Z - a.Z;
            double squared = dx * dx + dy * dy + dz * dz;
            double ra = NonNegative(radiusA), rb = NonNegative(radiusB);
            double t = 0, radius = Math.Max(ra, rb);
            if (squared > DirectionEpsilonSquared)
            {
                t = (((double)position.X - a.X) * dx + ((double)position.Y - a.Y) * dy
                     + ((double)position.Z - a.Z) * dz) / squared;
                t = Math.Max(0, Math.Min(1, t));
                radius = ra + (rb - ra) * t;
            }
            double cx = a.X + t * dx, cy = a.Y + t * dy, cz = a.Z + t * dz;
            double x = position.X - cx, y = position.Y - cy, z = position.Z - cz;
            return new CapsuleSample
            {
                Position = position, CenterX = cx, CenterY = cy, CenterZ = cz,
                X = x, Y = y, Z = z, Distance = Math.Sqrt(x * x + y * y + z * z),
                Radius = radius + NonNegative(pointRadius),
                AxisX = dx, AxisY = dy, AxisZ = dz, AxisSquared = squared,
            };
        }

        static double NonNegative(float value) => Finite(value) && value > 0 ? value : 0;
        static void Normalize(ref double x, ref double y, ref double z)
        {
            double squared = x * x + y * y + z * z;
            if (squared <= DirectionEpsilonSquared) { x = 0; y = 1; z = 0; return; }
            double reciprocal = 1 / Math.Sqrt(squared);
            x *= reciprocal; y *= reciprocal; z *= reciprocal;
        }
        static double ExpMinusOne(double value)
        {
            if (Math.Abs(value) >= 1e-5) return Math.Exp(value) - 1;
            return value * (1 + value * (.5 + value * (1.0 / 6 + value * (1.0 / 24 + value / 120))));
        }
        static Vector3 MakeVector(double x, double y, double z) => new Vector3(ToFinite(x), ToFinite(y), ToFinite(z));
        static float ToFinite(double value) => double.IsNaN(value) ? 0
            : (float)Math.Max(-float.MaxValue, Math.Min(float.MaxValue, value));
    }
}
