using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Newtonsoft.Json;
using UnityEditor;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using Object = UnityEngine.Object;

namespace Campus.Showcase.Editor
{
    public static class OriginalMotionPreview
    {
        const int Width = 256, Height = 416, Columns = 5, Rows = 2;
        static readonly float[] Fractions = { 0, .08f, .18f, .3f, .42f, .54f, .66f, .78f, .9f, 1 };

        sealed class Entry
        {
            public string id, bundle, outfit, asset, phase;
            public bool loop;
        }

        sealed class FaceEntry
        {
            public string id, outfit;
            public float[] times;
            public float[][] weights;
            public int unmapped_channels;
        }

        public static void RenderFaceTracks()
        {
            string manifest = Environment.GetEnvironmentVariable("CAMPUS_MOTION_PREVIEW_INPUT");
            string output = Environment.GetEnvironmentVariable("CAMPUS_MOTION_PREVIEW_OUTPUT");
            Directory.CreateDirectory(output);
            var entries = JsonConvert.DeserializeObject<FaceEntry[]>(File.ReadAllText(manifest));
            var camera = new GameObject("Face review camera").AddComponent<Camera>();
            camera.clearFlags = CameraClearFlags.SolidColor;
            camera.backgroundColor = new Color(.54f, .58f, .63f);
            camera.orthographic = true;
            camera.orthographicSize = .17f;
            camera.aspect = (float)Width / Height;
            var target = new RenderTexture(Width, Height, 24, RenderTextureFormat.ARGB32);
            var strip = new Texture2D(Width * Columns, Height * Rows, TextureFormat.RGB24, false);
            var previous = RenderTexture.active;
            try
            {
                foreach (var group in entries.GroupBy(entry => entry.outfit))
                {
                    string outfit = group.Key;
                    var model = Object.Instantiate(Resources.Load<GameObject>("Showcase/Characters/" + outfit));
                    try
                    {
                        var head = model.GetComponentsInChildren<Transform>().Single(t => t.name == "Head_Face");
                        Vector3 focus = head.position + Vector3.up * .05f;
                        camera.transform.position = focus + Vector3.forward;
                        camera.transform.LookAt(focus);
                        var faces = model.GetComponentsInChildren<SkinnedMeshRenderer>()
                            .Where(renderer => renderer.sharedMesh != null && renderer.sharedMesh.blendShapeCount == 108).ToArray();
                        foreach (var face in faces) face.forceMatrixRecalculationPerRender = true;
                        foreach (var entry in group)
                        {
                            if (faces.Length == 0)
                            {
                                Record(output, new { entry.id, outfit, status = "resource_limited", reason = "缺少 108 通道面部网格" }, "face-renders.jsonl");
                                continue;
                            }
                            for (int frame = 0; frame < entry.weights.Length; frame++)
                            {
                                foreach (var face in faces)
                                    for (int i = 0; i < entry.weights[frame].Length; i++)
                                        face.SetBlendShapeWeight(i, Mathf.Clamp(entry.weights[frame][i], 0, 100));
                                Capture(camera, target, strip, frame);
                            }
                            string path = Save(output, entry.id, strip);
                            Record(output, new { entry.id, outfit, status = "rendered_pending_review", path, entry.times,
                                cols = Columns, unmapped_channels = entry.unmapped_channels }, "face-renders.jsonl");
                        }
                    }
                    finally { Object.DestroyImmediate(model); }
                }
            }
            finally
            {
                RenderTexture.active = previous;
                Object.DestroyImmediate(target);
                Object.DestroyImmediate(strip);
                Object.DestroyImmediate(camera.gameObject);
            }
        }

        public static void RenderBodyTracks()
        {
            string manifest = Environment.GetEnvironmentVariable("CAMPUS_MOTION_PREVIEW_INPUT");
            string output = Environment.GetEnvironmentVariable("CAMPUS_MOTION_PREVIEW_OUTPUT");
            Directory.CreateDirectory(output);
            var entries = JsonConvert.DeserializeObject<Entry[]>(File.ReadAllText(manifest));
            var camera = new GameObject("Motion review camera").AddComponent<Camera>();
            camera.clearFlags = CameraClearFlags.SolidColor;
            camera.backgroundColor = new Color(.54f, .58f, .63f);
            camera.orthographic = true;
            camera.orthographicSize = 1.05f;
            camera.aspect = (float)Width / Height;
            camera.nearClipPlane = .05f;
            camera.farClipPlane = 20;
            var target = new RenderTexture(Width, Height, 24, RenderTextureFormat.ARGB32);
            var strip = new Texture2D(Width * Columns, Height * Rows, TextureFormat.RGB24, false);
            var previous = RenderTexture.active;
            try
            {
                foreach (var group in entries.GroupBy(entry => entry.outfit))
                {
                    string outfit = group.Key;
                    var source = JsonUtility.FromJson<ShowcaseCharacterImporter.CharacterSource>(
                        File.ReadAllText("Assets/ShowcaseSource/Characters/" + outfit + "/character.json"));
                    var model = Object.Instantiate(Resources.Load<GameObject>("Showcase/Characters/" + outfit));
                    try
                    {
                        using var rig = new ShowcaseReactionImporter.BakeRig(model, source);
                        foreach (var renderer in model.GetComponentsInChildren<SkinnedMeshRenderer>())
                            renderer.forceMatrixRecalculationPerRender = true;
                        var bone = rig.Animator.GetBoneTransform(HumanBodyBones.Hips);
                        foreach (var entry in group)
                        {
                            try
                            {
                                var result = Render(entry, rig, bone, source.height, camera, target, strip, output);
                                Record(output, result);
                            }
                            catch (Exception error)
                            {
                                Record(output, new { entry.id, entry.outfit, status = "resource_limited", reason = error.Message });
                            }
                        }
                    }
                    finally { Object.DestroyImmediate(model); }
                }
            }
            finally
            {
                RenderTexture.active = previous;
                Object.DestroyImmediate(target);
                Object.DestroyImmediate(strip);
                Object.DestroyImmediate(camera.gameObject);
            }
        }

