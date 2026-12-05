using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Campus.Showcase;
using Newtonsoft.Json.Linq;
using UnityEngine;
using Object = UnityEngine.Object;

namespace Campus.Story
{
    internal readonly struct StoryActorPose
    {
        public Vector3 Position { get; }
        public Quaternion Rotation { get; }
        public Vector3 Scale { get; }

        public StoryActorPose(Vector3 position, Quaternion rotation, Vector3 scale)
        {
            Position = position;
            Rotation = rotation;
            Scale = scale;
        }

        public static StoryActorPose Read(JObject transform) =>
            new(Vector(transform?["position"], Vector3.zero),
                Quaternion.Euler(Vector(transform?["rotation"], Vector3.zero)),
                Vector(transform?["scale"], Vector3.one));

        internal static Vector3 Vector(JToken value, Vector3 fallback) => value is JObject vector
            ? new((float?)vector["x"] ?? fallback.x, (float?)vector["y"] ?? fallback.y, (float?)vector["z"] ?? fallback.z)
            : fallback;

        public static StoryActorPose Mix(StoryActorPose from, StoryActorPose to, float amount) =>
            new(Vector3.LerpUnclamped(from.Position, to.Position, amount),
                Quaternion.SlerpUnclamped(from.Rotation, to.Rotation, amount),
                Vector3.LerpUnclamped(from.Scale, to.Scale, amount));
    }

    public sealed class StoryActorRuntime : IDisposable
    {
        readonly List<Material> materials = new();
        readonly List<Renderer> outlines = new();
        WardrobePart wardrobeBody, wardrobeHead;
        string appearanceOutfitId;
        StorySceneStage sceneStage;
        StoryActorPose layout;
        SkinnedMeshRenderer[] shadowMeshes;
        UnityEngine.Rendering.ShadowCastingMode[] originalShadows;
        StoryActorPose tweenFrom, tweenTo;
        double tweenStart, tweenEnd;
        Func<float, float> layoutCurve;
        Transform head, chest, gazeTarget;
        GameObject headSampleRig;
        Transform headSample;
        Vector3? gazePoint;
        Quaternion gazeOffset = Quaternion.identity, gazeFrom = Quaternion.identity, savedHeadRotation;
        double gazeStart, gazeEnd;
        Transform dialogueTarget;
        Quaternion dialogueOffset = Quaternion.identity, dialogueFrom = Quaternion.identity, savedChestRotation;
        double dialogueGazeStart, dialogueLineStart, dialogueLineEnd;
        double? encounterBreathingTime;
        Pose stageMark;
        Vector3 stagePassage;
        Vector3 stageMotionDirection;
        float[] stageProgress;
        double stageStart, stageDuration;
        bool stageMoving, enteringStage;
        bool gazeApplied, chestApplied, dialogueAttention, speaking;
        GameObject handheldModel, handheldPrefab;
        Transform phoneGrip;
        Material handheldMaterial;
        double handheldShowAt, handheldHideAt, handheldPoseUntil;
        bool disposed;

        public string ActorSlotId { get; }
        public string CharacterId { get; }
        public string OutfitId { get; }
        internal string AppearanceOutfitId => wardrobeBody?.OutfitId ?? appearanceOutfitId;
        public GameObject ActorRoot { get; }
        public GameObject Model { get; private set; }
        public ShowcaseReactionPlayer Reactions { get; private set; }
        internal StoryActorPose InitialLayout { get; }
        internal string ExpressionEventId { get; set; }
        internal bool IsPresent { get; private set; } = true;
        internal float HeadTurnScale { private get; set; } = 1f;
        internal Vector3 ModelHeadPosition => head != null ? head.position : ActorRoot.transform.position + Vector3.up * 1.42f;

