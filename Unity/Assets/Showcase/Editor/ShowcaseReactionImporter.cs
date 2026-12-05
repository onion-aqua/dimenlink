using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Campus.Story;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

namespace Campus.Showcase.Editor
{
    /// <summary>Retargets original native Humanoid clips onto each recovered rig and bakes portable Generic curves.</summary>
    public static class ShowcaseReactionImporter
    {
        const string SourceRoot="Assets/ShowcaseInteractionSource";
        const string GeneratedRoot="Assets/ShowcaseGenerated/Interactions";
        const string ProfileRoot="Assets/Resources/Showcase/Interactions";
        const string SharedReaction="mot_all_chr_cmmn_yes-001_in";
        const int SampleRate=30;

        [MenuItem("Campus/Import Original Click Reactions")]
        public static void ImportAll() => Import(null);

        internal static void Import(string outfit)
        {
            var manifest=JObject.Parse(File.ReadAllText(SourceRoot+"/manifest.json"));
            if((int?)manifest["schema"]!=1)throw new InvalidDataException("Unsupported interaction source schema.");
            var motions=((JArray)manifest["motions"]).Cast<JObject>().ToDictionary(m=>(string)m["id"]);
            var selections=((JArray)manifest["characters"]).Cast<JObject>().ToDictionary(m=>(string)m["character_id"]);
            var voices=((JArray)manifest["voices"]).Cast<JObject>().ToArray();
            var catalog=JsonUtility.FromJson<ShowcaseCharacterImporter.RuntimeCatalog>(File.ReadAllText("Assets/Resources/Showcase/catalog.json"));
            if (outfit != null) voices = voices.Where(v => (string)v["character_id"] == outfit.Split('-')[0]).ToArray();
            Directory.CreateDirectory(GeneratedRoot);Directory.CreateDirectory(ProfileRoot);AssetDatabase.Refresh();ConfigureVoices(voices);
            var reports=new List<object>();var errors=new List<string>();
            foreach(var entry in catalog.entries.Where(entry => outfit == null || entry.id == outfit))
            {
                string character=entry.id.Split('-')[0];
                try
                {
                    if(!selections.TryGetValue(character,out var selection))throw new InvalidDataException("Missing selection: "+character);
                    var prefab=AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/"+entry.resourcePath+".prefab");
                    if(prefab==null)throw new InvalidDataException("Missing character prefab: "+entry.resourcePath);
                    var characterSource=JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(File.ReadAllText("Assets/ShowcaseSource/Characters/"+entry.id+"/character.json"));
                    var root=UnityEngine.Object.Instantiate(prefab);root.name=entry.id+"_ReactionBake";root.hideFlags=HideFlags.HideAndDontSave;
                    try
                    {
                        using(var rig=new BakeRig(root,characterSource))
                        {
                            string folder=GeneratedRoot+"/"+character;Directory.CreateDirectory(folder);AssetDatabase.Refresh();
                            string idleId=(string)selection["idle"];
                            bool idleFromShared=string.IsNullOrEmpty(idleId);if(idleFromShared)idleId=SharedReaction;
                            var idle=Bake(rig,motions[idleId],true,idleFromShared,character+"_Idle");
                            var idleAsset=SaveAsset(idle.Clip,folder+"/idle.anim");
                            var selected=((JArray)selection["reactions"]).Values<string>().Take(2).ToArray();
                            bool shared=selected.Length==0;if(shared)selected=new[]{SharedReaction};
                            var reactions=new List<ShowcaseReactionProfile.Reaction>();var motionReports=new List<object>();
                            foreach(var id in selected)
                            {
                                var baked=Bake(rig,motions[id],false,false,character+"_"+id);
                                var asset=SaveAsset(baked.Clip,folder+"/"+id+".anim");
                                reactions.Add(new ShowcaseReactionProfile.Reaction{sourceMotionId=id,sharedOriginalMotion=shared,clip=asset});
                                motionReports.Add(new{sourceMotionId=id,sharedOriginalMotion=shared,sourceSha256=(string)motions[id]["source_sha256"],clip=AssetDatabase.GetAssetPath(asset),duration=asset.length,samples=baked.Samples,boneBindings=baked.BoneCount,curveBindings=baked.CurveCount,faceRenderers=baked.FaceRenderers,faceShapeBindings=baked.FaceBindings,maxLocalPositionDelta=baked.MaxPositionDelta,maxBoneRotationDegrees=baked.MaxRotationDelta,maxFaceWeightDelta=baked.MaxFaceDelta});
                            }
                            var selectedVoices=voices.Where(v=>(string)v["character_id"]==character).ToArray();
                            var profile=ScriptableObject.CreateInstance<ShowcaseReactionProfile>();profile.name=character+"_OriginalReactions";profile.characterId=character;profile.idle=idleAsset;profile.reactions=reactions.ToArray();
                            profile.voices=selectedVoices.Select(v=>AssetDatabase.LoadAssetAtPath<AudioClip>(SourcePath((string)v["file"]))).ToArray();
                            if(profile.voices.Any(v=>v==null))throw new InvalidDataException("Audio import missing for "+character);
                            profile.voiceSourceIds=selectedVoices.Select(v=>(string)v["source_id"]).ToArray();profile.voiceCategory=string.Join(",",selectedVoices.Select(v=>(string)v["category"]).Distinct());
                            // Numeric source shape names have no verified A/O semantics. Do not invent a lip-sync mapping.
                            var existing=AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>(ProfileRoot+"/"+character+".asset");
                            profile.mouthOpenShape=existing!=null?existing.mouthOpenShape:"";
                            SaveAsset(profile,ProfileRoot+"/"+character+".asset");
                            reports.Add(new{characterId=character,outfitId=entry.id,avatarValid=rig.Avatar.isValid,avatarHuman=rig.Avatar.isHuman,humanBones=rig.HumanBoneCount,bones=rig.Bones.Length,idleSource=idleId,idleFromSharedFirstFrame=idleFromShared,idleFaceBindings=idle.FaceBindings,voiceCount=profile.voices.Length,voiceCategory=profile.voiceCategory,voiceCharacterMatched=selectedVoices.All(v=>(bool)v["character_matched"]),originalMotionVoicePairingVerified=false,reactions=motionReports});
                        }
                    }
                    finally{UnityEngine.Object.DestroyImmediate(root);}
                }
                catch(Exception e){errors.Add(character+": "+e.GetType().Name+": "+e.Message);}
            }
            AssetDatabase.SaveAssets();AssetDatabase.Refresh();Directory.CreateDirectory("BuildReports");
            File.WriteAllText("BuildReports/interaction-import" + ShowcaseCharacterImporter.ReportSuffix(outfit) + ".json",JsonConvert.SerializeObject(new{schema=1,source="Recovered original game AnimationClip and same-character audio",sampleRate=SampleRate,profiles=reports.Count,characters=reports,errors,faceCorrectiveSlotsUntouched="84..107",rootTransformAnimated=false},Formatting.Indented),new UTF8Encoding(false));
            if(errors.Count>0)throw new InvalidOperationException("Interaction import failed: "+string.Join("; ",errors));
            if(File.Exists(SourceRoot+"/Idle/manifest.json")) ImportIdles(outfit);
            if (File.Exists(SourceRoot + "/VideoCall/manifest.json")) ImportVideoCallReactions(outfit);
            ImportDialogueTaps(outfit);
            Debug.Log("CAMPUS_REACTION_IMPORT profiles="+reports.Count+" sourceVoices="+voices.Length+" errors=0");
        }