        static object Render(Entry entry, ShowcaseReactionImporter.BakeRig rig, Transform hips, float height, Camera camera,
            RenderTexture target, Texture2D strip, string output)
        {
            var bundle = AssetBundle.LoadFromFile(entry.bundle);
            if (bundle == null) throw new InvalidDataException("Unity 无法加载原始动画包");
            var graph = PlayableGraph.Create("Original motion preview");
            try
            {
                var clip = bundle.LoadAsset<AnimationClip>(entry.asset);
                if (clip == null || !clip.humanMotion) throw new InvalidDataException("需要原片的绑定或相容骨架");
                rig.RestoreRest();
                var playable = AnimationClipPlayable.Create(graph, clip);
                playable.SetApplyFootIK(false);
                playable.SetApplyPlayableIK(false);
                var outputTrack = AnimationPlayableOutput.Create(graph, "Body", rig.Animator);
                outputTrack.SetSourcePlayable(playable);
                graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
                graph.Play();
                var times = new List<float>();
                var rotations = new Quaternion[rig.Bones.Length];
                Vector3 initialHips = Vector3.zero;
                var rootPositions = new List<Vector3>();
                bool trackedCamera = false;
                var head = rig.Animator.GetBoneTransform(HumanBodyBones.Head);
                var leftFoot = rig.Animator.GetBoneTransform(HumanBodyBones.LeftFoot);
                var rightFoot = rig.Animator.GetBoneTransform(HumanBodyBones.RightFoot);
                float largestAngle = 0;
                for (int frame = 0; frame < Fractions.Length; frame++)
                {
                    float time = Mathf.Max(0, Mathf.Min(clip.length * Fractions[frame], clip.length - .0001f));
                    times.Add(time);
                    playable.SetTime(time);
                    graph.Evaluate(0);
                    Vector3 position = hips.position;
                    if (frame == 0) initialHips = position;
                    var offset = position - initialHips;
                    rootPositions.Add(offset);
                    var focus = new Vector3(initialHips.x, height * .5f, initialHips.z);
                    camera.orthographicSize = 1.05f;
                    bool outsideStandingFrame = head.position.y > focus.y + .78f ||
                        Mathf.Min(leftFoot.position.y, rightFoot.position.y) < focus.y - .9f;
                    if (Mathf.Abs(offset.x) > .22f || Mathf.Abs(offset.z) > .22f || outsideStandingFrame ||
                        Mathf.Abs(position.y - initialHips.y) > .5f)
                    {
                        var bounds = new Bounds(position, Vector3.zero);
                        foreach (var joint in rig.Bones)
                            if ((joint.position - position).sqrMagnitude <= height * height)
                                bounds.Encapsulate(joint.position);
                        if ((head.position - position).sqrMagnitude <= height * height)
                            bounds.Encapsulate(head.position + Vector3.up * .20f);
                        focus = bounds.center;
                        camera.orthographicSize = Mathf.Max(1.05f,
                            bounds.extents.y + .2f, bounds.extents.x / camera.aspect + .25f);
                        trackedCamera = true;
                    }
                    camera.transform.position = focus + new Vector3(.27f, .1f, 3.1f);
                    camera.transform.LookAt(focus);
                    for (int bone = 0; bone < rig.Bones.Length; bone++)
                    {
                        if (frame == 0) rotations[bone] = rig.Bones[bone].localRotation;
                        else largestAngle = Mathf.Max(largestAngle, Quaternion.Angle(rotations[bone], rig.Bones[bone].localRotation));
                    }
                    Capture(camera, target, strip, frame);
                }
                string path = Save(output, entry.id, strip);
                return new { entry.id, entry.outfit, status = "rendered_pending_review", path, times, cols = Columns, largestAngle,
                    duration = clip.length, loop = clip.isLooping, trackedCamera,
                    rootOffsets = rootPositions.Select(pos => new[] { pos.x, pos.y, pos.z }).ToArray() };
            }
            finally
            {
                graph.Destroy();
                bundle.Unload(true);
            }
        }

        static void Capture(Camera camera, RenderTexture target, Texture2D strip, int frame)
        {
            RenderPipeline.SubmitRenderRequest(camera, new UniversalRenderPipeline.SingleCameraRequest { destination = target });
            RenderTexture.active = target;
            strip.ReadPixels(new Rect(0, 0, Width, Height), frame % Columns * Width,
                (Rows - 1 - frame / Columns) * Height, false);
        }

        static string Save(string output, string id, Texture2D strip)
        {
            strip.Apply(false);
            string path = Path.Combine(output, id + ".jpg");
            File.WriteAllBytes(path, strip.EncodeToJPG(90));
            return path;
        }

        static void Record(string output, object result, string filename = "body-renders.jsonl")
        {
            File.AppendAllText(Path.Combine(output, filename), JsonConvert.SerializeObject(result) + "\n");
        }
    }
}