        internal bool TryHeadMotion(AnimationClip clip, double offset, double duration, double speed, out Bounds bounds)
        {
            bounds = new Bounds(ModelHeadPosition, Vector3.zero);
            if (head == null || !head.IsChildOf(Model.transform)) return false;
            if (headSampleRig == null)
            {
                headSampleRig = new GameObject("Head motion sample") { hideFlags = HideFlags.HideAndDontSave };
                var animator = headSampleRig.AddComponent<Animator>();
                animator.cullingMode = AnimatorCullingMode.AlwaysAnimate;
                var chain = new Stack<Transform>();
                for (var bone = head; bone != Model.transform; bone = bone.parent) chain.Push(bone);
                headSample = headSampleRig.transform;
                foreach (var bone in chain)
                {
                    var sample = new GameObject(bone.name).transform;
                    sample.SetParent(headSample, false);
                    sample.SetLocalPositionAndRotation(bone.localPosition, bone.localRotation);
                    sample.localScale = bone.localScale;
                    headSample = sample;
                }
            }
            float start = Mathf.Clamp((float)offset, 0, clip.length);
            float end = Mathf.Min(clip.length, start + (float)(duration * speed));
            const int samples = 13;
            for (int index = 0; index < samples; index++)
            {
                float time = Mathf.Min(Mathf.Lerp(start, end, index / (samples - 1f)), clip.length - .0001f);
                clip.SampleAnimation(headSampleRig, Mathf.Max(0, time));
                bounds.Encapsulate(Model.transform.TransformPoint(headSample.position));
            }
            float height = Mathf.Max(.8f, ModelHeadPosition.y - ActorRoot.transform.position.y);
            return bounds.size.y >= height * .11f || new Vector2(bounds.size.x, bounds.size.z).magnitude >= height * .19f;
        }

        internal void SetPresence(bool visible)
        {
            if (IsPresent == visible) return;
            IsPresent = visible;
            foreach (var renderer in Model.GetComponentsInChildren<Renderer>(true))
                renderer.forceRenderingOff = !visible;
        }

        public static Transform EnsurePhoneGrip(GameObject model)
        {
            var hand = model.GetComponentsInChildren<Transform>(true).FirstOrDefault(bone => bone.name == "RightHand");
            if (hand == null) return null;
            const string name = "RightHand1_I";
            var grip = hand.Find(name);
            if (grip != null) return grip;
            grip = new GameObject(name).transform;
            grip.SetParent(hand, false);
            return grip;
        }

        internal bool SetHandheld(GameObject prefab, JToken grip, Vector3? phoneOffset, double showAt, double hideAt, double poseUntil,
            ShowcaseApp app)
        {
            string wristName = (string)grip["parent"];
            var mount = phoneOffset.HasValue ? phoneGrip :
                Model.GetComponentsInChildren<Transform>(true).FirstOrDefault(bone => bone.name == wristName);
            if (mount == null) return false;
            if (handheldPrefab != prefab)
            {
                ClearHandheld();
                handheldModel = Object.Instantiate(prefab, mount, false);
                handheldModel.SetActive(false);
                handheldPrefab = prefab;
                var renderer = handheldModel.GetComponentInChildren<MeshRenderer>(true);
                handheldMaterial = renderer.material;
                materials.Add(handheldMaterial);
                WardrobePlanarReflections.SetActorLayer(handheldModel);
                RefreshSceneLighting(app);
            }
            else handheldModel.transform.SetParent(mount, false);

            if (phoneOffset.HasValue)
                handheldModel.transform.localPosition = phoneOffset.Value;
            else
            {
                var position = grip["position"].Values<float>().ToArray();
                var rotation = grip["rotation"].Values<float>().ToArray();
                var scale = grip["scale"].Values<float>().ToArray();
                handheldModel.transform.SetLocalPositionAndRotation(new Vector3(position[0], position[1], position[2]),
                    new Quaternion(rotation[0], rotation[1], rotation[2], rotation[3]));
                handheldModel.transform.localScale = new Vector3(scale[0], scale[1], scale[2]);
            }
            handheldShowAt = showAt;
            handheldHideAt = hideAt;
            handheldPoseUntil = poseUntil;
            return true;
        }

        internal void SampleHandheld(double time)
        {
            if (handheldModel == null) return;
            bool visible = IsPresent && time >= handheldShowAt && time < handheldHideAt;
            if (handheldModel.activeSelf != visible)
            {
                handheldModel.SetActive(visible);
                Debug.Log($"STORY_HANDHELD_VISIBLE slot={ActorSlotId} model={handheldPrefab.name} visible={visible} time={time:F3}");
            }
        }

