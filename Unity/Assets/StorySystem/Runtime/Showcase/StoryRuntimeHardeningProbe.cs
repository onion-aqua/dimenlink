#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    public static class StoryRuntimeHardeningProbe
    {
        const string Outfit = "fktn-casl-0000";
        const string Voice = "sud_vo_adv_dear_fktn_001_fktn-004";
        const string Background = "env_2d_adv_outschool-townstreet-00-noon";
        static readonly StoryTrack VoiceTrack = new() { TrackId = "voice", Type = "voice", ActorSlotId = "fktn" };

        public static async Task<string[]> Run(ShowcaseApp app)
        {
            Require(Application.isPlaying && app.IsReady, "Open the Showcase scene in Play Mode.");
            var errors = new List<string>();
            var results = new List<string>();
            Application.logMessageReceived += OnLog;
            try
            {
                var curves = CheckCorpus(results);
                await CheckTweenPlayback(app, curves["actortween"], curves["cameratween"], results);
                foreach (string scenario in new[] { "finished", "playing", "paused", "camera first", "session first" })
                    await CheckDestruction(app, scenario, results);
                await CheckRepeatedDispose(app, results);
                Require(errors.Count == 0, string.Join("\n", errors));
                return results.ToArray();
            }
            finally { Application.logMessageReceived -= OnLog; }

            void OnLog(string message, string trace, LogType type)
            {
                if (type is LogType.Exception or LogType.Error)
                    errors.Add(message + "\n" + trace);
            }
        }

        static Dictionary<string, JToken> CheckCorpus(List<string> results)
        {
            var examples = new Dictionary<string, JToken>();
            var totals = new Dictionary<string, int> { ["actortween"] = 0, ["cameratween"] = 0 };
            int keyCount = 0;
            string directory = Path.Combine(Application.dataPath, "StorySystem", "Imported");
            foreach (string path in Directory.GetFiles(directory, "adv_*.json"))
            {
                var script = StoryJson.Read<StoryScript>(File.ReadAllText(path));
                foreach (var item in script.Tracks.SelectMany(track => track.Events))
                {
                    if (!totals.ContainsKey(item.Operation)) continue;
                    var data = item.Data?["ease"];
                    string source = $"{item.Source?.File}:{item.Source?.Line} ({item.EventId})";
                    Require(StoryEase.TryRead(data, out var ease, out string failure), source + " " + failure);
                    if (data is not JObject authored) continue;
                    Require(ease.Curve != null, source + " missing Unity curve");
                    totals[item.Operation]++;
                    if ((script.ScriptId == "adv_dear_atbm_001" && item.Source?.Line == 24) ||
                        (script.ScriptId == "adv_dear_hkne_000-01-horizontal" && item.Source?.Line == 757))
                        examples.Add(item.Operation, authored);
                    var raw = (JArray)authored["value"]["_curve"]["m_Curve"];
                    var keys = ease.Curve.keys;
                    Require(raw.Count == keys.Length, source + " keyframe count");
                    for (int i = 0; i < keys.Length; i++)
                    {
                        var key = keys[i];
                        var expected = raw[i];
                        Require(key.time == (float)expected["time"] && key.value == (float)expected["value"] &&
                            key.inTangent == (float)expected["inSlope"] && key.outTangent == (float)expected["outSlope"] &&
                            key.inWeight == (float)expected["inWeight"] && key.outWeight == (float)expected["outWeight"] &&
                            (int)key.weightedMode == (int)expected["weightedMode"], source + $" keyframe {i}");
                        keyCount++;
                    }
                    Require(!float.IsNaN(ease.Evaluate(.37f)), source + " evaluation failed");
                }
            }
            Require(totals["actortween"] == 22 && totals["cameratween"] == 215, "Expected 237 authored tweens.");
            results.Add($"Corpus compatibility: 22 actor and 215 camera tweens, {keyCount} keyframes retained.");

            var expectedEases = new (string name, float expected)[]
            {
                ("Linear", .25f), ("OutSine", .38268343f), ("OutQuad", .4375f),
                ("InOutSine", .14644661f), ("InSine", .07612047f), ("InQuad", .0625f)
            };
            foreach (var (name, expected) in expectedEases)
                Require(StoryEase.TryRead(new JValue(name), out var ease, out _) &&
                    Mathf.Abs(ease.Evaluate(.25f) - expected) < .00001f, name);
            Require(!StoryEase.TryRead(new JValue("UnknownEase"), out _, out string nameError) &&
                nameError.Contains("UnknownEase"), "unknown ease diagnostic");
            Require(!StoryEase.TryRead(JObject.Parse("{\"type\":\"AnimationCurve\",\"value\":{}}"),
                out _, out string shapeError) && shapeError.Contains("AnimationCurve"), "invalid curve diagnostic");

            var weighted = examples["cameratween"].DeepClone();
            var middle = ((JArray)weighted["value"]["_curve"]["m_Curve"])[1];
            middle["weightedMode"] = (int)WeightedMode.Both;
            Require(StoryEase.TryRead(weighted, out var weightedEase, out _) &&
                weightedEase.Curve.keys[1].weightedMode == WeightedMode.Both &&
                weightedEase.Curve.keys[1].outWeight == (float)middle["outWeight"], "weighted keyframe");
            results.Add("Six named eases, a weighted multipoint curve, and unknown-name and invalid-shape diagnostics passed.");
            return examples;
        }

        static async Task CheckTweenPlayback(ShowcaseApp app, JToken actorCurve, JToken cameraCurve,
            List<string> results)
        {
            var script = MakeScript();
            script.Tracks.Add(LayoutTrack("actor_layout", "fktn", actorCurve));
            script.Tracks.Add(LayoutTrack("camera", null, cameraCurve));
            StoryEase.TryRead(actorCurve, out var actorEase, out _);
            StoryEase.TryRead(cameraCurve, out var cameraEase, out _);
            string instanceId = "phase2a_curve_" + Guid.NewGuid().ToString("N");
            var session = await LoadSession(app, script, instanceId);
            try
            {
                Require(session.Player.Play(), "start curve timeline");
                await WaitFor(() => session.Player.CurrentTimeSeconds >= .85, "curve timeline");
                await Task.Yield();
                Require(session.Player.Pause(), "pause curve timeline");
                double time = session.Player.CurrentTimeSeconds;
                CheckPoses(time);
                await Task.Yield();
                await Task.Yield();
                Require(session.Player.CurrentTimeSeconds == time, "paused curve clock");
                CheckPoses(time);
                Require(session.Player.SaveProgress(), "save curve timeline");
                session.Load(script, instanceId, restore: true);
                await WaitFor(() => !session.IsLoading, "restore curve timeline");
                Require(session.Error == null && session.Player.State == StoryPlayerState.Paused &&
                    session.Player.CurrentTimeSeconds == time, "restore paused curve clock");
                CheckPoses(time);
                Require(session.Player.Resume(), "resume restored curve");
                await WaitFor(() => session.Player.CurrentTimeSeconds >= time + .12, "resumed curve timeline");
                await Task.Yield();
                CheckPoses(session.Player.CurrentTimeSeconds);
                Require(session.Player.Diagnostics.All(d => d.Code != "event_failed"), "curve dispatch reported failure");
                results.Add("Actor and camera position followed authored curves through pause, save, reload, and resume.");
            }
            finally
            {
                Object.Destroy(session);
                PlayerPrefs.DeleteKey("Campus.Story.Progress." + instanceId);
                PlayerPrefs.Save();
            }
            await WaitFor(() => session == null, "destroy curve session");

            void CheckPoses(double seconds)
            {
                float amount = (float)(seconds / 4);
                float actorX = Actor(session).ActorRoot.transform.localPosition.x;
                float cameraX = app.viewerCamera.transform.position.x;
                Require(Mathf.Abs(actorX - 3 * actorEase.Evaluate(amount)) < .025f, "actor curve position");
                Require(Mathf.Abs(cameraX - 3 * cameraEase.Evaluate(amount)) < .025f, "camera curve position");
                Require(Mathf.Abs(cameraX - 3 * amount) > .05f, "camera curve should move nonlinearly");
            }
        }

        static async Task CheckDestruction(ShowcaseApp app, string scenario, List<string> results)
        {
            var camera = app.viewerCamera;
            Camera temporary = null;
            if (scenario is "camera first" or "session first")
            {
                temporary = new GameObject("Story test camera", typeof(Camera)).GetComponent<Camera>();
                temporary.enabled = false;
                app.viewerCamera = temporary;
            }
            var script = MakeScript(scenario == "finished" ? .01 : 10);
            script.Tracks.Add(new StoryTrack { TrackId = "voice", Type = "voice", ActorSlotId = "fktn",
                Events = new() { VoiceEvent(scenario == "finished" ? 5 : 0) } });
            script.Tracks.Add(new StoryTrack { TrackId = "background", Type = "background",
                Events = new() { new StoryEvent { EventId = "test_background", SourceAssetId = Background } } });
            ShowcaseStorySession session = null;
            try
            {
                session = await LoadSession(app, script, "phase2a_" + scenario.Replace(' ', '_'));
                var player = session.Player;
                Require(player.Play() && player.PendingVoiceCount == 1, scenario + " voice start");
                var actor = Actor(session);
                var root = actor.ActorRoot;
                var voice = actor.Reactions.ActiveSpeechSource;
                var backdrop = app.viewerCamera.transform.Find("Story Background");
                Require(voice != null && backdrop != null, scenario + " live audio and backdrop");
                var material = backdrop.GetComponent<MeshRenderer>().sharedMaterial;
                if (scenario == "finished")
                {
                    await WaitFor(() => player.State == StoryPlayerState.Completed, "natural story completion");
                    Require(player.PendingVoiceCount == 0 && (voice == null || !voice.isPlaying), "completed voice cleanup");
                }
                if (scenario == "paused")
                    Require(player.Pause() && player.State == StoryPlayerState.Paused, "pause before destroying session");
                if (scenario == "camera first")
                {
                    Object.Destroy(temporary.gameObject);
                    await WaitFor(() => temporary == null, "destroy camera before session");
                }
                Object.Destroy(session);
                await WaitFor(() => session == null && root == null && voice == null && material == null,
                    scenario + " resource disposal");
                Require(!app.IsInterfaceBlocked &&
                    player.PendingVoiceCount == 0 && player.Diagnostics.All(d => d.Code != "presentation_cleanup_failed"),
                    scenario + " cleanup state");
                if (scenario == "session first")
                {
                    Require(temporary != null, "session disposal destroyed its surviving camera");
                    Object.Destroy(temporary.gameObject);
                    await WaitFor(() => temporary == null, "destroy camera after session");
                }
                results.Add($"Play Mode destruction while {scenario}: audio, UI, and backdrop released.");
            }
            finally
            {
                if (session != null) Object.Destroy(session);
                if (temporary != null) Object.Destroy(temporary.gameObject);
                app.viewerCamera = camera;
            }
        }

        static async Task CheckRepeatedDispose(ShowcaseApp app, List<string> results)
        {
            int callbacks = 0;
            var script = MakeScript();
            var session = await LoadSession(app, script, "phase2a_repeat_dispose");
            var actor = Actor(session);
            var actors = new StoryActorRuntimeRegistry();
            actors.Register(actor);
            var dispatcher = new ShowcaseStoryDispatcher(app, StoryAssetRegistry.LoadDefault(), actors, _ => { });
            try
            {
                dispatcher.Prepare(script);
                var voice = dispatcher.Dispatch(VoiceTrack, VoiceEvent(0), 0, false, _ => callbacks++);
                Require(voice.Status == StoryDispatchStatus.Pending, "direct disposal voice started");
                var replacement = VoiceEvent(0);
                replacement.EventId = "test_voice_replacement";
                Require(dispatcher.Dispatch(VoiceTrack, replacement, 0, false, _ => callbacks++).Status ==
                    StoryDispatchStatus.Pending, "replacement queued a canceled voice callback");
                var rejected = LayoutTrack("camera", null, new JValue("UnknownEase"));
                var result = dispatcher.Dispatch(rejected, rejected.Events[0], 0, false, _ => { });
                Require(result.Status == StoryDispatchStatus.Skipped && result.Message.Contains("UnknownEase") &&
                    result.Message.Contains(rejected.Events[0].EventId), "dispatch diagnostic for unsupported ease");
                rejected = LayoutTrack("actor_layout", "fktn", new JArray());
                result = dispatcher.Dispatch(rejected, rejected.Events[0], 0, false, _ => { });
                Require(result.Status == StoryDispatchStatus.Skipped && result.Message.Contains("AnimationCurve") &&
                    result.Message.Contains(rejected.Events[0].EventId), "dispatch diagnostic for invalid ease shape");
                var audio = actor.Reactions.ActiveSpeechSource;
                dispatcher.Dispose();
                dispatcher.Dispose();
                dispatcher.Reset();
                dispatcher.Tick(10);
                await WaitFor(() => audio == null, "idempotent audio disposal");
                Require(callbacks == 0 && (actor.Reactions == null || !actor.Reactions.IsStoryPerformance),
                    "repeat disposal canceled callbacks");
                results.Add("Repeated Dispose and Reset released audio without invoking its canceled callback.");
            }
            finally
            {
                dispatcher.Dispose();
                if (session != null) Object.Destroy(session);
            }
            await WaitFor(() => session == null, "destroy repeated disposal test session");
        }

        static StoryActorRuntime Actor(ShowcaseStorySession session)
        {
            Require(session.TryGetActor("fktn", out var actor), "琴音剧情演员尚未绑定。");
            return actor;
        }

        static StoryScript MakeScript(double end = 10) => new()
        {
            ScriptId = "phase2a_runtime",
            EntryNodeId = "opening",
            Actors = new() { new StoryActor { SlotId = "fktn", CharacterId = "fktn", OutfitId = Outfit } },
            Nodes = new()
            {
                new StoryNode { NodeId = "opening", Type = "narration", Text = "剧情运行时测试", NextNodeId = "end" },
                new StoryNode { NodeId = "end", Type = "end", SourceTimeSeconds = end }
            }
        };

        static StoryEvent VoiceEvent(double clipIn) => new()
        {
            EventId = "test_voice", SourceAssetId = Voice, ClipInSeconds = clipIn
        };

        static StoryTrack LayoutTrack(string type, string slot, JToken ease)
        {
            JObject Pose(float x)
            {
                var position = new JObject { ["x"] = x, ["y"] = 0, ["z"] = 0 };
                return slot == null
                    ? new JObject { ["transform"] = new JObject { ["position"] = position } }
                    : new JObject { ["position"] = position };
            }
            return new StoryTrack
            {
                Type = type, TrackId = type, ActorSlotId = slot,
                Events = new()
                {
                    new StoryEvent { EventId = "test_" + type, DurationSeconds = 4,
                        Operation = slot == null ? "cameratween" : "actortween",
                        Data = new JObject { ["from"] = Pose(0), ["to"] = Pose(3), ["ease"] = ease.DeepClone() } }
                }
            };
        }

        static async Task<ShowcaseStorySession> LoadSession(ShowcaseApp app, StoryScript script, string instanceId)
        {
            var session = app.gameObject.AddComponent<ShowcaseStorySession>();
            session.Load(script, instanceId);
            try
            {
                await WaitFor(() => !session.IsLoading, "load Showcase story", 38);
                Require(session.Player?.State == StoryPlayerState.Ready, session.Error ?? "story did not become ready");
                return session;
            }
            catch
            {
                Object.Destroy(session);
                throw;
            }
        }

        static async Task WaitFor(Func<bool> predicate, string description, double timeout = 8)
        {
            double deadline = Time.realtimeSinceStartupAsDouble + timeout;
            while (!predicate())
            {
                if (Time.realtimeSinceStartupAsDouble >= deadline)
                    throw new InvalidOperationException("Timed out: " + description);
                await Task.Yield();
            }
        }

        static void Require(bool condition, string message)
        {
            if (!condition) throw new InvalidOperationException(message);
        }
    }
}
#endif
