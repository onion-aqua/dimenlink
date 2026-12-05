using System;
using System.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Facial layers run once after the authored pose, preserving expressions and outline parity.</summary>
    [DefaultExecutionOrder(200)]
    public sealed class ShowcaseFaceDetailPlayer : MonoBehaviour
    {
        public float BlinkWeight {get;private set;}
        public float SpeechBlend {get;private set;}
        public int BlinkCount {get;private set;}
        public float ViewYaw {get;private set;}
        public float ViewPitch {get;private set;}
        public bool IsReady {get;private set;}
        internal SkinnedMeshRenderer FaceSurface => faces[0];
        internal float SpeechMouthWeight => IsReady ? faces[0].GetBlendShapeWeight(openIndex) : 0;
        ShowcaseFaceDetailProfile profile;ShowcaseReactionPlayer motion;Camera viewCamera;
        SkinnedMeshRenderer[] faces;Transform head;int[] eyes,mouth,correctives;int blinkIndex,openIndex;
        readonly float[] authored=new float[84];float nextBlink,blinkTime=-1,blinkDuration;bool wasReacting;
        float[] callMouthPose;
        float[] callIdleFace, callFaceBeforeRelease;
        bool releasedCallFace;
        int callIdleMouth;
        AudioClip envelopeClip;float[] envelope=Array.Empty<float>();AudioSource envelopeSource;
        readonly float[] streamingSamples = new float[256];
        CallSpeechPose callSpeech;
        CampusActorEyeHighlight eyeHighlight;
        AudioSource wardrobeVoice;
        int wardrobePoseFrame = -1;
        bool capturedWardrobePose, callLayers, capturedMotionPose;

        public void SetPlaybackLevel(float level)
        {
            callSpeech.SetPlaybackLevel(level, Time.unscaledTime);
        }

        public void Initialize(ShowcaseFaceDetailProfile settings,ShowcaseReactionPlayer owner,Camera view)
        {
            if(settings==null||owner==null||view==null)return;
            motion=owner;
            Bind(settings,view);
        }

        internal void InitializeForWardrobe(ShowcaseFaceDetailProfile settings, Camera view, AudioSource voice)
        {
            if (settings == null) return;
            wardrobeVoice = voice;
            Bind(settings,view);
        }

        void Bind(ShowcaseFaceDetailProfile settings, Camera view)
        {
            profile=settings;viewCamera=view;
            if(profile.blinkWeight==null||profile.blinkWeight.length<2)return;
            blinkDuration=profile.blinkWeight.keys[profile.blinkWeight.length-1].time;
            faces=GetComponentsInChildren<SkinnedMeshRenderer>().Where(r=>r.sharedMesh!=null&&r.sharedMesh.blendShapeCount>=108).OrderBy(r=>r.name.StartsWith("Outline_",StringComparison.Ordinal)?1:0).ToArray();
            if(faces.Length==0)return;var mesh=faces[0].sharedMesh;
            blinkIndex=mesh.GetBlendShapeIndex(profile.blinkShape);openIndex=mesh.GetBlendShapeIndex(profile.mouthOpenShape);
            if(blinkIndex<0||openIndex<0)return;
            eyes=Enumerable.Range(0,84).Where(i=>mesh.GetBlendShapeName(i).StartsWith("b_eye.",StringComparison.Ordinal)).ToArray();
            mouth=Enumerable.Range(0,84).Where(i=>mesh.GetBlendShapeName(i).StartsWith("b_mouth.",StringComparison.Ordinal)).ToArray();
            correctives=profile.corrections.Select(c=>mesh.GetBlendShapeIndex(c.shapeName)).ToArray();
            if(correctives.Any(i=>i<84||i>87))return;
            foreach(var face in faces)for(int i=0;i<108;i++)if(face.sharedMesh.GetBlendShapeName(i)!=mesh.GetBlendShapeName(i))return;
            head=GetComponentsInChildren<Transform>().FirstOrDefault(t=>t.name==profile.targetBone);if(head==null)return;
            if (profile.eyeHighlightShapes.Length > 0)
            {
                var highlight = gameObject.AddComponent<CampusActorEyeHighlight>();
                if (highlight.Initialize(faces[0], profile.eyeHighlightShapes)) eyeHighlight = highlight;
                else Destroy(highlight);
            }
            ScheduleBlink();IsReady=true;
        }
        void ScheduleBlink(){nextBlink=Time.unscaledTime+UnityEngine.Random.Range(profile.minBlinkInterval,profile.maxBlinkInterval);}
        public bool RequestBlink()
        {
            if(!IsReady||(!callLayers&&motion?.IsReacting==true)||blinkTime>=0)return false;
            // These authored eye shapes include closed/smiling/winking states; don't fight them.
            int[] closure={20,21,22,23,24,30,31,32,33};
            if(closure.Any(i=>faces[0].GetBlendShapeWeight(i)>45)){ScheduleBlink();return false;}
            blinkTime=0;BlinkCount++;return true;
        }
        void LateUpdate()
        {
            if (!IsReady) return;
            if (motion != null)
            {
                if (!motion.IsReady || !motion.isActiveAndEnabled || motion.PoseEvaluatedFrame != Time.frameCount) return;
            }
            else if (wardrobePoseFrame != Time.frameCount) return;
            bool reacting = !callLayers && motion?.IsReacting == true;
            for(int i=0;i<84;i++)authored[i]=faces[0].GetBlendShapeWeight(i);
            capturedWardrobePose = motion == null;
            capturedMotionPose = callLayers || motion?.IsStoryPerformance == true;
            bool hold = motion?.IsStoryPerformance == true && motion.IsStoryPaused;
            if(reacting){blinkTime=-1;BlinkWeight=0;if(!wasReacting)ScheduleBlink();}
            else if (!hold) {
                if(wasReacting)ScheduleBlink();
                if(blinkTime<0&&Time.unscaledTime>=nextBlink)RequestBlink();
                if(blinkTime>=0) {
                    blinkTime+=Time.unscaledDeltaTime;BlinkWeight=Mathf.Clamp01(profile.blinkWeight.Evaluate(blinkTime));
                    if(blinkTime>=blinkDuration){blinkTime=-1;BlinkWeight=0;ScheduleBlink();}
                }
            }
            wasReacting=reacting;
            if(BlinkWeight>0)foreach(int i in eyes)Set(i,ShowcaseFaceMath.BlendWeight(authored[i],i==blinkIndex?100:0,BlinkWeight));
            float energy=ReadEnergy(motion != null ? motion.ActiveSpeechSource : wardrobeVoice);
            if (callLayers)
            {
                callSpeech.Update(energy, Time.unscaledTime, Time.unscaledDeltaTime);
                SpeechBlend = callSpeech.Opening;
            }
            else if (!hold) SpeechBlend=ShowcaseFaceMath.Smooth(SpeechBlend,energy,Time.unscaledDeltaTime);
            if(SpeechBlend<.0001f)SpeechBlend=0;
            if (callMouthPose != null)
            {
                foreach (int index in mouth) callMouthPose[index] = authored[index];
                motion.Emotions.BlendCallMouth(callMouthPose, mouth, callIdleMouth);
            }
            var mouthPose = callMouthPose ?? authored;
            foreach (int index in mouth)
                Set(index, callLayers ? callSpeech.MouthWeight(mouthPose[index], index == openIndex)
                    : ShowcaseFaceMath.BlendWeight(mouthPose[index], index == openIndex ? 100 : 0,
                        SpeechBlend * profile.speechMaxBlend));
            ApplyViewCorrection();
            eyeHighlight?.ApplyPose();
        }

        internal void RestoreWardrobePose()
        {
            if (!capturedWardrobePose) return;
            foreach (int index in eyes) Set(index, authored[index]);
            foreach (int index in mouth) Set(index, authored[index]);
            capturedWardrobePose = false;
        }

        internal void EnableCallLayers()
        {
            callLayers = true;
            callIdleFace = new float[authored.Length];
            callFaceBeforeRelease = new float[authored.Length];
            motion.ReapplyAuthoredPose();
            if (profile.characterId != "fktn" || motion.Emotions == null) return;
            var mesh = faces[0].sharedMesh;
            callIdleMouth = mesh.GetBlendShapeIndex("b_mouth.mouth_016");
            if (callIdleMouth >= 0 && motion.Emotions.EnableKotoneCallMouth(mesh))
                callMouthPose = new float[authored.Length];
        }

        internal void ApplyCallMotionFace(float release)
        {
            if (callIdleFace == null) return;
            if (!motion.IsCallMotionPlaying)
            {
                for (int i = 0; i < callIdleFace.Length; i++) callIdleFace[i] = faces[0].GetBlendShapeWeight(i);
                return;
            }
            if (release <= 0) return;
            for (int i = 0; i < callIdleFace.Length; i++)
            {
                float weight = faces[0].GetBlendShapeWeight(i);
                callFaceBeforeRelease[i] = weight;
                Set(i, Mathf.Lerp(weight, callIdleFace[i], release));
            }
            releasedCallFace = true;
        }

        internal void RestoreCallMotionFace()
        {
            if (!releasedCallFace) return;
            for (int i = 0; i < callFaceBeforeRelease.Length; i++) Set(i, callFaceBeforeRelease[i]);
            releasedCallFace = false;
        }

        internal void RestoreMotionPose()
        {
            if (!capturedMotionPose) return;
            foreach (int index in eyes) Set(index, authored[index]);
            foreach (int index in mouth) Set(index, authored[index]);
            capturedMotionPose = false;
        }

        internal void MarkWardrobePoseEvaluated() => wardrobePoseFrame = Time.frameCount;
        float ReadEnergy(AudioSource source)
        {
            if(source==null||!source.isPlaying||source.clip==null||source.mute||source.volume<=0||AudioListener.pause)return 0;
            if (motion?.IsStoryPerformance == true && motion.StoryVoiceIsStreaming)
            {
                source.GetOutputData(streamingSamples, 0);
                float squared = 0f;
                foreach (float sample in streamingSamples) squared += sample * sample;
                return Mathf.Clamp01((Mathf.Sqrt(squared / streamingSamples.Length) - .008f) * 18f);
            }
            var clip=source.clip;
            // A clip may start loading asynchronously; retry once it is ready rather than caching an empty envelope.
            if(clip.loadState!=AudioDataLoadState.Loaded)return 0;
            if(clip!=envelopeClip||source!=envelopeSource) {
                envelopeClip=clip;envelopeSource=source;envelope=Array.Empty<float>();
                // Bounded read for the short recorded lines and current TTS clip; never retain old clips.
                if((long)clip.samples*clip.channels>16000000)return 0;
                var samples=new float[clip.samples*clip.channels];if(clip.GetData(samples,0))envelope=ShowcaseFaceMath.Envelope(samples,clip.channels,clip.frequency);
            }
            if(envelope.Length==0)return 0;
            float frame=source.timeSamples/(float)Mathf.Max(1,clip.frequency/60);int i=Mathf.Clamp((int)frame,0,envelope.Length-1);
            return Mathf.Lerp(envelope[i],envelope[Math.Min(i+1,envelope.Length-1)],frame-i);
        }
        void ApplyViewCorrection()
        {
            if (viewCamera == null) return;
            var direction=head.InverseTransformDirection(viewCamera.transform.position-head.position);
            ViewYaw=Mathf.Atan2(direction.x,direction.z)*Mathf.Rad2Deg;
            ViewPitch=Mathf.Atan2(direction.y,Mathf.Sqrt(direction.x*direction.x+direction.z*direction.z))*Mathf.Rad2Deg;
            for(int i=0;i<correctives.Length;i++) {
                var c=profile.corrections[i];float angle=c.input=="pitch"?ViewPitch:c.input=="absYaw"?Mathf.Abs(ViewYaw):ViewYaw;
                Set(correctives[i],profile.enableViewCorrection?100*Mathf.Clamp01(c.weight.Evaluate(angle)):0);
            }
        }
        void Set(int index,float value){foreach(var face in faces)if(face!=null)face.SetBlendShapeWeight(index,value);}
        public void ResetLiveLayers()
        {
            callSpeech = default;
            BlinkWeight=SpeechBlend=0;blinkTime=-1;wasReacting=false;
            eyeHighlight?.ResetPose();
            if(IsReady){ScheduleBlink();foreach(int index in correctives)Set(index,0);}
        }
        void OnDisable(){if(motion!=null)motion.ReapplyAuthoredPose();else RestoreWardrobePose();ResetLiveLayers();}
        void OnDestroy(){envelopeClip=null;envelopeSource=null;envelope=Array.Empty<float>();}
    }
}
