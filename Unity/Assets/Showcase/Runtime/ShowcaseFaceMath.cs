using System;

namespace Campus.Showcase
{
    public static class ShowcaseFaceMath
    {
        static bool IsFinite(float value)=>!float.IsNaN(value)&&!float.IsInfinity(value);
        public static float Clamp01(float value)=>!IsFinite(value)?0:Math.Max(0,Math.Min(1,value));
        public static float Smooth(float current,float target,float deltaSeconds,float attack=.035f,float release=.075f)
        {
            current=Clamp01(current);target=Clamp01(target);
            if(!IsFinite(deltaSeconds)||deltaSeconds<=0)return current;
            bool opening=target>current;
            float tau=opening?attack:release;
            if(!IsFinite(tau))tau=opening?.035f:.075f;
            return current+(target-current)*(1-(float)Math.Exp(-Math.Min(deltaSeconds,1)/Math.Max(.001f,tau)));
        }
        // Convex interpolation, never add a full open mouth on top of a full expression.
        public static float BlendWeight(float authored,float target,float blend)
        {
            if(!IsFinite(authored))authored=0;
            if(!IsFinite(target))target=authored;
            // Double intermediates also keep extreme finite inputs from overflowing before clamping.
            return (float)Math.Max(0,Math.Min(100,authored+((double)target-authored)*Clamp01(blend)));
        }
        public static float[] Envelope(float[] samples,int channels,int frequency,int windowsPerSecond=60)
        {
            if(samples==null||channels<1||frequency<1||windowsPerSecond<1||samples.Length==0)return Array.Empty<float>();
            int frames=samples.Length/channels;
            if(frames==0)return Array.Empty<float>();
            int hop=Math.Max(1,frequency/windowsPerSecond),count=1+(frames-1)/hop;
            var result=new float[count];
            for(int window=0;window<count;window++) {
                int firstFrame=window*hop;
                // Ignore a trailing incomplete channel frame and avoid overflowing the final window bound.
                int begin=firstFrame*channels,end=(firstFrame+Math.Min(hop,frames-firstFrame))*channels;double sum=0;
                for(int i=begin;i<end;i++){double value=samples[i];if(!double.IsNaN(value)&&!double.IsInfinity(value))sum+=value*value;}
                result[window]=(float)Math.Sqrt(sum/Math.Max(1,end-begin));
            }
            var sorted=(float[])result.Clone();Array.Sort(sorted);float scale=Math.Max(.035f,sorted[Math.Min(count-1,(int)(count*.85f))]*1.25f);
            for(int i=0;i<count;i++)result[i]=Clamp01((result[i]-.008f)/scale);
            return result;
        }
    }

    internal struct CallSpeechPose
    {
        float playbackLevel, playbackUntil, voicedUntil;
        float opening, influence;

        internal float Opening => opening;

        internal void SetPlaybackLevel(float level, float now)
        {
            playbackLevel = ShowcaseFaceMath.Clamp01(level);
            playbackUntil = now + .18f;
        }

        internal void Update(float localEnergy, float now, float deltaTime)
        {
            // The Android meter reports raw RMS while Unity's clip envelope is already normalized.
            float remoteEnergy = now < playbackUntil ? ShowcaseFaceMath.Clamp01((playbackLevel - .008f) * 7f) : 0;
            float energy = Math.Max(localEnergy, remoteEnergy);
            if (energy > .03f) voicedUntil = now + .17f;
            opening = ShowcaseFaceMath.Smooth(opening, (float)Math.Sqrt(energy), deltaTime, .024f, .040f);
            influence = ShowcaseFaceMath.Smooth(influence, now < voicedUntil ? 1f : 0f, deltaTime, .034f, .085f);
        }

        internal float MouthWeight(float expression, bool isOpenShape) =>
            ShowcaseFaceMath.BlendWeight(expression, isOpenShape ? opening * 100f : 0, influence * .84f);
    }
}
