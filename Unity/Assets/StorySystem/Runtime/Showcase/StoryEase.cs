using System;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Story
{
    internal readonly struct StoryEase
    {
        enum Kind { Linear, OutSine, OutQuad, InOutSine, InSine, InQuad, Authored }

        [Serializable]
        sealed class SerializedCurve
        {
            public AnimationCurve _curve = null;
        }

        readonly Kind kind;
        internal AnimationCurve Curve { get; }

        StoryEase(Kind kind, AnimationCurve curve = null)
        {
            this.kind = kind;
            Curve = curve;
        }

        internal static bool TryRead(JToken token, out StoryEase ease, out string error)
        {
            ease = default;
            error = null;
            if (token == null || token.Type == JTokenType.Null) return true;
            if (token.Type == JTokenType.String)
            {
                var name = (string)token;
                switch (name)
                {
                    case "Linear": return true;
                    case "OutSine": ease = new(Kind.OutSine); return true;
                    case "OutQuad": ease = new(Kind.OutQuad); return true;
                    case "InOutSine": ease = new(Kind.InOutSine); return true;
                    case "InSine": ease = new(Kind.InSine); return true;
                    case "InQuad": ease = new(Kind.InQuad); return true;
                    default: error = $"不支持的缓动名称“{name}”。"; return false;
                }
            }

            if (token is not JObject authored || authored["type"] is not JValue { Value: "AnimationCurve" } ||
                authored["value"] is not JObject payload || payload["_curve"] is not JObject serialized ||
                serialized["m_Curve"] is not JArray { Count: > 0 } keys)
            {
                error = "不支持的缓动格式，预期命名缓动或包含关键帧的 AnimationCurve。";
                return false;
            }

            float previousTime = float.NegativeInfinity;
            for (int i = 0; i < keys.Count; i++)
            {
                if (keys[i] is not JObject key || !IsNumber(key["time"]) || !IsNumber(key["value"]) ||
                    !IsNumber(key["inSlope"]) || !IsNumber(key["outSlope"]) ||
                    !ValidWeights(key) || (float)key["time"] <= previousTime)
                {
                    error = $"AnimationCurve 第 {i + 1} 个关键帧的时间、值、切线或权重无效。";
                    return false;
                }
                previousTime = (float)key["time"];
            }

            // Unity reads the serialized slopes, weights, tangent modes, and wrap modes in their native format.
            AnimationCurve curve;
            try { curve = JsonUtility.FromJson<SerializedCurve>(payload.ToString(Formatting.None))?._curve; }
            catch (ArgumentException failure)
            {
                error = "无法读取 AnimationCurve。 " + failure.Message;
                return false;
            }
            if (curve == null || curve.length != keys.Count)
            {
                error = "Unity 未能完整读取 AnimationCurve 关键帧。";
                return false;
            }
            ease = new(Kind.Authored, curve);
            return true;
        }

        static bool ValidWeights(JObject key)
        {
            var mode = key["weightedMode"];
            if (mode != null && (mode.Type != JTokenType.Integer || (double)mode is < 0 or > 3)) return false;
            var weights = mode == null ? WeightedMode.None : (WeightedMode)(int)mode;
            var input = key["inWeight"];
            var output = key["outWeight"];
            return (input == null ? (weights & WeightedMode.In) == 0 : IsNumber(input)) &&
                (output == null ? (weights & WeightedMode.Out) == 0 : IsNumber(output));
        }

        static bool IsNumber(JToken token) => (token?.Type is JTokenType.Integer or JTokenType.Float) &&
            !float.IsInfinity((float)token) && !float.IsNaN((float)token);

        internal float Evaluate(float amount)
        {
            amount = Mathf.Clamp01(amount);
            return kind switch
            {
                Kind.OutSine => Mathf.Sin(amount * Mathf.PI / 2),
                Kind.OutQuad => amount * (2 - amount),
                Kind.InOutSine => (1 - Mathf.Cos(amount * Mathf.PI)) / 2,
                Kind.InSine => 1 - Mathf.Cos(amount * Mathf.PI / 2),
                Kind.InQuad => amount * amount,
                Kind.Authored => Curve.Evaluate(amount),
                _ => amount
            };
        }
    }
}