        [MenuItem("Campus/Import Dialogue Tap Reactions")]
        public static void ImportDialogueTaps() => ImportDialogueTaps(null);

        static void ImportDialogueTaps(string outfit)
        {
            var characters = JArray.Parse(File.ReadAllText(SourceRoot + "/dialogue-taps.json"));
            var registry = StoryAssetRegistry.LoadDefault();
            var voices = new Dictionary<string, AudioClip>(StringComparer.Ordinal);
            var updates = new List<(ShowcaseReactionProfile Profile, ShowcaseReactionProfile.DialogueTap[] Taps)>();
            foreach (var character in characters.Where(row => outfit == null || (string)row["outfitId"] == outfit))
            {
                string id = (string)character["characterId"];
                string bindingOutfit = (string)character["outfitId"];
                var profile = AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>($"{ProfileRoot}/{id}.asset");
                if (profile == null) throw new InvalidDataException($"Missing interaction profile for {id}.");
                var taps = ((JArray)character["reactions"]).Select(row =>
                {
                    string motion = (string)row["motionId"];
                    string face = (string)row["faceId"] ?? motion;
                    var voiceFile = (string)row["voiceFile"];
                    if (voiceFile != null && !voices.ContainsKey(voiceFile))
                        voices.Add(voiceFile, ConfigureVoice(SourcePath(voiceFile)));
                    return new ShowcaseReactionProfile.DialogueTap
                    {
                        response = (string)row["response"],
                        motionId = motion,
                        body = Animation("body_motion", motion),
                        face = Animation("face_motion", face),
                        voice = voiceFile == null ? null : voices[voiceFile],
                    };
                }).ToArray();
                updates.Add((profile, taps));

                AnimationClip Animation(string type, string source)
                {
                    if (registry.TryResolve(type, source, null, id, bindingOutfit, out var asset, out var reason) &&
                        asset.Asset is AnimationClip clip) return clip;
                    throw new InvalidDataException($"{bindingOutfit}/{source}: {reason ?? "AnimationClip missing."}");
                }
            }
            foreach (var update in updates)
            {
                update.Profile.dialogueTaps = update.Taps;
                EditorUtility.SetDirty(update.Profile);
            }
            AssetDatabase.SaveAssets();
            Debug.Log($"DIALOGUE_TAP_IMPORT profiles={updates.Count} pairs={updates.Sum(update => update.Taps.Length)} voices={voices.Count}");
        }

        [MenuItem("Campus/Import Original Video Call Reactions")]
        public static void ImportVideoCallReactions() => ImportVideoCallReactions(null);

