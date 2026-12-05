using System;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Source facial curves and explicit showcase adaptation controls.</summary>
    [CreateAssetMenu(menuName="Campus/Character Face Details")]
    public sealed class ShowcaseFaceDetailProfile : ScriptableObject
    {
        public string characterId;
        public string targetBone="Head_Face";
        public string blinkShape="b_eye.eye_001";
        public string mouthOpenShape="b_mouth.mouth_001";
        public AnimationCurve blinkWeight=new AnimationCurve();
        public float minBlinkInterval=3.5f;
        public float maxBlinkInterval=5.5f;
        [Range(0,1)] public float speechMaxBlend=.5f;
        public bool enableViewCorrection=true;
        public Correction[] corrections=Array.Empty<Correction>();
        public EyeHighlightShape[] eyeHighlightShapes = Array.Empty<EyeHighlightShape>();
        public string sourceBlinkMotion;
        public bool originalAngleAlgorithmRecovered;

        [Serializable] public sealed class Correction
        {
            public string shapeName;
            public string input;
            public AnimationCurve weight=new AnimationCurve();
        }

        [Serializable] public struct EyeHighlightShape
        {
            public string shapeName;
            public float coefficient;
        }
    }
}
