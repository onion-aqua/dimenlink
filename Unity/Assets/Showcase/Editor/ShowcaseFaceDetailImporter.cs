using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    /// <summary>Imports original correction/blink keys without inventing phoneme labels or native angle code.</summary>
    public static class ShowcaseFaceDetailImporter
    {
        const string SourceRoot="Assets/ShowcaseInteractionSource/Facial";
        const string OutputRoot="Assets/Resources/Showcase/FaceDetails";
        const string CommonBlink="mot_all_chr_cmmn_yes-001_in";
        static readonly string[] CorrectionNames={"under045","side090","side045r","side045l"};
        static readonly string[] CorrectionInputs={"pitch","absYaw","yaw","yaw"};

        [MenuItem("Campus/Import Original Face Details")]
        public static void ImportAll() => Import(null);

        internal static void Import(string selectedOutfit)
        {
            var source=JObject.Parse(File.ReadAllText(SourceRoot+"/corrections.json"));
            if((int?)source["schema"]!=1 || (bool?)source["sourceComponentsVerified"]!=true)
                throw new InvalidDataException("Face-detail source schema or provenance is invalid.");
            if((bool?)source["originalAlgorithmRecovered"]!=false)
                throw new InvalidDataException("The current importer supports the explicitly documented angle adaptation only.");
            var characters=((JArray)source["characters"]).Cast<JObject>().ToDictionary(c=>(string)c["characterId"]);
            var blink=JObject.Parse(File.ReadAllText(SourceRoot+"/blink-exact.json"));
            var blinkKeys=ExactBlinkKeys(blink);
            var blinkSourceRange=((JArray)blink["source_range"]).Values<double>().ToArray();
            var catalog=JObject.Parse(File.ReadAllText("Assets/Resources/Showcase/catalog.json"));
            var active=((JArray)catalog["entries"]).Cast<JObject>().Select(c=>(string)c["id"]).ToArray();
            Directory.CreateDirectory(OutputRoot);AssetDatabase.Refresh();
            var reports=new List<object>();
            foreach(string outfit in active.Where(outfit => selectedOutfit == null || outfit == selectedOutfit))
            {
                string id=outfit.Split('-')[0];
                if(!characters.TryGetValue(id,out var character))throw new InvalidDataException("No original face correction data for "+id);
                if((string)character["outfitId"]!=outfit || (string)character["targetBone"]!="Head_Face")
                    throw new InvalidDataException("Face correction outfit/target mismatch: "+outfit);
                var sourceCurves=((JArray)character["curves"]).Cast<JObject>().ToArray();
                if(sourceCurves.Length!=4)throw new InvalidDataException("Expected four original view corrections.");
                var corrections=new ShowcaseFaceDetailProfile.Correction[4];
                for(int i=0;i<4;i++)
                {
                    var curve=sourceCurves[i];
                    if((int)curve["index"]!=84+i || (string)curve["shapeName"]!=CorrectionNames[i] || (string)curve["input"]!=CorrectionInputs[i])
                        throw new InvalidDataException("Unexpected corrective mapping on "+id);
                    corrections[i]=new ShowcaseFaceDetailProfile.Correction{shapeName=CorrectionNames[i],input=CorrectionInputs[i],weight=SourceCurve((JArray)curve["keys"])};
                }
                var prefab=AssetDatabase.LoadAssetAtPath<GameObject>("Assets/Resources/Showcase/Characters/"+outfit+".prefab");
                if(prefab==null || !prefab.GetComponentsInChildren<Transform>(true).Any(t=>t.name=="Head_Face"))
                    throw new InvalidDataException("Face target bone missing on "+outfit);
                var faces=prefab.GetComponentsInChildren<SkinnedMeshRenderer>(true).Where(r=>r.sharedMesh!=null && r.sharedMesh.blendShapeCount>=108).ToArray();
                if(faces.Length==0)throw new InvalidDataException("Face mesh missing on "+outfit);
                foreach(var face in faces)
                {
                    if(face.sharedMesh.GetBlendShapeIndex("b_eye.eye_001")!=20 || face.sharedMesh.GetBlendShapeIndex("b_mouth.mouth_001")!=41)
                        throw new InvalidDataException("Verified expression mapping differs on "+face.name);
                    for(int i=0;i<4;i++)if(face.sharedMesh.GetBlendShapeIndex(CorrectionNames[i])!=84+i)
                        throw new InvalidDataException("Original corrective mapping differs on "+face.name);
                }
                var eyeHighlightShapes = ((JArray)character["eyeHighlightCoefficients"]).Select(slot =>
                {
                    string shapeName = (string)slot["shape_name"];
                    float coefficient = (float)slot["source_coefficient"];
                    int index = (int)slot["shape_index"];
                    if (!shapeName.StartsWith("b_eye.", StringComparison.Ordinal) || !Finite(coefficient) ||
                        faces.Any(face => face.sharedMesh.GetBlendShapeIndex(shapeName) != index))
                        throw new InvalidDataException("Original eye highlight mapping differs on " + outfit);
                    return new ShowcaseFaceDetailProfile.EyeHighlightShape { shapeName = shapeName, coefficient = coefficient };
                }).ToArray();
                string path=OutputRoot+"/"+id+".asset";
                var prior=AssetDatabase.LoadAssetAtPath<ShowcaseFaceDetailProfile>(path);
                var profile=ScriptableObject.CreateInstance<ShowcaseFaceDetailProfile>();profile.name=id+"_FaceDetails";
                profile.characterId=id;profile.targetBone="Head_Face";profile.blinkShape="b_eye.eye_001";profile.mouthOpenShape="b_mouth.mouth_001";
                profile.blinkWeight=new AnimationCurve((Keyframe[])blinkKeys.Clone()){preWrapMode=WrapMode.ClampForever,postWrapMode=WrapMode.ClampForever};profile.corrections=corrections;
                profile.sourceBlinkMotion=CommonBlink;profile.originalAngleAlgorithmRecovered=false;
                profile.eyeHighlightShapes = eyeHighlightShapes;
                // Reimport updates source curves while retaining deliberate per-character behavior tuning.
                if(prior!=null)
                {
                    profile.enableViewCorrection=prior.enableViewCorrection;
                    profile.minBlinkInterval=Mathf.Max(.5f,prior.minBlinkInterval);
                    profile.maxBlinkInterval=Mathf.Max(profile.minBlinkInterval,prior.maxBlinkInterval);
                    profile.speechMaxBlend=Mathf.Clamp01(prior.speechMaxBlend);
                }
                float minInterval=profile.minBlinkInterval,maxInterval=profile.maxBlinkInterval,speech=profile.speechMaxBlend;
                if(prior==null)AssetDatabase.CreateAsset(profile,path);
                else {EditorUtility.CopySerialized(profile,prior);EditorUtility.SetDirty(prior);UnityEngine.Object.DestroyImmediate(profile);}
                reports.Add(new{characterId=id,outfitId=outfit,targetBone="Head_Face",faceRenderers=faces.Length,sourceBundle=(string)character["sourceBundle"],sourceSha256=(string)character["sourceSha256"],correctionIndices=new[]{84,85,86,87},originalAngleAlgorithmRecovered=false,sourceBlinkMotion=CommonBlink,sourceBlinkClip=(string)blink["source_clip"],sourceBlinkProperty=(string)blink["source_property"],blinkSourceRange,blinkInterpolation="original_hermite",blinkKeyCount=blinkKeys.Length,blinkDuration=blinkKeys.Last().time,blinkValueAndTangentScale=.01f,minBlinkInterval=minInterval,maxBlinkInterval=maxInterval,speechMaxBlend=speech});
            }
            AssetDatabase.SaveAssets();AssetDatabase.Refresh();Directory.CreateDirectory("BuildReports");
            File.WriteAllText("BuildReports/face-detail-import" + ShowcaseCharacterImporter.ReportSuffix(selectedOutfit) + ".json",JsonConvert.SerializeObject(new{schema=1,profiles=reports.Count,characters=reports,sourceComponentsVerified=true,originalAngleAlgorithmRecovered=false,blinkShapeGeometryVerified=true,mouthShapeGeometryVerified=true,phonemeSemanticsVerified=false,angleAdaptation="head-local camera pitch and signed yaw; source curves retained"},Formatting.Indented),new UTF8Encoding(false));
            Debug.Log("CAMPUS_FACE_DETAIL_IMPORT profiles="+reports.Count+" sourceCurveGroups=4 sourceBlink="+CommonBlink);
        }
        static AnimationCurve SourceCurve(JArray values)
        {
            var keys=values.Cast<JObject>().Select(v=>new Keyframe((float)v["time"],(float)v["value"],(float)v["inTangent"],(float)v["outTangent"],(float)v["inWeight"],(float)v["outWeight"]){weightedMode=(WeightedMode)(int)v["weightedMode"]}).ToArray();
            if(keys.Length<2 || keys.Any(k=>!Finite(k.time)||!Finite(k.value)||!Finite(k.inTangent)||!Finite(k.outTangent)))throw new InvalidDataException("Invalid source corrective keys.");
            for(int i=1;i<keys.Length;i++)if(keys[i].time<=keys[i-1].time)throw new InvalidDataException("Corrective keys must be ordered.");
            return new AnimationCurve(keys){preWrapMode=WrapMode.ClampForever,postWrapMode=WrapMode.ClampForever};
        }
        static Keyframe[] ExactBlinkKeys(JObject source)
        {
            if((string)source["source_motion"]!=CommonBlink || (string)source["source_clip"]!=CommonBlink+"_f" || (string)source["name"]!="b_eye.eye_001" || (int?)source["index"]!=20 || (string)source["source_property"]!="blendShapeWeights.w1.w4" || (string)source["interpolation"]!="hermite" || (string)source["weight_unit"]!="Unity percent (0-100)")
                throw new InvalidDataException("Exact blink identity, interpolation or weight unit is invalid.");
            // Normalize the authored values AND their derivatives; retain original times and Hermite interpolation.
            var keys=((JArray)source["keys"]).Cast<JObject>().Select(k=>new Keyframe((float)k["time"],(float)k["value"]/100f,(float)k["inTangent"]/100f,(float)k["outTangent"]/100f)).ToArray();
            ValidatePulse(keys.Select(k=>k.time).ToArray(),keys.Select(k=>k.value).ToArray());
            if(keys.Any(k=>!Finite(k.inTangent)||!Finite(k.outTangent)))throw new InvalidDataException("Exact blink tangents must be finite.");
            var range=((JArray)source["source_range"]).Values<double>().ToArray();
            double duration=(double)source["duration"];
            if(range.Length!=2 || range.Any(t=>double.IsNaN(t)||double.IsInfinity(t)) || double.IsNaN(duration) || double.IsInfinity(duration) || range[0]<0 || range[1]<=range[0] || Math.Abs(range[1]-range[0]-duration)>1e-6 || Math.Abs(keys.Last().time-duration)>1e-6)
                throw new InvalidDataException("Exact blink source range does not match its duration.");
            return keys;
        }
        static void ValidatePulse(float[] times,float[] values)
        {
            if(times.Length<3 || times.Length!=values.Length || times.Any(t=>!Finite(t)) || values.Any(v=>!Finite(v)||v<0||v>1) || times[0]!=0 || times.Last()<=0 || times.Last()>2 || values[0]>.001f || values.Last()>.001f || values.Max()<.99f)
                throw new InvalidDataException("Original blink must be a finite, complete closing/opening pulse.");
            for(int i=1;i<times.Length;i++)if(times[i]<=times[i-1])throw new InvalidDataException("Blink key times must be ordered.");
        }
        static bool Finite(float value)=>!float.IsNaN(value)&&!float.IsInfinity(value);
    }
}