        internal void ClearHandheld()
        {
            if (handheldModel == null) return;
            if (handheldModel.activeSelf)
                Debug.Log($"STORY_HANDHELD_VISIBLE slot={ActorSlotId} model={handheldPrefab.name} visible=False");
            handheldModel.SetActive(false);
            Object.Destroy(handheldModel);
            materials.Remove(handheldMaterial);
            Object.Destroy(handheldMaterial);
            handheldModel = handheldPrefab = null;
            handheldMaterial = null;
        }

        internal void MarkStage()
        {
            stageMoving = false;
            var anchor = ActorRoot.transform;
            stageMark = new Pose(anchor.position, anchor.rotation);
        }

        internal Vector3 StagePosition => stageMark.position;
        internal void BeginStageMove(bool enter, Vector3 passage, Vector3 motionDirection, float[] progress,
            double start, double duration, double time)
        {
            enteringStage = enter;
            stageMoving = true;
            stagePassage = passage;
            stageMotionDirection = motionDirection;
            stageProgress = progress;
            stageStart = start;
            stageDuration = duration;
            ResetGaze();
            SetPresence(true);
            SampleStageMove(time);
        }

        internal void SampleStageMove(double time)
        {
            if (!stageMoving) return;
            float progress = Mathf.Clamp01((float)((time - stageStart) / stageDuration));
            var offset = stagePassage - stageMark.position;
            var direction = enteringStage ? -offset : offset;
            Quaternion rotation = stageMark.rotation;
            if (direction.sqrMagnitude > .01f)
            {
                var walking = Quaternion.LookRotation(direction, Vector3.up) *
                    Quaternion.Inverse(Quaternion.LookRotation(stageMotionDirection, Vector3.up));
                float turn = enteringStage ? Mathf.SmoothStep(0, 1, (progress - .72f) / .28f)
                    : 1 - Mathf.SmoothStep(0, 1, progress / .24f);
                rotation = Quaternion.Slerp(walking, stageMark.rotation, turn);
            }
            float travel = Mathf.SmoothStep(0, 1, progress);
            if (stageProgress is { Length: > 1 })
            {
                float index = progress * (stageProgress.Length - 1);
                int left = Mathf.Min(Mathf.FloorToInt(index), stageProgress.Length - 2);
                travel = Mathf.Lerp(stageProgress[left], stageProgress[left + 1], index - left);
            }
            var position = Vector3.Lerp(stageMark.position, stagePassage, enteringStage ? 1 - travel : travel);
            ActorRoot.transform.SetPositionAndRotation(position, rotation);
            if (progress < 1) return;
            stageMoving = false;
            SetPresence(enteringStage);
            Debug.Log($"STORY_STAGE_PRESENCE slot={ActorSlotId} present={IsPresent} time={time:F3}");
        }

        internal StoryActorRuntime(ShowcaseApp app, StoryActor actor, Transform placement = null)
        {
            ActorSlotId = actor.SlotId;
            CharacterId = actor.CharacterId;
            OutfitId = actor.OutfitId;
            ActorRoot = new GameObject("Story Actor " + actor.SlotId);
            ActorRoot.transform.SetParent(placement != null ? placement : app.transform, false);
            InitialLayout = StoryActorPose.Read(actor.InitialState);
        }