        static void ImportVideoCallReactions(string selectedOutfit)
        {
            var motions = JArray.Parse(File.ReadAllText(SourceRoot + "/VideoCall/manifest.json")).Cast<JObject>();
            foreach (var group in motions.Where(motion => selectedOutfit == null || (string)motion["outfit"] == selectedOutfit)
                        .GroupBy(motion => (string)motion["outfit"]))
            {
                string outfit = group.Key;
                string character = outfit.Split('-')[0];
                var prefab = Resources.Load<GameObject>("Showcase/Characters/" + outfit);
                var model = UnityEngine.Object.Instantiate(prefab);
                var profile = Resources.Load<ShowcaseReactionProfile>("Showcase/Interactions/" + character);
                try
                {
                    var source = JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(
                        File.ReadAllText("Assets/ShowcaseSource/Characters/" + outfit + "/character.json"));
                    using var rig = new BakeRig(model, source);
                    var imported = new List<ShowcaseReactionProfile.Reaction>();
                    foreach (var motion in group)
                    {
                        string id = (string)motion["id"];
                        var baked = Bake(rig, motion, false, false, character + "_" + id);
                        var clip = SaveAsset(baked.Clip, GeneratedRoot + "/" + character + "/" + id + ".anim");
                        imported.Add(new ShowcaseReactionProfile.Reaction {
                            sourceMotionId = id,
                            sharedOriginalMotion = id.Contains("_cmmn_", StringComparison.Ordinal),
                            clip = clip,
                            displayName = (string)motion["name"],
                            description = (string)motion["description"],
                        });
                    }
                    profile.videoCallReactions = imported.ToArray();
                    EditorUtility.SetDirty(profile);
                }
                finally { UnityEngine.Object.DestroyImmediate(model); }
            }
            AssetDatabase.SaveAssets();
        }

        [MenuItem("Campus/Import Original Idle Loops")]
        public static void ImportOriginalIdles() => ImportIdles(null);

