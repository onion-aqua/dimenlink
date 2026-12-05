#if UNITY_EDITOR
using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Story
{
    public static class StoryPlaybackProbe
    {
        const string Outfit = "fktn-casl-0000";
        const string Body = "mot_all_chr_cmmn_turn-005_in";
        const string Face = "mot_all_chr_cmmn_facial-all-yowaki1-egao1_in";
        const string Voice = "sud_vo_adv_dear_fktn_001_fktn-004";

        public static IEnumerator Run(ShowcaseApp app, Action<string[]> complete)
        {
            if (!app.IsReady)
                throw new InvalidOperationException("Open the Showcase scene before running the probe.");
            var registry = StoryAssetRegistry.LoadDefault();
            var backgrounds = registry.Entries.Where(entry => entry.Type == "background" && entry.HasRuntimeReference);
            var results = new List<string> { $"character.{Outfit} actual instance and idle graph" };
            var script = new StoryScript { ScriptId = "editor_story_playback_probe", EntryNodeId = "end" };
            script.Actors.Add(new StoryActor { CharacterId = "fktn", OutfitId = Outfit, SlotId = "fktn" });
            script.Nodes.Add(new StoryNode { NodeId = "end", Type = "end" });
            var session = app.gameObject.AddComponent<ShowcaseStorySession>();
            ShowcaseStoryDispatcher performance = null;
            try
            {
                session.LoadForVerification(script);
                double deadline = Time.realtimeSinceStartupAsDouble + 38;
                while (session.IsLoading && Time.realtimeSinceStartupAsDouble < deadline) yield return null;
                if (session.IsLoading || session.Error != null || !session.TryGetActor("fktn", out var actor))
                    throw new InvalidOperationException(session.Error ?? "The probe actor did not load.");
                var actors = new StoryActorRuntimeRegistry();
                actors.Register(actor);
                performance = new ShowcaseStoryDispatcher(app, registry, actors, _ => { }, editorVerification: true);
                performance.Prepare(script);
                var rig = actor.Model.GetComponentsInChildren<Transform>();
                var reactions = actor.Reactions;
                performance.Tick(.5);
                var neutral = rig.Select(bone => bone.localRotation).ToArray();
                Dispatch("body_motion", Body, 0, .5);
                performance.Tick(.5);
                int changed = rig.Where((bone, index) => Quaternion.Angle(neutral[index], bone.localRotation) > .1f).Count();
                if (changed == 0 || reactions.ActiveMotionId != Body)
                    throw new InvalidOperationException("The candidate body clip did not change the loaded rig.");
                results.Add($"body_motion.fktn.{Body} changed {changed} transforms");

                var face = reactions.FaceDetails.FaceSurface;
                int count = face.sharedMesh.blendShapeCount;
                var weights = Enumerable.Range(0, count).Select(face.GetBlendShapeWeight).ToArray();
                Dispatch("face_motion", Face, .5, 0);
                performance.Tick(.5);
                int facial = Enumerable.Range(0, count).Count(i => Mathf.Abs(weights[i] - face.GetBlendShapeWeight(i)) > .1f);
                if (facial == 0 || reactions.StoryFaceId != Face || reactions.ActiveMotionId != Body)
                    throw new InvalidOperationException("The facial clip did not layer on the active body pose.");
                results.Add($"face_motion.fktn.{Face} moved {facial} blend shapes with active body clip");

                var shot = new StoryEvent { EventId = "camera-probe", Operation = "camerasetting",
                    Data = JObject.Parse(@"{""setting"":{""focalLength"":55,""transform"":{""position"":{""x"":0,""y"":1,""z"":3},""rotation"":{""x"":0,""y"":180,""z"":0}}}}") };
                var camera = performance.Dispatch(new StoryTrack { Type = "camera" }, shot, 0, false, _ => { });
                if (camera.Status != StoryDispatchStatus.Completed || Vector3.Distance(app.viewerCamera.transform.position, new Vector3(0,1,3)) > .001f)
                    throw new InvalidOperationException("Inline camera settings did not reach the viewer.");
                results.Add("camera.inline applied pose and focal length");

                foreach (var background in backgrounds)
                {
                    Dispatch("background", background.SourceId, 0, .5);
                    yield return null;
                    var quad = app.viewerCamera.transform.Find("Story Background");
                    if (quad == null || !quad.gameObject.activeInHierarchy ||
                        quad.GetComponent<MeshRenderer>().sharedMaterial.mainTexture != background.Asset)
                        throw new InvalidOperationException("The background did not reach the active renderer.");
                    results.Add(background.AssetId + " bound visible camera backdrop");
                }

                bool ended = false;
                double began = Time.realtimeSinceStartupAsDouble;
                var voice = new StoryEvent { EventId = "golden-audio-probe", SourceAssetId = Voice, StartSeconds = .5 };
                var status = performance.Dispatch(new StoryTrack { Type = "voice", ActorSlotId = "fktn" }, voice, 0, false,
                    result => ended = result.Status == StoryDispatchStatus.Completed);
                var source = reactions.ActiveSpeechSource;
                if (status.Status != StoryDispatchStatus.Pending || source == null || !source.isPlaying)
                    throw new InvalidOperationException("The decoded original cue did not start.");
                int maximumSample = 0;
                while (!ended && Time.realtimeSinceStartupAsDouble - began < 12)
                {
                    maximumSample = Mathf.Max(maximumSample, source.timeSamples);
                    performance.Tick(.5);
                    yield return null;
                }
                if (!ended || maximumSample == 0)
                    throw new InvalidOperationException("The cue did not report real completion.");
                results.Add($"voice.{Voice} audio output completed with {maximumSample} samples reached");
                complete(results.ToArray());
            }
            finally
            {
                performance?.Dispose();
                if (session != null) UnityEngine.Object.Destroy(session);
            }

            void Dispatch(string type, string sourceId, double start, double elapsed)
            {
                var track = new StoryTrack
                {
                    Type = type,
                    ActorSlotId = type is "body_motion" or "face_motion" ? "fktn" : null
                };
                var storyEvent = new StoryEvent { EventId = sourceId, SourceAssetId = sourceId, StartSeconds = start,
                    ClipInSeconds = type == "face_motion" ? .07 : 0, DurationSeconds = 2, TransitionSeconds = 0 };
                var result = performance.Dispatch(track, storyEvent, elapsed, false, _ => { });
                if (result.Status != StoryDispatchStatus.Completed)
                    throw new InvalidOperationException($"Candidate {sourceId} failed: {result.Message}");
            }
        }
    }
}
#endif
