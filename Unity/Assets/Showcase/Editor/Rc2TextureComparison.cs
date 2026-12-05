using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using Newtonsoft.Json;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.Profiling;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using Object = UnityEngine.Object;

namespace Campus.Showcase.Editor
{
    public static class Rc2TextureComparison
    {
        public static void Run()
        {
            var args = Environment.GetCommandLineArgs();
            var output = args[Array.IndexOf(args, "-buildOutput") + 1];
            Directory.CreateDirectory(output);
            EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            var clock = Stopwatch.StartNew();
            var room = Object.Instantiate(Resources.Load<GameObject>("Showcase/Exploration/ClassroomNoon"));
            var actor = Object.Instantiate(Resources.Load<GameObject>("Showcase/Characters/ssmk-schl-0000"));
            var stand = room.GetComponentsInChildren<Transform>(true).First(t => t.name == "ActorStand");
            actor.transform.position = stand.position;
            var face = actor.GetComponentsInChildren<SkinnedMeshRenderer>(true).First(r => r.name.IndexOf("face",StringComparison.OrdinalIgnoreCase)>=0);
            float loadMs = (float)clock.Elapsed.TotalMilliseconds;
            var camera = new GameObject("ComparisonCamera").AddComponent<Camera>();
            var target = face.bounds.center - Vector3.up * .19f;
            camera.transform.position = target + new Vector3(.16f,.05f,1.28f);
            camera.transform.LookAt(target);
            camera.fieldOfView=36;
            camera.nearClipPlane=.025f;
            camera.farClipPlane=80;
            camera.backgroundColor=new Color(.75f,.78f,.82f);
            var light=new GameObject("PortraitKey").AddComponent<Light>();
            light.type=LightType.Directional;light.intensity=1.15f;
            light.transform.rotation=Quaternion.Euler(35f,-25f,0f);
            var rt = new RenderTexture(540,720,24);
            rt.Create();
            var metrics = new List<object>();
            var selected = new Dictionary<Texture2D,Texture2D>();
            foreach(var pair in new[]{(actor,"outfit"),(room,"classroom")})
            {
                var candidates = new List<Texture2D>();
                foreach(var r in pair.Item1.GetComponentsInChildren<Renderer>(true))
                {
                    if (pair.Item2=="outfit" && r.name.IndexOf("body",StringComparison.OrdinalIgnoreCase)<0) continue;
                    foreach(var m in r.sharedMaterials.Where(m=>m!=null))
                    foreach(var key in m.GetTexturePropertyNames())
                    {
                        string name=key.ToLowerInvariant();
                        if (!(name.Contains("base") || name.Contains("color") || name=="_maintex") || name.Contains("mask")) continue;
                        if (m.GetTexture(key) is Texture2D t && t.width>=256 && t.height>=128 && !candidates.Contains(t)) candidates.Add(t);
                    }
                }
                foreach(var t in candidates.OrderByDescending(t=>(long)t.width*t.height).Take(2))
                {
                    if (selected.ContainsKey(t)) continue;
                    var copy=Copy(t, Math.Max(1,t.width/2), Math.Max(1,t.height/2));
                    selected[t]=copy;
                    metrics.Add(new{group=pair.Item2,texture=t.name,source=AssetDatabase.GetAssetPath(t),t.width,t.height,
                        original=t.format.ToString(),levels=t.mipmapCount,variantWidth=copy.width,variantHeight=copy.height,
                        originalRuntimeBytes=Profiler.GetRuntimeMemorySizeLong(t),variantRuntimeBytes=Profiler.GetRuntimeMemorySizeLong(copy)});
                }
            }
            var originalFrames=Capture(camera,rt,Path.Combine(output,"baseline.png"));
            // Renderer-local clones keep the project materials and importer settings intact.
            foreach(var r in room.GetComponentsInChildren<Renderer>(true).Concat(actor.GetComponentsInChildren<Renderer>(true)))
            {
                var materials=r.sharedMaterials;
                for(int i=0;i<materials.Length;i++)
                {
                    var m=materials[i]; if(m==null) continue;
                    var keys=m.GetTexturePropertyNames().Where(k=>m.GetTexture(k) is Texture2D t && selected.ContainsKey(t)).ToArray();
                    if(keys.Length==0) continue;
                    var clone=new Material(m);
                    foreach(var key in keys) clone.SetTexture(key,selected[(Texture2D)m.GetTexture(key)]);
                    materials[i]=clone;
                }
                r.sharedMaterials=materials;
            }
            var variantFrames=Capture(camera,rt,Path.Combine(output,"selective-half.png"));
            File.WriteAllText(Path.Combine(output,"texture-comparison.json"),JsonConvert.SerializeObject(new{
                device=SystemInfo.graphicsDeviceName,platform=Application.platform.ToString(),loadMs,
                originalFramesMs=originalFrames,variantFramesMs=variantFrames,textures=metrics},Formatting.Indented));
            if(selected.Count<2) throw new InvalidOperationException("Insufficient character or scene texture coverage");
        }

        static Texture2D Copy(Texture2D source,int w,int h)
        {
            var rt=RenderTexture.GetTemporary(w,h,0,RenderTextureFormat.ARGB32);
            var old=RenderTexture.active;
            Graphics.Blit(source,rt); RenderTexture.active=rt;
            var dest=new Texture2D(w,h,TextureFormat.RGBA32,source.mipmapCount>1);
            dest.ReadPixels(new Rect(0,0,w,h),0,0); dest.Apply(true);
            RenderTexture.active=old;RenderTexture.ReleaseTemporary(rt);
            if(source.format!=TextureFormat.RGBA32 && source.format!=TextureFormat.ARGB32 && source.format!=TextureFormat.RGB24)
                EditorUtility.CompressTexture(dest,source.format,TextureCompressionQuality.Normal);
            return dest;
        }

        static double[] Capture(Camera camera, RenderTexture rt,string path)
        {
            var times=new List<double>();
            var shot=new Texture2D(rt.width,rt.height,TextureFormat.RGB24,false);
            for(int i=0;i<12;i++)
            {
                var sw=Stopwatch.StartNew();
                RenderPipeline.SubmitRenderRequest(camera,new UniversalRenderPipeline.SingleCameraRequest{destination=rt});
                RenderTexture.active=rt;
                shot.ReadPixels(new Rect(0,0,rt.width,rt.height),0,0);shot.Apply();
                if(i>=2) times.Add(sw.Elapsed.TotalMilliseconds);
            }
            File.WriteAllBytes(path,shot.EncodeToPNG());RenderTexture.active=null;
            Object.DestroyImmediate(shot);return times.ToArray();
        }
    }
}