        internal void Bind(ShowcaseApp app, ShowcaseCharacter entry, GameObject prefab,
            ShowcaseReactionProfile motion, ShowcaseFaceDetailProfile face, ShowcaseOriginalPhysicsProfile physics,
            ShowcaseCharacter appearance = null)
        {
            appearance ??= entry;
            appearanceOutfitId = appearance.id;
            Model = Object.Instantiate(prefab, ActorRoot.transform, false);
            Model.name = "Character_" + OutfitId;
            phoneGrip = EnsurePhoneGrip(Model);
            var body = Model.AddComponent<ShowcaseOriginalPhysicsPlayer>();
            body.CaptureInitialTransforms();
            ShowcaseApp.BuildMaterialInstances(Model, materials, outlines);
            Reactions = app.BindActorReactions(Model, entry, motion, null);
            if (!Reactions.IsReady)
                throw new InvalidOperationException("角色动作图没有完成加载 " + OutfitId);
            app.BindActorFaceDetails(Model, Reactions, face);
            foreach (var bone in Model.GetComponentsInChildren<Transform>(true))
            {
                if (head == null && bone.name is ("Head" or "Bip001 Head")) head = bone;
                if (chest == null && bone.name is ("Chest" or "Spine2" or "Bip001 Spine1")) chest = bone;
            }
            Reactions.AuthoredPoseEvaluating += RestoreHead;
            Reactions.AuthoredPoseEvaluated += ApplyHead;
            ShowcaseApp.NormalizePlacement(Model, ActorRoot.transform, appearance.height, outlines);
            if (physics != null)
            {
                body.Initialize(physics, Reactions);
                Reactions.OriginalPhysics = body;
            }
            app.ApplyActorLighting(materials, sunset: false);
            CaptureShadows();
            foreach (var outline in outlines) outline.enabled = app.IsOutlineEnabled;
            SetLayout(InitialLayout);
        }

        internal IEnumerator EquipSavedLook(ShowcaseApp app, ShowcaseCharacter appearance, SavedWardrobeLook look)
        {
            if (look.outfitId == appearance.id && string.IsNullOrEmpty(look.headId)) yield break;
            wardrobeBody = new WardrobePart(headPart: false);
            wardrobeHead = new WardrobePart(headPart: true);
            yield return WardrobePart.EquipSavedLook(Model, appearance, look, wardrobeBody, wardrobeHead);
            wardrobeBody.SetOutline(app.IsOutlineEnabled);
            wardrobeHead.SetOutline(app.IsOutlineEnabled);
            CaptureShadows();
            RefreshSceneLighting(app);
        }

        void CaptureShadows()
        {
            shadowMeshes = Array.FindAll(Model.GetComponentsInChildren<SkinnedMeshRenderer>(true),
                mesh => !mesh.name.StartsWith("Outline_", StringComparison.OrdinalIgnoreCase));
            originalShadows = Array.ConvertAll(shadowMeshes, mesh => mesh.shadowCastingMode);
        }

        internal StoryActorPose ReadLayout() => layout;

        internal void SetCastPoint(Vector3 position)
        {
            if (sceneStage != null) ActorRoot.transform.position = position;
            else ActorRoot.transform.localPosition = position;
        }

        internal Vector3 PointInActorSpace(Vector3 point) => ActorRoot.transform.TransformPoint(point);

        internal void ApplyExplorationLighting(ShowcaseApp app)
        {
            WardrobePlanarReflections.SetActorLayer(Model);
            for (int i = 0; i < shadowMeshes.Length; i++)
                if (app.ExplorationHasActorShadows)
                    shadowMeshes[i].shadowCastingMode = UnityEngine.Rendering.ShadowCastingMode.On;
            RefreshSceneLighting(app);
        }

        internal void SetSceneStage(StorySceneStage stage, ShowcaseApp app)
        {
            sceneStage = stage;
            if (stage != null)
                WardrobePlanarReflections.SetActorLayer(Model);
            for (int i = 0; i < shadowMeshes.Length; i++)
                shadowMeshes[i].shadowCastingMode = stage?.HasActorShadows == true
                    ? UnityEngine.Rendering.ShadowCastingMode.On : originalShadows[i];
            RefreshSceneLighting(app);
            ApplyLayout(layout);
        }

        internal void RefreshSceneLighting(ShowcaseApp app)
        {
            if (sceneStage == null)
            {
                app.ApplyActorLighting(materials, sunset: false);
                if (wardrobeBody != null) app.ApplyActorLighting(wardrobeBody.Materials, sunset: false);
                if (wardrobeHead != null) app.ApplyActorLighting(wardrobeHead.Materials, sunset: false);
            }
            else
                foreach (var material in materials)
                    sceneStage.ActorLighting.ApplyActorLighting(material);
        }

        internal void SetLayout(StoryActorPose pose)
        {
            layoutCurve = null;
            ApplyLayout(pose);
        }