        static void ImportIdles(string outfit)
        {
            if(EditorApplication.isPlaying)throw new InvalidOperationException("Stop Play Mode before importing idle loops.");
            var manifest=JObject.Parse(File.ReadAllText(SourceRoot+"/manifest.json"));
            var idleManifest=JObject.Parse(File.ReadAllText(SourceRoot+"/Idle/manifest.json"));
            var motions=((JArray)manifest["motions"]).Cast<JObject>().ToDictionary(m=>(string)m["id"]);
            var selections=((JArray)manifest["characters"]).Cast<JObject>().ToDictionary(m=>(string)m["character_id"]);
            var catalog=JsonUtility.FromJson<ShowcaseCharacterImporter.RuntimeCatalog>(File.ReadAllText("Assets/Resources/Showcase/catalog.json"));
            const string loopName="mot_all_chr_cmn_idle-001-add_lp_b";
            var loopBundle=AssetBundle.LoadFromFile(Path.GetFullPath(SourcePath((string)idleManifest["bundle"])));
            if(loopBundle==null)throw new InvalidDataException("Original idle-loop bundle unavailable");
            var rows=new List<object>();
            try {
                var loop=loopBundle.LoadAsset<AnimationClip>(loopName);
                if(loop==null||!loop.humanMotion||loop.length<2)throw new InvalidDataException("Expected original animated Humanoid idle loop");
                foreach(var entry in catalog.entries.Where(entry => outfit == null || entry.id == outfit)) {
                    string character=entry.id.Split('-')[0];var selection=selections[character];
                    string poseId=(string)selection["idle"];bool shared=string.IsNullOrEmpty(poseId);if(shared)poseId=SharedReaction;
                    var motion=motions[poseId];
                    var poseBundle=AssetBundle.LoadFromFile(Path.GetFullPath(SourcePath((string)motion["bundle"])));
                    if(poseBundle==null)throw new InvalidDataException("Original idle pose unavailable: "+poseId);
                    var root=UnityEngine.Object.Instantiate(AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/"+entry.resourcePath+".prefab"));
                    root.hideFlags=HideFlags.HideAndDontSave;
                    try { using(var rig=new BakeRig(root,JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(File.ReadAllText("Assets/ShowcaseSource/Characters/"+entry.id+"/character.json")))) {
                        var body=((JArray)motion["clips"]).Cast<JObject>().Single(c=>(string)c["kind"]=="body");
                        var pose=poseBundle.LoadAsset<AnimationClip>((string)body["name"]);
                        if(pose==null||!pose.humanMotion)throw new InvalidDataException("Original idle base pose is not Humanoid");
                        string folder=GeneratedRoot+"/"+character;
                        var facePose=AssetDatabase.LoadAssetAtPath<AnimationClip>(folder+"/idle.anim");
                        var baked=BakeLayeredIdle(rig,pose,loop,facePose,character+"_OriginalIdleLoop");
                        var saved=SaveAsset(baked.Clip,folder+"/original-idle-loop.anim");
                        var profile=AssetDatabase.LoadAssetAtPath<ShowcaseReactionProfile>(ProfileRoot+"/"+character+".asset");
                        if(profile==null)throw new InvalidDataException("Reaction profile missing: "+character);
                        profile.idle=saved;profile.idleSourceId=poseId+" + "+loopName;profile.idleSourceKind="original-pose-plus-original-additive-loop";
                        profile.idleLoop=true;profile.idlePlaybackSpeed=1;
                        EditorUtility.SetDirty(profile);
                        rows.Add(new {character,outfitId=entry.id,poseId,sharedBasePose=shared,loopName,sourceBundleSha256=(string)idleManifest["sourceBundleSha256"],
                            poseSourceSha256=(string)motion["source_sha256"],clip=AssetDatabase.GetAssetPath(saved),duration=saved.length,baked.Samples,baked.BoneCount,baked.CurveCount,baked.FaceBindings,
                            baked.MaxRotationDelta,baked.MaxPositionDelta,baked.MaxIdleReferenceRotationDelta,baked.MaxIdleReferencePositionDelta,baked.IdleSeamAngle,baked.IdleSeamPositionDelta,rootAnimated=false,layerAdditive=true});
                    }}finally {UnityEngine.Object.DestroyImmediate(root);poseBundle.Unload(true);}
                }
            }finally {loopBundle.Unload(true);}
            AssetDatabase.SaveAssets();Directory.CreateDirectory("BuildReports/OriginalIdle");
            File.WriteAllText("BuildReports/OriginalIdle/import" + ShowcaseCharacterImporter.ReportSuffix(outfit) + ".json",JsonConvert.SerializeObject(new {schema=1,characters=rows,sourceLoop=loopName,sourceKind="Recovered original shared additive idle layered over each original character pose",rootAnimated=false},Formatting.Indented));
            Debug.Log("ORIGINAL_IDLE_IMPORTED characters="+rows.Count);
        }

        static BakeResult BakeLayeredIdle(BakeRig rig,AnimationClip pose,AnimationClip loop,AnimationClip facePose,string name)
        {
            rig.RestoreRest();var graph=PlayableGraph.Create("Original layered idle bake");graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
            try {
                var basis=AnimationClipPlayable.Create(graph,pose);basis.SetSpeed(0);basis.SetApplyFootIK(false);basis.SetApplyPlayableIK(false);
                var breathing=AnimationClipPlayable.Create(graph,loop);breathing.SetSpeed(0);breathing.SetApplyFootIK(false);breathing.SetApplyPlayableIK(false);
                var layers=AnimationLayerMixerPlayable.Create(graph,2);graph.Connect(basis,0,layers,0);layers.SetInputWeight(0,1);
                graph.Connect(breathing,0,layers,1);layers.SetInputWeight(1,1);layers.SetLayerAdditive(1,true);
                var output=AnimationPlayableOutput.Create(graph,"Original idle pose plus loop",rig.Animator);output.SetSourcePlayable(layers);graph.Play();
                int count=Mathf.RoundToInt(loop.length*SampleRate)+1;var times=Enumerable.Range(0,count).Select(i=>loop.length*i/(count-1)).ToArray();
                var positions=rig.Bones.Select(_=>new Vector3[count]).ToArray();var rotations=rig.Bones.Select(_=>new Quaternion[count]).ToArray();var scales=rig.Bones.Select(_=>new Vector3[count]).ToArray();
                var result=new BakeResult{Samples=count,BoneCount=rig.Bones.Length};
                layers.SetInputWeight(1,0);basis.SetTime(0);graph.Evaluate(0);
                var referenceRotations=rig.Bones.Select(t=>t.localRotation).ToArray();var referencePositions=rig.Bones.Select(t=>t.localPosition).ToArray();
                layers.SetInputWeight(1,1);
                for(int i=0;i<count;i++) {
                    basis.SetTime(0);breathing.SetTime(times[i]);graph.Evaluate(0);
                    rig.Root.transform.SetLocalPositionAndRotation(Vector3.zero,Quaternion.identity);rig.Root.transform.localScale=Vector3.one;
                    for(int b=0;b<rig.Bones.Length;b++) {var t=rig.Bones[b];var q=t.localRotation;
                        if(i>0&&Quaternion.Dot(q,rotations[b][i-1])<0)q=new Quaternion(-q.x,-q.y,-q.z,-q.w);
                        positions[b][i]=t.localPosition;rotations[b][i]=q;scales[b][i]=t.localScale;
                        if(i==0){result.MaxIdleReferenceRotationDelta=Mathf.Max(result.MaxIdleReferenceRotationDelta,Quaternion.Angle(referenceRotations[b],q));result.MaxIdleReferencePositionDelta=Mathf.Max(result.MaxIdleReferencePositionDelta,Vector3.Distance(referencePositions[b],t.localPosition));}
                        if(i>0){result.MaxPositionDelta=Mathf.Max(result.MaxPositionDelta,Vector3.Distance(positions[b][0],positions[b][i]));result.MaxRotationDelta=Mathf.Max(result.MaxRotationDelta,Quaternion.Angle(rotations[b][0],q));}
                    }
                }
                for(int b=0;b<rig.Bones.Length;b++){result.IdleSeamAngle=Mathf.Max(result.IdleSeamAngle,Quaternion.Angle(rotations[b][0],rotations[b][count-1]));result.IdleSeamPositionDelta=Mathf.Max(result.IdleSeamPositionDelta,Vector3.Distance(positions[b][0],positions[b][count-1]));}
                if(result.MaxIdleReferenceRotationDelta>35||result.MaxIdleReferencePositionDelta>.05f||result.MaxRotationDelta<.01f)
                    throw new InvalidDataException("Original idle additive reference changed the authored base pose or produced no motion: "+name);
                var clip=new AnimationClip{name=name,frameRate=SampleRate};var bindings=new List<EditorCurveBinding>();var curves=new List<AnimationCurve>();
                for(int b=0;b<rig.Bones.Length;b++) {
                    string path=AnimationUtility.CalculateTransformPath(rig.Bones[b],rig.Root.transform);if(path=="Root_Body")continue;
                    if(path.StartsWith("Root_Body/",StringComparison.Ordinal))path="Skeleton/"+path.Substring("Root_Body/".Length);
                    foreach(var channel in new[]{"x","y","z"}) {int component=channel=="x"?0:channel=="y"?1:2;
                        Add(bindings,curves,path,typeof(Transform),"m_LocalPosition."+channel,times,positions[b].Select(v=>v[component]).ToArray());
                        Add(bindings,curves,path,typeof(Transform),"m_LocalScale."+channel,times,scales[b].Select(v=>v[component]).ToArray());
                    }
                    foreach(var channel in new[]{"x","y","z","w"}) {int component=channel=="x"?0:channel=="y"?1:channel=="z"?2:3;
                        Add(bindings,curves,path,typeof(Transform),"m_LocalRotation."+channel,times,rotations[b].Select(q=>q[component]).ToArray());
                    }
                }
                if(facePose!=null)foreach(var binding in AnimationUtility.GetCurveBindings(facePose).Where(b=>b.type==typeof(SkinnedMeshRenderer))) {
                    float value=AnimationUtility.GetEditorCurve(facePose,binding).Evaluate(0);bindings.Add(binding);curves.Add(AnimationCurve.Constant(0,loop.length,value));result.FaceBindings++;
                }
                AnimationUtility.SetEditorCurves(clip,bindings.ToArray(),curves.ToArray());clip.EnsureQuaternionContinuity();
                var settings=AnimationUtility.GetAnimationClipSettings(clip);settings.loopTime=true;settings.startTime=0;settings.stopTime=loop.length;settings.keepOriginalOrientation=settings.keepOriginalPositionXZ=settings.keepOriginalPositionY=true;AnimationUtility.SetAnimationClipSettings(clip,settings);
                result.Clip=clip;result.CurveCount=bindings.Count;return result;
            }finally {graph.Destroy();}
        }

        static string SourcePath(string path)
        {
            if(string.IsNullOrEmpty(path)||Path.IsPathRooted(path)||path.Split('/','\\').Contains(".."))throw new InvalidDataException("Interaction source path must stay relative.");
            return SourceRoot+"/"+path.Replace('\\','/');
        }
        static void ConfigureVoices(IEnumerable<JObject> voices)
        {
            foreach (var voice in voices) ConfigureVoice(SourcePath((string)voice["file"]));
        }

        static AudioClip ConfigureVoice(string path)
        {
            var importer = AssetImporter.GetAtPath(path) as AudioImporter;
            if (importer == null) throw new InvalidDataException($"Missing audio importer: {path}");
            importer.forceToMono = true;
            importer.loadInBackground = false;
            var settings = importer.defaultSampleSettings;
            settings.compressionFormat = AudioCompressionFormat.Vorbis;
            settings.quality = .7f;
            settings.loadType = AudioClipLoadType.DecompressOnLoad;
            settings.sampleRateSetting = AudioSampleRateSetting.PreserveSampleRate;
            settings.preloadAudioData = true;
            importer.defaultSampleSettings = settings;
            importer.SaveAndReimport();
            return AssetDatabase.LoadAssetAtPath<AudioClip>(path) ??
                throw new InvalidDataException($"Missing decoded voice: {path}");
        }
        static T SaveAsset<T>(T value,string path) where T:UnityEngine.Object
        {
            var prior=AssetDatabase.LoadAssetAtPath<T>(path);
            if(prior==null){AssetDatabase.CreateAsset(value,path);return value;}
            EditorUtility.CopySerialized(value,prior);EditorUtility.SetDirty(prior);UnityEngine.Object.DestroyImmediate(value);return prior;
        }
        sealed class BakeResult
        {
            public AnimationClip Clip;public int Samples,BoneCount,CurveCount,FaceRenderers,FaceBindings;public float MaxPositionDelta,MaxRotationDelta,MaxFaceDelta;
            public float MaxIdleReferenceRotationDelta,MaxIdleReferencePositionDelta,IdleSeamAngle,IdleSeamPositionDelta;
        }
        static BakeResult Bake(BakeRig rig,JObject motion,bool loop,bool firstFrameOnly,string clipName)
        {
            string source=SourcePath((string)motion["bundle"]);AssetBundle bundle=AssetBundle.LoadFromFile(Path.GetFullPath(source));
            if(bundle==null)throw new InvalidDataException("Cannot load prepared native motion bundle: "+source);
            try
            {
                var sourceInfo=((JArray)motion["clips"]).Cast<JObject>().Single(c=>(string)c["kind"]=="body");
                var native=bundle.LoadAsset<AnimationClip>((string)sourceInfo["name"]);
                if(native==null||!native.humanMotion)throw new InvalidDataException("Expected original Humanoid clip: "+motion["id"]);
                return BakeClip(rig, native, motion, loop, firstFrameOnly, clipName, null);
            }
            finally { bundle.Unload(true); }
        }

        internal static AnimationClip BakeWardrobe(BakeRig rig, AnimationClip original, bool loop, float toeFloor, JObject face,
            bool humanoidOnly = false) =>
            BakeClip(rig, original, null, loop, false, rig.Root.name + "_" + original.name, toeFloor, face, humanoidOnly).Clip;

        internal static AnimationClip BakeWardrobeIdle(BakeRig rig, AnimationClip pose, AnimationClip loop, AnimationClip facePose) =>
            BakeLayeredIdle(rig, pose, loop, facePose, rig.Root.name + "_" + pose.name).Clip;

        internal static AnimationClip BakeStoryBody(BakeRig rig, AnimationClip original) =>
            BakeClip(rig, original, null, original.isLooping, false, original.name, null, humanoidOnly: true).Clip;

        internal static AnimationClip BakeStoryGesture(BakeRig rig, AnimationClip original, string sourceId, bool loop,
            Transform propGrip = null) =>
            BakeClip(rig, original, null, loop, false, sourceId, null,
                humanoidOnly: true, rotationsOnly: true, propGrip: propGrip).Clip;

        static BakeResult BakeClip(BakeRig rig, AnimationClip native, JObject motion, bool loop, bool firstFrameOnly,
                                   string clipName, float? toeFloor, JObject wardrobeFace = null,
                                   bool humanoidOnly = false, bool rotationsOnly = false, Transform propGrip = null)
        {
            rig.RestoreRest();
            var bones = propGrip != null && !rig.Bones.Contains(propGrip) ? rig.Bones.Append(propGrip).ToArray() : rig.Bones;
            var graph=PlayableGraph.Create("OriginalReactionBake");graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
            try
            {
                var hips = rig.Animator.GetBoneTransform(HumanBodyBones.Hips);
                var leftToe = rig.Animator.GetBoneTransform(HumanBodyBones.LeftToes);
                var rightToe = rig.Animator.GetBoneTransform(HumanBodyBones.RightToes);
                Vector3 neutralHips = hips.position;
                float duration=firstFrameOnly?1f:Mathf.Max(1f/SampleRate,native.length);
                int count=firstFrameOnly?2:Mathf.Max(2,Mathf.RoundToInt(duration*SampleRate)+1);
                var times=Enumerable.Range(0,count).Select(i=>Mathf.Min(duration,i/(float)SampleRate)).ToArray();if(firstFrameOnly)times=new[]{0f,duration};
                var positions=new Vector3[bones.Length][];var rotations=new Quaternion[bones.Length][];var scales=new Vector3[bones.Length][];
                for(int b=0;b<bones.Length;b++){positions[b]=new Vector3[count];rotations[b]=new Quaternion[count];scales[b]=new Vector3[count];}
                var playable=AnimationClipPlayable.Create(graph,native);playable.SetApplyFootIK(false);playable.SetApplyPlayableIK(false);
                var output=AnimationPlayableOutput.Create(graph,"Body",rig.Animator);output.SetSourcePlayable(playable);graph.Play();
                var result=new BakeResult{Samples=count,BoneCount=bones.Length};
                for(int i=0;i<count;i++)
                {
                    playable.SetTime(firstFrameOnly?0f:times[i]);graph.Evaluate(0f);
                    // Preserve the root placement; only descendants' authored local motion is baked.
                    rig.Root.transform.localPosition=Vector3.zero;rig.Root.transform.localRotation=Quaternion.identity;rig.Root.transform.localScale=Vector3.one;
                    if (toeFloor.HasValue)
                    {
                        Vector3 pose = hips.position;
                        float ground = Mathf.Min(leftToe.position.y, rightToe.position.y);
                        hips.position = new Vector3(neutralHips.x + Mathf.Clamp(pose.x - neutralHips.x, -.12f, .12f),
                            pose.y + toeFloor.Value - ground,
                            neutralHips.z + Mathf.Clamp(pose.z - neutralHips.z, -.12f, .12f));
                    }
                    for(int b=0;b<bones.Length;b++)
                    {
                        var t=bones[b];var q=t.localRotation;if(i>0&&Quaternion.Dot(q,rotations[b][i-1])<0)q=new Quaternion(-q.x,-q.y,-q.z,-q.w);
                        positions[b][i]=t.localPosition;rotations[b][i]=q;scales[b][i]=t.localScale;
                        if(i>0){result.MaxPositionDelta=Mathf.Max(result.MaxPositionDelta,Vector3.Distance(positions[b][0],positions[b][i]));result.MaxRotationDelta=Mathf.Max(result.MaxRotationDelta,Quaternion.Angle(rotations[b][0],q));}
                    }
                }
                var clip=new AnimationClip{name=clipName,frameRate=SampleRate,legacy=false};var bindings=new List<EditorCurveBinding>();var curves=new List<AnimationCurve>();
                var driven = new HashSet<Transform>();
                if (humanoidOnly)
                {
                    for (int index = 0; index < (int)HumanBodyBones.LastBone; index++)
                    {
                        var bone = rig.Animator.GetBoneTransform((HumanBodyBones)index);
                        for (; bone != null && bone != rig.Root.transform; bone = bone.parent) driven.Add(bone);
                    }
                }
                for(int b=0;b<bones.Length;b++)
                {
                    if (humanoidOnly && bones[b] != propGrip && !driven.Contains(bones[b])) continue;
                    string path=AnimationUtility.CalculateTransformPath(bones[b],rig.Root.transform);
                    if(path=="Root_Body")continue;
                    if(path.StartsWith("Root_Body/",StringComparison.Ordinal))path="Skeleton/"+path.Substring("Root_Body/".Length);
                    var rot=rotations[b];
                    Add(bindings,curves,path,typeof(Transform),"m_LocalRotation.x",times,rot.Select(v=>v.x).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalRotation.y",times,rot.Select(v=>v.y).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalRotation.z",times,rot.Select(v=>v.z).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalRotation.w",times,rot.Select(v=>v.w).ToArray());
                    if (rotationsOnly && bones[b] != propGrip) continue;
                    var pos=positions[b];var scale=scales[b];
                    Add(bindings,curves,path,typeof(Transform),"m_LocalPosition.x",times,pos.Select(v=>v.x).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalPosition.y",times,pos.Select(v=>v.y).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalPosition.z",times,pos.Select(v=>v.z).ToArray());
                    Add(bindings,curves,path,typeof(Transform),"m_LocalScale.x",times,scale.Select(v=>v.x).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalScale.y",times,scale.Select(v=>v.y).ToArray());Add(bindings,curves,path,typeof(Transform),"m_LocalScale.z",times,scale.Select(v=>v.z).ToArray());
                }
                var exactFacePath=(string)motion?["exact_face"];
                var facePath=string.IsNullOrEmpty(exactFacePath)?(string)motion?["face"]:exactFacePath;
                var face = wardrobeFace ?? (string.IsNullOrEmpty(facePath) ? null : JObject.Parse(File.ReadAllText(SourcePath(facePath))));
                if(face != null)
                {
                    var faceTimes=face["times"] is JArray sampleTimes?sampleTimes.Values<float>().ToArray():null;
                    var renderers=rig.Root.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(r=>r.sharedMesh!=null&&r.sharedMesh.blendShapeCount>=84).ToArray();result.FaceRenderers=renderers.Length;
                    foreach(var renderer in renderers)
                    {
                        string path=AnimationUtility.CalculateTransformPath(renderer.transform,rig.Root.transform);
                        foreach(var shape in ((JArray)face["weights"]).Cast<JObject>())
                        {
                            int index=(int)shape["index"];
                            string name=wardrobeFace != null ? renderer.sharedMesh.GetBlendShapeName(index) : (string)shape["name"];
                            if(index>=84||renderer.sharedMesh.GetBlendShapeIndex(name)!=index)throw new InvalidDataException("Original facial shape mapping differs: "+renderer.name+" / "+name);
                            if(shape["keys"] is JArray originalKeys) {
                                var keys=originalKeys.Cast<JObject>().Select(k=>new Keyframe((float)k["time"],Mathf.Clamp((float)k["value"],0,100),(float)k["inTangent"],(float)k["outTangent"])).ToArray();
                                if(keys.Length<2||keys.Any(k=>float.IsNaN(k.value)||float.IsInfinity(k.value)))throw new InvalidDataException("Invalid original face keys: "+name);
                                if(firstFrameOnly)keys=new[]{new Keyframe(0,keys[0].value),new Keyframe(duration,keys[0].value)};
                                bindings.Add(EditorCurveBinding.FloatCurve(path,typeof(SkinnedMeshRenderer),"blendShape."+name));curves.Add(new AnimationCurve(keys){preWrapMode=WrapMode.ClampForever,postWrapMode=WrapMode.ClampForever});
                                result.MaxFaceDelta=Mathf.Max(result.MaxFaceDelta,keys.Max(k=>k.value)-keys.Min(k=>k.value));
                            } else {
                                var values=((JArray)shape["values"]).Values<float>().Select(v=>Mathf.Clamp(v,0f,100f)).ToArray();
                                if(firstFrameOnly)values=new[]{values[0],values[0]};
                                result.MaxFaceDelta=Mathf.Max(result.MaxFaceDelta,values.Max()-values.Min());
                                Add(bindings,curves,path,typeof(SkinnedMeshRenderer),"blendShape."+name,firstFrameOnly?times:faceTimes,values);
                            }
                            result.FaceBindings++;
                        }
                    }
                    if(renderers.Length==0)throw new InvalidDataException("No recovered face mesh on "+rig.Root.name);
                }
                AnimationUtility.SetEditorCurves(clip,bindings.ToArray(),curves.ToArray());clip.EnsureQuaternionContinuity();
                var settings=AnimationUtility.GetAnimationClipSettings(clip);settings.loopTime=loop;settings.loopBlend=false;settings.startTime=0;settings.stopTime=duration;settings.keepOriginalOrientation=true;settings.keepOriginalPositionXZ=true;settings.keepOriginalPositionY=true;AnimationUtility.SetAnimationClipSettings(clip,settings);
                result.Clip=clip;result.CurveCount=bindings.Count;return result;
            }
            finally{if(graph.IsValid())graph.Destroy();}
        }
        static void Add(List<EditorCurveBinding> bindings,List<AnimationCurve> curves,string path,Type type,string property,float[] times,float[] values)
        {
            if(times.Length!=values.Length||times.Length<2)throw new InvalidDataException("Curve sample counts differ.");
            if(values.Any(v=>float.IsNaN(v)||float.IsInfinity(v)))throw new InvalidDataException("Nonfinite sampled curve.");
            Keyframe[] keys;
            if(values.All(v=>Mathf.Abs(v-values[0])<1e-6f))keys=new[]{new Keyframe(times[0],values[0],0,0),new Keyframe(times[times.Length-1],values[0],0,0)};
            else
            {
                keys=new Keyframe[times.Length];for(int i=0;i<keys.Length;i++)
                {
                    float left=i==0?0:(values[i]-values[i-1])/Mathf.Max(1e-8f,times[i]-times[i-1]);float right=i==keys.Length-1?0:(values[i+1]-values[i])/Mathf.Max(1e-8f,times[i+1]-times[i]);keys[i]=new Keyframe(times[i],values[i],left,right);
                }
            }
            var curve=new AnimationCurve(keys){preWrapMode=WrapMode.ClampForever,postWrapMode=WrapMode.ClampForever};bindings.Add(EditorCurveBinding.FloatCurve(path,type,property));curves.Add(curve);
        }
        internal sealed class BakeRig:IDisposable
        {
            public readonly GameObject Root;public readonly Avatar Avatar;public readonly Animator Animator;public readonly Transform[] Bones;public readonly int HumanBoneCount;
            readonly Vector3[] restPosition,restScale;readonly Quaternion[] restRotation;
            public BakeRig(GameObject root,ShowcaseCharacterImporter.CharacterSource source)
            {
                Root=root;var skeleton=root.transform.Find("Skeleton");if(skeleton==null)throw new InvalidDataException("Recovered Skeleton root missing.");skeleton.name="Root_Body";
                var map=root.GetComponentsInChildren<Transform>(true).ToDictionary(t=>t.name);Bones=source.bones.Select(b=>map[b.name]).ToArray();
                var worlds=source.bones.Select(b=>Matrix(b.world)).ToArray();restPosition=new Vector3[Bones.Length];restRotation=new Quaternion[Bones.Length];restScale=new Vector3[Bones.Length];
                for(int i=0;i<Bones.Length;i++){var bone=source.bones[i];var local=bone.parent<0?worlds[i]:worlds[bone.parent].inverse*worlds[i];restPosition[i]=local.GetColumn(3);restRotation[i]=local.rotation;restScale[i]=local.lossyScale;}RestoreRest();
                var aliases=new Dictionary<string,string>{{"Hips","Hips"},{"Spine","Spine"},{"Chest","Spine1"},{"UpperChest","Spine2"},{"Neck","Neck"},{"Head","Head"},{"LeftEye","LeftEye"},{"RightEye","RightEye"}};
                foreach(string side in new[]{"Left","Right"})
                {
                    aliases[side+"UpperLeg"]=side+"UpLeg";aliases[side+"LowerLeg"]=side+"Leg";aliases[side+"Foot"]=side+"Foot";aliases[side+"Toes"]=side+"ToeBase";aliases[side+"Shoulder"]=side+"Shoulder";aliases[side+"UpperArm"]=side+"Arm";aliases[side+"LowerArm"]=side+"ForeArm";aliases[side+"Hand"]=side+"Hand";
                    foreach(string finger in new[]{"Thumb","Index","Middle","Ring","Little"})for(int i=1;i<=3;i++)aliases[side+" "+finger+" "+new[]{"Proximal","Intermediate","Distal"}[i-1]]=side+"Hand"+(finger=="Little"?"Pinky":finger)+i;
                }
                var humans=HumanTrait.BoneName.Where(n=>aliases.ContainsKey(n)&&map.ContainsKey(aliases[n])).Select(n=>new HumanBone{humanName=n,boneName=aliases[n],limit=new HumanLimit{useDefaultValues=true}}).ToArray();HumanBoneCount=humans.Length;
                var description=new HumanDescription{human=humans,skeleton=root.GetComponentsInChildren<Transform>(true).Select(t=>new SkeletonBone{name=t.name,position=t.localPosition,rotation=t.localRotation,scale=t.localScale}).ToArray(),upperArmTwist=.5f,lowerArmTwist=.5f,upperLegTwist=.5f,lowerLegTwist=.5f,armStretch=.05f,legStretch=.05f,feetSpacing=0,hasTranslationDoF=false};
                Avatar=AvatarBuilder.BuildHumanAvatar(root,description);if(!Avatar.isValid||!Avatar.isHuman)throw new InvalidDataException("Cannot build valid Humanoid avatar for "+root.name);
                Animator=root.GetComponent<Animator>();if(Animator==null)Animator=root.AddComponent<Animator>();Animator.avatar=Avatar;Animator.cullingMode=AnimatorCullingMode.AlwaysAnimate;Animator.applyRootMotion=false;
            }
            public void RestoreRest(){for(int i=0;i<Bones.Length;i++){Bones[i].localPosition=restPosition[i];Bones[i].localRotation=restRotation[i];Bones[i].localScale=restScale[i];}}
            public void Dispose(){if(Avatar!=null)UnityEngine.Object.DestroyImmediate(Avatar);}
            static Matrix4x4 Matrix(float[] values){var result=new Matrix4x4();for(int r=0;r<4;r++)for(int c=0;c<4;c++)result[r,c]=values[r*4+c];return result;}
        }
    }
}
