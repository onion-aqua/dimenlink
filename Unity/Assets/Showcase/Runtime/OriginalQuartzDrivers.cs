using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>
    /// Quartz Hair/Skirt formulas transcribed from the original ARM64 methods.
    /// This is a managed port, not execution of the original game runtime. No tuning scales are added.
    /// Settings must be converted once from the raw serialized coordinate convention.
    /// </summary>
    public static class OriginalQuartzDrivers
    {
        public const float DegreesPerRadian = 57.295780181884766f;
        public const float RadiansPerDegree = .01745329238474369f;

        [Serializable] public struct SkirtSettings
        {
            public int rotationOrder, connectionAxis;
            public Vector3 innerCoefficient, outerCoefficient, limitMin, limitMax;
        }
        [Serializable] public struct HairSettings
        {
            public int translateConnectionAxis, rotationOrder, rotateConnectionAxis, composeType;
            public Vector3 headTranslateCoefficient, headTranslateLimitMin, headTranslateLimitMax;
            public Vector3 headRotateCoefficient, headRotateLimitMin, headRotateLimitMax;
            public Vector3 neckRotateCoefficient, neckRotateLimitMin, neckRotateLimitMax;
        }
        public struct HairResult { public Quaternion rotation; public Vector3 position; }

        // Original SkirtSetting.ConvertToUnity 0x6579abc. The literal "Left" is recovered from metadata.
        public static SkirtSettings ConvertSkirtToUnity(SkirtSettings raw, string referenceName)
        {
            if (referenceName == null) throw new ArgumentNullException(nameof(referenceName));
            if (referenceName.IndexOf("Left", StringComparison.Ordinal) >= 0)
            {
                raw.innerCoefficient.y = -raw.innerCoefficient.y;
                raw.outerCoefficient.y = -raw.outerCoefficient.y;
                FlipBounds(ref raw.limitMin, ref raw.limitMax, 1);
            }
            raw.innerCoefficient.z = -raw.innerCoefficient.z;
            raw.outerCoefficient.z = -raw.outerCoefficient.z;
            FlipBounds(ref raw.limitMin, ref raw.limitMax, 2);
            return raw;
        }

        // Original HairSetting.ConvertToUnity 0x6579400. Conversion is deliberately not idempotent.
        public static HairSettings ConvertHairToUnity(HairSettings raw)
        {
            raw.headTranslateCoefficient *= .01f;
            raw.headTranslateCoefficient.z = -raw.headTranslateCoefficient.z;
            raw.headRotateCoefficient = -raw.headRotateCoefficient;
            raw.neckRotateCoefficient = -raw.neckRotateCoefficient;
            for (int axis = 1; axis <= 2; axis++)
            {
                FlipBounds(ref raw.headTranslateLimitMin, ref raw.headTranslateLimitMax, axis);
                FlipBounds(ref raw.headRotateLimitMin, ref raw.headRotateLimitMax, axis);
                FlipBounds(ref raw.neckRotateLimitMin, ref raw.neckRotateLimitMax, axis);
            }
            return raw;
        }

        // Original SkirtBone.Calc 0x655efb8. connectionAxis is present in the source signature but unused.
        public static Quaternion CalculateSkirt(Quaternion initialReferenceRotation,
                                                Quaternion currentReferenceRotation, SkirtSettings converted)
        {
            Quaternion difference = Multiply(currentReferenceRotation, Inverse(initialReferenceRotation));
            Vector3 euler = ToEulerRadians(difference, converted.rotationOrder) * DegreesPerRadian;
            Vector3 bend = EulerToBendrollQuaternionInverseYRoll(euler, converted.rotationOrder);
            Vector3 angle = new Vector3(FormatRangeDegree(bend.x), FormatRangeDegree(bend.z), FormatRangeDegree(bend.y));
            Vector3 output = new Vector3();
            for (int i = 0; i < 3; i++)
                output[i] = DualCoefficientConversion(angle[i], converted.innerCoefficient[i], converted.outerCoefficient[i],
                                                     converted.limitMin[i], converted.limitMax[i])
                            + converted.outerCoefficient[i] * angle[i];
            return AxisrotationToQuaternionWithBendRoll(output * RadiansPerDegree);
        }

        // Original HairBone.Calc 0x655dd1c. All 83 currently recovered HairBone records use composeType 0.
        public static HairResult CalculateHair(Quaternion referenceHeadLocalRotation,
                                               Quaternion referenceNeckLocalRotation, HairSettings converted)
        {
            if (converted.composeType != 0 && converted.composeType != 1)
                throw new NotSupportedException("Original Quartz Matrix/Euler composition is not yet ported; no fallback is substituted.");
            Vector3 head = EulerToBendrollYRoll(ToEulerRadians(referenceHeadLocalRotation, 2) * DegreesPerRadian);
            Vector3 neck = EulerToBendrollYRoll(ToEulerRadians(referenceNeckLocalRotation, 2) * DegreesPerRadian);
            head = new Vector3(FormatRangeDegree(head.y), FormatRangeDegree(head.x), FormatRangeDegree(head.z));
            neck = new Vector3(FormatRangeDegree(neck.y), FormatRangeDegree(neck.x), FormatRangeDegree(neck.z));
            Vector3 translation = ConvertSingle(head, converted.headTranslateCoefficient,
                                                converted.headTranslateLimitMin, converted.headTranslateLimitMax);
            translation = ExchangeArrayFromAxisConnection(translation, converted.translateConnectionAxis);
            Vector3 angles = ConvertSingle(head, converted.headRotateCoefficient, converted.headRotateLimitMin, converted.headRotateLimitMax)
                           + ConvertSingle(neck, converted.neckRotateCoefficient, converted.neckRotateLimitMin, converted.neckRotateLimitMax);
            Quaternion rotation = converted.composeType == 0
                ? AxisrotationToQuaternionWithBendRoll(angles * RadiansPerDegree)
                : AxisrotationToQuaternionWithRollBend(angles * RadiansPerDegree);
            Vector3 finalEuler = ExchangeArrayFromAxisConnection(ToEulerRadians(rotation, converted.rotationOrder), converted.rotateConnectionAxis);
            return new HairResult { rotation = ToUnityQuaternion(finalEuler * DegreesPerRadian), position = translation };
        }

        public static float FormatRangeDegree(float value) => value > 180 ? value - 360 : value < -180 ? value + 360 : value;
        public static float SingleCoefficientConversion(float value, float coefficient, float minimum, float maximum)
            => Math.Max(minimum, Math.Min(maximum, value)) * coefficient;
        public static float DualCoefficientConversion(float value, float inner, float outer, float minimum, float maximum)
            => (inner - outer) * Math.Max(minimum, Math.Min(maximum, value));

        // Original 0x657bb7c; integer values are Unity.Mathematics.math.RotationOrder.
        public static Vector3 ExchangeArrayFromAxisConnection(Vector3 v, int order)
        {
            switch (order)
            {
                case 0: return v; case 1: return new Vector3(v.x, v.z, v.y);
                case 2: return new Vector3(v.y, v.x, v.z); case 3: return new Vector3(v.y, v.z, v.x);
                case 4: return new Vector3(v.z, v.x, v.y); case 5: return new Vector3(v.z, v.y, v.x);
                default: throw new ArgumentOutOfRangeException(nameof(order));
            }
        }

        // Original 0x657bc18: Y roll is the supplied Euler y; bend comes from the rotated Y axis.
        public static Vector3 EulerToBendrollYRoll(Vector3 degrees)
        {
            Vector3 direction = Rotate(ToQuaternion(degrees, 2), Vector3.up);
            return new Vector3(degrees.y, 2 * Atan2(direction.z, direction.y + 1) * DegreesPerRadian,
                              -2 * Atan2(direction.x, direction.y + 1) * DegreesPerRadian);
        }

        // Original 0x657c750 uses ToQuaternion(order) for the Y direction but Unity ZXY for residual twist.
        public static Vector3 EulerToBendrollQuaternionInverseYRoll(Vector3 degrees, int order)
        {
            Vector3 direction = Rotate(ToQuaternion(degrees, order), Vector3.up);
            Quaternion swing = FromToRotation(Vector3.up, direction);
            Quaternion residual = Multiply(ToUnityQuaternion(degrees), Inverse(swing));
            residual = Normalize(residual);
            float angle = 2 * Acos(Math.Max(-1, Math.Min(1, residual.w)));
            float sine = Sqrt(Math.Max(0, 1 - residual.w * residual.w));
            Vector3 axis = sine > 1e-7f ? new Vector3(residual.x / sine, residual.y / sine, residual.z / sine) : Vector3.right;
            if (Vector3.Dot(axis, direction) < 0) angle = -angle;
            return new Vector3(angle * DegreesPerRadian, 2 * Atan2(direction.z, direction.y + 1) * DegreesPerRadian,
                              -2 * Atan2(direction.x, direction.y + 1) * DegreesPerRadian);
        }

        // Original 0x657ae84/0x657b418: stereographic bend plus negative X roll.
        public static Quaternion AxisrotationToQuaternionWithBendRoll(Vector3 radians)
        {
            Quaternion bend = BendQuaternion(radians);
            Quaternion roll = ToUnityQuaternion(new Vector3(-radians.x * DegreesPerRadian, 0, 0));
            return Multiply(roll, bend);
        }
        public static Quaternion AxisrotationToQuaternionWithRollBend(Vector3 radians)
        {
            Quaternion bend = BendQuaternion(radians);
            Quaternion roll = ToUnityQuaternion(new Vector3(-radians.x * DegreesPerRadian, 0, 0));
            return Multiply(bend, roll);
        }
        static Quaternion BendQuaternion(Vector3 radians)
        {
            float y = (float)Math.Tan(radians.y * .5f), z = (float)Math.Tan(radians.z * -.5f);
            float scale = 2 / (y * y + z * z + 1);
            return FromToRotation(Vector3.right, new Vector3(scale - 1, scale * z, scale * y));
        }

        // Original 0x657bd88 uses the six extrinsic orders. Default enum=4, Unity Euler=ZXY.
        public static Quaternion ToQuaternion(Vector3 degrees, int order)
        {
            Quaternion x = AxisQuaternion(0, degrees.x), y = AxisQuaternion(1, degrees.y), z = AxisQuaternion(2, degrees.z);
            switch (order)
            {
                case 0: return Multiply(Multiply(z, y), x); case 1: return Multiply(Multiply(y, z), x);
                case 2: return Multiply(Multiply(z, x), y); case 3: return Multiply(Multiply(x, z), y);
                case 4: return Multiply(Multiply(y, x), z); case 5: return Multiply(Multiply(x, y), z);
                default: throw new ArgumentOutOfRangeException(nameof(order));
            }
        }
        public static Quaternion ToUnityQuaternion(Vector3 degrees) => ToQuaternion(degrees, 4);

        // Original 0x657cb30 and ThreeAxisRot 0x657ce64; radians, no Unity native Euler functions.
        public static Vector3 ToEulerRadians(Quaternion q, int order)
        {
            float x = q.x, y = q.y, z = q.z, w = q.w;
            float xx = x*x, yy = y*y, zz = z*z, ww = w*w;
            Vector3 r;
            switch (order)
            {
                case 0:
                    r = ThreeAxisRot(-2*(y*z+w*x), ww-xx-yy+zz, 2*(x*z-w*y), -2*(x*y+w*z), ww+xx-yy-zz);
                    return new Vector3(r.z,r.y,r.x);
                case 1:
                    r = ThreeAxisRot(2*(y*z-w*x), ww-xx+yy-zz, -2*(x*y+w*z), 2*(x*z-w*y), ww+xx-yy-zz);
                    return new Vector3(r.z,r.x,r.y);
                case 2:
                    r = ThreeAxisRot(2*(x*z-w*y), ww-xx-yy+zz, -2*(y*z+w*x), 2*(x*y-w*z), ww-xx+yy-zz);
                    return new Vector3(r.y,r.z,r.x);
                case 3:
                    r = ThreeAxisRot(-2*(x*z+w*y), ww+xx-yy-zz, 2*(x*y-w*z), -2*(y*z+w*x), ww-xx+yy-zz);
                    return new Vector3(r.x,r.z,r.y);
                case 4:
                    r = ThreeAxisRot(-2*(x*y+w*z), ww-xx+yy-zz, 2*(y*z-w*x), -2*(x*z+w*y), ww-xx-yy+zz);
                    return new Vector3(r.y,r.x,r.z);
                case 5:
                    r = ThreeAxisRot(2*(x*y-w*z), ww+xx-yy-zz, -2*(x*z+w*y), 2*(y*z-w*x), ww-xx-yy+zz);
                    return r;
                default: throw new ArgumentOutOfRangeException(nameof(order));
            }
        }

        static Vector3 ThreeAxisRot(float a,float b,float c,float d,float e)
            => new Vector3(-Atan2(d,e), -(float)Math.Asin(c), -Atan2(a,b));
        static Vector3 ConvertSingle(Vector3 angles,Vector3 coefficient,Vector3 min,Vector3 max)
            => new Vector3(SingleCoefficientConversion(angles.x,coefficient.x,min.x,max.x),
                           SingleCoefficientConversion(angles.y,coefficient.y,min.y,max.y),
                           SingleCoefficientConversion(angles.z,coefficient.z,min.z,max.z));
        static void FlipBounds(ref Vector3 min,ref Vector3 max,int i)
        { float previous = min[i]; min[i] = -max[i]; max[i] = -previous; }
        static Quaternion AxisQuaternion(int axis,float degrees)
        { float half=degrees*RadiansPerDegree*.5f, s=(float)Math.Sin(half), c=(float)Math.Cos(half);
          return new Quaternion(axis==0?s:0,axis==1?s:0,axis==2?s:0,c); }
        public static Quaternion Multiply(Quaternion a,Quaternion b) => new Quaternion(
            a.w*b.x+a.x*b.w+a.y*b.z-a.z*b.y, a.w*b.y+a.y*b.w+a.z*b.x-a.x*b.z,
            a.w*b.z+a.z*b.w+a.x*b.y-a.y*b.x, a.w*b.w-a.x*b.x-a.y*b.y-a.z*b.z);
        static Quaternion Inverse(Quaternion q)
        { float inv=1/(q.x*q.x+q.y*q.y+q.z*q.z+q.w*q.w); return new Quaternion(-q.x*inv,-q.y*inv,-q.z*inv,q.w*inv); }
        static Quaternion Normalize(Quaternion q)
        { float inv=1/Sqrt(q.x*q.x+q.y*q.y+q.z*q.z+q.w*q.w); return new Quaternion(q.x*inv,q.y*inv,q.z*inv,q.w*inv); }
        static Vector3 Rotate(Quaternion q,Vector3 v)
        { Vector3 xyz=new Vector3(q.x,q.y,q.z), t=2*Vector3.Cross(xyz,v);return v+q.w*t+Vector3.Cross(xyz,t); }
        static Quaternion FromToRotation(Vector3 a,Vector3 b)
        {
            a=a/Sqrt(Vector3.Dot(a,a));b=b/Sqrt(Vector3.Dot(b,b));float dot=Vector3.Dot(a,b);
            if(dot>=1)return new Quaternion(0,0,0,1);
            if(dot<=-1)throw new InvalidOperationException("Antiparallel Quartz bend requires the original degeneracy branch; refusing an invented axis.");
            Vector3 cross=Vector3.Cross(a,b);float scale=Sqrt((1+dot)*2);
            return new Quaternion(cross.x/scale,cross.y/scale,cross.z/scale,scale*.5f);
        }
        static float Sqrt(float x)=>(float)Math.Sqrt(x);
        static float Atan2(float y,float x)=>(float)Math.Atan2(y,x);
        static float Acos(float x)=>(float)Math.Acos(x);
    }
}