        internal void StartLayout(StoryActorPose from, StoryActorPose to, double start, double duration,
            Func<float, float> curve, double currentTime)
        {
            tweenFrom = from;
            tweenTo = to;
            tweenStart = start;
            tweenEnd = start + duration;
            layoutCurve = curve;
            SampleLayout(currentTime);
        }

        internal void SampleLayout(double time)
        {
            if (layoutCurve == null || ActorRoot == null) return;
            if (time >= tweenEnd)
            {
                ApplyLayout(StoryActorPose.Mix(tweenFrom, tweenTo, layoutCurve(1)));
                layoutCurve = null;
                return;
            }
            float progress = Mathf.Clamp01((float)((time - tweenStart) / (tweenEnd - tweenStart)));
            ApplyLayout(StoryActorPose.Mix(tweenFrom, tweenTo, layoutCurve(progress)));
        }

        internal void ApplyLayout(StoryActorPose pose)
        {
            if (ActorRoot == null) return;
            layout = pose;
            var anchor = ActorRoot.transform;
            if (sceneStage != null)
                anchor.SetPositionAndRotation(sceneStage.ActorPoint(pose.Position), sceneStage.WorldRotation(pose.Rotation));
            else
                anchor.SetLocalPositionAndRotation(pose.Position, pose.Rotation);
            anchor.localScale = pose.Scale;
        }

        internal bool SetGaze(StoryActorRuntime target, bool toChest, Vector3? stagePoint, bool stop,
            double start, double duration)
        {
            if (head == null || (!stop && stagePoint == null && target?.head == null)) return false;
            gazeFrom = gazeOffset;
            gazeTarget = stop || target == null ? null : toChest ? target.chest ?? target.head : target.head;
            gazePoint = stop ? null : stagePoint;
            gazeStart = start;
            gazeEnd = duration > 0 ? start + duration : double.PositiveInfinity;
            return true;
        }

        void RestoreHead()
        {
            if (gazeApplied && head != null) head.localRotation = savedHeadRotation;
            if (chestApplied && chest != null) chest.localRotation = savedChestRotation;
            gazeApplied = chestApplied = false;
        }

        internal void SetDialogueAttention(StoryActorRuntime target, bool speaks, double start, double duration)
        {
            var targetHead = target?.head;
            if (targetHead != dialogueTarget)
            {
                dialogueTarget = targetHead;
                dialogueFrom = dialogueOffset;
                dialogueGazeStart = start;
            }
            dialogueAttention = true;
            speaking = speaks;
            dialogueLineStart = start;
            dialogueLineEnd = start + duration;
        }

        internal void AdvanceEncounterBreathing(float delta)
        {
            if (!Reactions.IsStoryPaused)
                encounterBreathingTime = encounterBreathingTime.GetValueOrDefault() + delta;
        }

        void ApplyHead()
        {
            if (head == null || !Reactions.IsStoryPerformance) return;
            const double transition = .22;
            double time = Reactions.StoryTime;
            if (handheldModel != null && time < handheldPoseUntil) return;
            var desired = Quaternion.identity;
            if (dialogueAttention)
            {
                Quaternion target = dialogueTarget != null
                    ? AimAt(dialogueTarget.position, 24, 10)
                    : Quaternion.identity;
                float blend = Mathf.SmoothStep(0, 1, (float)((time - dialogueGazeStart) / .4));
                dialogueOffset = Quaternion.Slerp(dialogueFrom, target, blend);
                desired = dialogueOffset;
            }
            if (gazeTarget != null || gazePoint.HasValue)
            {
                var authored = AimAt(gazeTarget != null ? gazeTarget.position : gazePoint.Value, 38, 16);
                float release = Mathf.SmoothStep(0, 1, Mathf.Clamp01((float)((time - gazeEnd) / transition)));
                desired = Quaternion.Slerp(authored, desired, release);
            }
            float entry = Mathf.SmoothStep(0, 1, Mathf.Clamp01((float)((time - gazeStart) / transition)));
            gazeOffset = Quaternion.Slerp(gazeFrom, desired, entry);
            Quaternion headOffset = gazeOffset;
            if (dialogueAttention)
                headOffset *= DialogueMovement(time);
            headOffset = Quaternion.Slerp(Quaternion.identity, headOffset, HeadTurnScale);
            if (headOffset == Quaternion.identity) return;
            savedHeadRotation = head.localRotation;
            var space = ActorRoot.transform.rotation;
            head.rotation = space * headOffset * Quaternion.Inverse(space) * head.rotation;
            gazeApplied = true;
        }

        Quaternion AimAt(Vector3 target, float maxYaw, float maxPitch)
        {
            var delta = target - head.position;
            if (delta.sqrMagnitude <= .001f) return Quaternion.identity;
            var local = ActorRoot.transform.InverseTransformDirection(delta.normalized);
            float yaw = Mathf.Clamp(Mathf.Atan2(local.x, local.z) * Mathf.Rad2Deg, -maxYaw, maxYaw);
            float pitch = Mathf.Clamp(-Mathf.Asin(Mathf.Clamp(local.y, -1, 1)) * Mathf.Rad2Deg, -maxPitch, maxPitch);
            return Quaternion.Euler(pitch, yaw, 0);
        }

        Quaternion DialogueMovement(double time)
        {
            float availableWeight = 1 - Reactions.StoryBodyGestureWeight;
            float breath = Mathf.Sin((float)(encounterBreathingTime ?? time) * 1.65f +
                ActorRoot.transform.localPosition.x * .8f) * Mathf.Max(0, availableWeight - Reactions.HeldPoseIdleWeight);
            float onset = (float)(time - dialogueLineStart);
            float tail = (float)(dialogueLineEnd - time);
            float beat = speaking ? Mathf.SmoothStep(0, 1, onset / .23f) *
                Mathf.SmoothStep(0, 1, tail / .36f) * Mathf.Sin(Mathf.Min(onset, 2f) * 5.4f) * availableWeight : 0;
            if (chest != null && availableWeight > 0)
            {
                savedChestRotation = chest.localRotation;
                chest.localRotation *= Quaternion.Euler(breath * .65f + beat * .95f, 0, breath * .24f);
                chestApplied = true;
            }
            return Quaternion.Euler(breath * .38f + beat * 2.9f, 0, beat * .55f);
        }

        internal void ResetGaze()
        {
            Reactions?.RestoreUnfilteredPose();
            RestoreHead();
            gazeTarget = dialogueTarget = null;
            gazePoint = null;
            gazeFrom = gazeOffset = Quaternion.identity;
            dialogueFrom = dialogueOffset = Quaternion.identity;
            dialogueAttention = speaking = false;
            encounterBreathingTime = null;
        }

        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            layoutCurve = null;
            if (headSampleRig != null) Object.Destroy(headSampleRig);
            ClearHandheld();
            ResetGaze();
            if (Reactions != null)
            {
                Reactions.AuthoredPoseEvaluating -= RestoreHead;
                Reactions.AuthoredPoseEvaluated -= ApplyHead;
            }
            wardrobeBody?.Clear();
            wardrobeHead?.Clear();
            if (ActorRoot != null)
            {
                ActorRoot.SetActive(false);
                Object.Destroy(ActorRoot);
            }
            foreach (var material in materials)
                if (material != null) Object.Destroy(material);
            materials.Clear();
            outlines.Clear();
        }
    }

    internal sealed class StoryActorRuntimeRegistry
    {
        readonly Dictionary<string, StoryActorRuntime> actors = new(StringComparer.Ordinal);

        public IReadOnlyCollection<StoryActorRuntime> Actors => actors.Values;

        public void Register(StoryActorRuntime actor) => actors.Add(actor.ActorSlotId, actor);

        public StoryActorRuntime Get(string slotId) => actors[slotId];

        public bool TryGet(string slotId, out StoryActorRuntime actor)
        {
            if (slotId != null) return actors.TryGetValue(slotId, out actor);
            actor = null;
            return false;
        }

        public bool Remove(string slotId)
        {
            if (!actors.Remove(slotId, out var actor)) return false;
            actor.Dispose();
            return true;
        }

        public void Clear() => DisposeAll();

        public void DisposeAll()
        {
            foreach (var actor in actors.Values) actor.Dispose();
            actors.Clear();
        }
    }
}
