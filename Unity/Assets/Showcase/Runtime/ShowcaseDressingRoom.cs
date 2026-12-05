using System;
using System.Collections;
using System.Linq;
using UnityEngine;
using UnityEngine.Animations;
using UnityEngine.Playables;

namespace Campus.Showcase
{
    public sealed class ShowcaseDressingRoom : MonoBehaviour
    {
        // The baked room and the source layout differ by a half turn around Y.
        static readonly Quaternion SourceToRoom = Quaternion.AngleAxis(180f, Vector3.up);

        public Transform stand, entrance, inside;
        public WardrobePerformance performance;

        Transform placement;
        Camera cameraView;
        AudioSource voice;
        WardrobeActor actor;
        WardrobePart wardrobeHead;
        Coroutine greeting;
        Transform curtain;
        WardrobePerformance.CameraTrack shot;
        float shotTime;
        bool cameraFramed;

        internal void Initialize(Transform characterPlacement, Camera viewer, WardrobePart wardrobeHead,
                                 bool exploring = false)
        {
            placement = characterPlacement;
            cameraView = viewer;
            this.wardrobeHead = wardrobeHead;
            if (!exploring)
            {
                stand.position = StandPosition;
                curtain = transform.Find("Noon Environment/NoonRoom/Dressing booth curtain");
            }
            voice = gameObject.AddComponent<AudioSource>();
            voice.playOnAwake = false;
            voice.spatialBlend = 0f;
            voice.volume = .85f;
            if (!exploring) PlaceAtStand();
        }

        internal void Bind(GameObject model, string outfitId, ShowcaseOriginalPhysicsPlayer physics,
                           WardrobePackedOutfit packed = null)
        {
            ReleaseActor();
            var outfit = ResolveOutfit(outfitId, packed);
            var face = packed?.faceDetails ??
                Resources.Load<ShowcaseFaceDetailProfile>("Showcase/FaceDetails/" + outfitId.Split('-')[0]);
            ShowcaseFaceDetailPlayer faceDetails = null;
            if (face != null)
            {
                faceDetails = model.AddComponent<ShowcaseFaceDetailPlayer>();
                faceDetails.InitializeForWardrobe(face, cameraView, voice);
                if (!faceDetails.IsReady)
                {
                    Destroy(faceDetails);
                    faceDetails = null;
                }
            }
            actor = new WardrobeActor(model, outfit, physics, faceDetails);
            actor.SetVisible(!Changing);
        }

        internal bool CanAnimate(string outfitId, WardrobePackedOutfit packed)
        {
            var outfit = ResolveOutfit(outfitId, packed);
            return outfit != null && outfit.idle != null && outfit.walk != null &&
                outfit.changing != null && outfit.reveal != null;
        }

        WardrobePerformance.Outfit ResolveOutfit(string outfitId, WardrobePackedOutfit packed) =>
            packed?.performance ?? Array.Find(performance.outfits, candidate => candidate.id == outfitId);

        internal void RefreshOutfitPose(string outfitId)
        {
            if (!Changing) actor?.Idle(outfitId);
        }

        internal void ReleaseActor()
        {
            StopGreeting();
            actor?.Dispose();
            actor = null;
        }

        internal void PlaceAtStand()
        {
            placement.SetPositionAndRotation(stand.position, FacingCamera);
        }

        internal void PlaceForExploration(Vector3 position, Vector3 visitor)
        {
            placement.SetPositionAndRotation(position, Heading(visitor - position));
        }

        internal void FaceVisitor(Vector3 visitor, float delta)
        {
            Vector3 direction = Vector3.ProjectOnPlane(visitor - placement.position, Vector3.up);
            if (direction.sqrMagnitude < .0001f) return;
            var target = Quaternion.LookRotation(direction);
            placement.rotation = ShowcasePoseTracking.Follow(placement.rotation, target, delta, .12f, 145f);
        }

        internal bool TryGreet(string outfitId)
        {
            if (actor == null || Changing || greeting != null) return false;
            string role = outfitId.Split('-')[0];
            var act = Array.Find(performance.characterActs ?? Array.Empty<WardrobePerformance.CharacterAct>(),
                candidate => candidate.characterId == role);
            var motion = ChooseMotion(actor.Outfit.characterReveal ?? act?.reveal, actor.Outfit.reveals, outfitId);
            float duration = PlayChangeMotion(motion, actor.Outfit.reveal, "greeting", outfitId);
            greeting = StartCoroutine(FinishGreeting(outfitId, duration));
            return true;
        }

        IEnumerator FinishGreeting(string outfitId, float duration)
        {
            yield return new WaitForSecondsRealtime(duration);
            actor?.Idle(outfitId);
            greeting = null;
        }

        void StopGreeting()
        {
            if (greeting == null) return;
            StopCoroutine(greeting);
            greeting = null;
        }

        internal void EndExploration()
        {
            if (greeting != null)
            {
                StopGreeting();
                actor?.Idle();
            }
            PlaceAtStand();
            cameraFramed = false;
        }

        internal Vector3 StandPosition => Vector3.MoveTowards(stand.position, entrance.position, .16f);

        internal Quaternion FacingCamera
        {
            get
            {
                var outward = Vector3.ProjectOnPlane(entrance.position - inside.position, Vector3.up).normalized;
                var side = Vector3.Cross(Vector3.up, outward);
                return Quaternion.LookRotation(outward * 3.4f + side * .75f);
            }
        }

        internal float VisibleWorldHeight { get; private set; }

        internal void Frame(float height, Vector2 visible, Vector2 horizontal, float zoom,
                            float yaw, float pitch, Vector2 pan, bool headFocus)
        {
            if (shot != null)
            {
                cameraView.transform.SetPositionAndRotation(transform.TransformPoint(SourceToRoom * shot.Position(shotTime)),
                    transform.rotation * SourceToRoom * shot.Rotation(shotTime));
                cameraView.fieldOfView = shot.fieldOfView.Evaluate(shotTime);
                return;
            }
            const float fov = 40f;
            headFocus &= !Changing;
            float frameHeight = Mathf.Max(visible.y - visible.x, .32f);
            float aspect = Mathf.Max(cameraView.aspect, .1f);
            float frameWidth = Mathf.Max(horizontal.y - horizontal.x, .25f);
            float projection = 2f * Mathf.Tan(fov * .5f * Mathf.Deg2Rad);
            float subjectHeight = height * (headFocus ? .31f : 1.17f);
            float subjectWidth = height * (headFocus ? .21f : .43f);
            float minimumHeight = Mathf.Max(subjectHeight / frameHeight, subjectWidth / (aspect * frameWidth));
            float distance = Mathf.Max(headFocus ? .85f : 2.35f, minimumHeight / projection) * zoom;
            Vector3 viewDirection = Quaternion.AngleAxis(yaw, Vector3.up) * FacingCamera * Vector3.forward;
            float viewMidpoint = (visible.x + visible.y) * .5f;
            float worldHeight = VisibleWorldHeight = distance * projection;
            Vector3 orbit = viewDirection * distance + Vector3.up * (distance * Mathf.Tan((pitch + 5f) * Mathf.Deg2Rad));
            Quaternion rotation = Quaternion.LookRotation(-orbit);
            Vector3 center = stand.position + Vector3.up * (height * .52f);
            Vector3 framingUp = Vector3.up;
            if (headFocus)
            {
                Vector3 headPosition = actor?.FaceAnchor?.position ?? stand.position + Vector3.up * (height * .89f);
                center = headPosition + Vector3.up * (height * .045f);
                framingUp = rotation * Vector3.up;
            }
            center -= framingUp * ((viewMidpoint - .5f) * worldHeight);
            float offset = ((horizontal.x + horizontal.y) * .5f - .5f) * worldHeight * aspect;
            Vector3 target = center + orbit - rotation * new Vector3(offset + pan.x, pan.y, 0f);
            float blend = cameraFramed ? 1f - Mathf.Exp(-13f * Time.unscaledDeltaTime) : 1f;
            cameraView.fieldOfView = Mathf.Lerp(cameraView.fieldOfView, fov, blend);
            cameraView.transform.SetPositionAndRotation(Vector3.Lerp(cameraView.transform.position, target, blend),
                Quaternion.Slerp(cameraView.transform.rotation, rotation, blend));
            cameraFramed = true;
        }

        internal bool Changing { get; private set; }

        internal IEnumerator ChangeOutfit(ShowcaseApp app, string outfitId, Action<string> phase, Action<bool> finished)
        {
            if (actor == null || performance.sceneActs == null)
            {
                finished(false);
                yield break;
            }
            var change = ChooseMotion(null, actor.Outfit.changes, outfitId);
            var enterAct = SceneAct(change?.sourceId ?? "mot_dress_chr_cmmn_change-b-001_in");
            Changing = true;
            app.SetInterfaceBlocked(this, true);
            voice.Stop();
            try
            {
                phase("entering");
                shot = enterAct.camera;
                shotTime = 0f;
                Vector3 first = enterAct.Position(0f);
                Vector3 approach = first + Vector3.right * .84f;
                var stageRotation = transform.rotation * SourceToRoom;
                placement.rotation = stageRotation * Quaternion.LookRotation(Vector3.left);
                actor.Play(actor.Outfit.walk, repeat: true, snap: true);
                if (curtain != null) curtain.localScale = new Vector3(1f, 1f, .36f);
                const float approachDuration = .72f;
                for (float time = 0f; time < approachDuration; time += Time.unscaledDeltaTime)
                {
                    var pose = Vector3.Lerp(approach, first, time / approachDuration);
                    placement.position = transform.TransformPoint(SourceToRoom * pose);
                    yield return null;
                }
                placement.rotation = stageRotation;
                float changeDuration = PlayChangeMotion(change, actor.Outfit.changing, "changing", outfitId, snap: true);
                bool rustled = false;
                float curtainProgress = 0f;
                for (float time = 0f; time < changeDuration; time += Time.unscaledDeltaTime)
                {
                    shotTime = time;
                    Vector3 pose = enterAct.Position(time);
                    placement.position = transform.TransformPoint(SourceToRoom * pose);
                    if (curtain != null)
                    {
                        curtainProgress = Mathf.Max(curtainProgress, Mathf.InverseLerp(-4.62f, -5.04f, pose.x));
                        curtain.localScale = new Vector3(1f, 1f, Mathf.SmoothStep(.36f, 2.12f, curtainProgress));
                        if (!rustled && curtainProgress > .3f && performance.cloth != null)
                        {
                            AudioSource.PlayClipAtPoint(performance.cloth, curtain.position, .75f);
                            rustled = true;
                        }
                    }
                    yield return null;
                }
                shotTime = changeDuration;

                phase("changing");
                actor.SetVisible(false);
                bool equipped = false;
                yield return app.WearWardrobeOutfit(outfitId, success => equipped = success);
                if (!equipped)
                {
                    actor?.Idle(app.WornWardrobeOutfit);
                    finished(false);
                    yield break;
                }

                phase("exiting");
                shot = null;
                cameraFramed = true;
                var reveal = ChooseMotion(null, actor.Outfit.reveals, outfitId);
                var revealAct = SceneAct(reveal?.sourceId ?? "mot_dress_chr_cmmn_changefinish-001_in");
                float revealDuration = (reveal?.body ?? actor.Outfit.reveal).length;
                Vector3 end = revealAct.Position(revealDuration);
                Vector3 booth = transform.TransformPoint(SourceToRoom * enterAct.Position(changeDuration));
                Quaternion exitHeading = Heading(stand.position - booth);
                Vector3 revealStart = stand.position + exitHeading * (revealAct.Position(0f) - end);
                placement.SetPositionAndRotation(booth, exitHeading);
                actor.Play(actor.Outfit.walk, repeat: true, snap: true);
                actor.SetVisible(true);

                float exitDuration = Vector3.Distance(booth, revealStart) / 1.35f;
                for (float time = 0f; time < exitDuration; time += Time.unscaledDeltaTime)
                {
                    float progress = time / exitDuration;
                    placement.position = Vector3.Lerp(booth, revealStart, progress);
                    if (curtain != null)
                        curtain.localScale = new Vector3(1f, 1f, Mathf.SmoothStep(2.12f, .36f, progress / .5f));
                    yield return null;
                }
                placement.position = revealStart;
                PlayChangeMotion(reveal, actor.Outfit.reveal, "reveal", outfitId);
                var role = outfitId.Split('-')[0];
                var line = Array.Find(performance.voices, candidate => candidate.characterId == role);
                bool spoke = false;
                for (float time = 0f; time < revealDuration; time += Time.unscaledDeltaTime)
                {
                    Vector3 move = revealAct.Position(time) - end;
                    placement.SetPositionAndRotation(stand.position + exitHeading * move,
                        Quaternion.Slerp(exitHeading, FacingCamera,
                            Mathf.SmoothStep(0f, 1f, Mathf.InverseLerp(.25f, .8f, time / revealDuration))));
                    if (!spoke && time >= .6f && line?.clip != null)
                    {
                        phase("speaking");
                        voice.clip = line.clip;
                        voice.Play();
                        spoke = true;
                        Debug.Log($"WARDROBE_VOICE {line.sourceId} {line.clip.length:F2}");
                    }
                    yield return null;
                }
                PlaceAtStand();
                actor.Idle(outfitId);
                while (voice.isPlaying) yield return null;
                finished(true);
            }
            finally
            {
                shot = null;
                shotTime = 0f;
                cameraFramed = false;
                if (curtain != null) curtain.localScale = Vector3.one;
                PlaceAtStand();
                actor?.SetVisible(true);
                Changing = false;
                app.SetInterfaceBlocked(this, false);
            }
        }

        WardrobePerformance.SceneAct SceneAct(string sourceId) =>
            Array.Find(performance.sceneActs, act => act.sourceId == sourceId);

        float PlayChangeMotion(WardrobePerformance.Motion motion, AnimationClip fallback, string phase, string outfitId,
                               bool snap = false)
        {
            var clip = motion?.body ?? fallback;
            actor.Play(clip, snap: snap);
            Debug.Log($"WARDROBE_ACTION {phase} {outfitId} {motion?.sourceId ?? clip.name} {clip.length:F2}s");
            return clip.length;
        }

        static WardrobePerformance.Motion ChooseMotion(WardrobePerformance.Motion characterMotion,
            WardrobePerformance.Motion[] motions, string outfitId)
        {
            if (characterMotion?.body != null) return characterMotion;
            if (motions == null || motions.Length == 0) return null;
            int roleLength = outfitId.IndexOf('-');
            int index = 0;
            for (int i = 0; i < roleLength; i++) index = (index * 31 + outfitId[i]) % motions.Length;
            return motions[index];
        }

        static Quaternion Heading(Vector3 direction) => Quaternion.LookRotation(Vector3.ProjectOnPlane(direction, Vector3.up));

        internal void StopVoice()
        {
            if (voice != null) voice.Stop();
        }

        void Update() => actor?.Tick(Time.unscaledDeltaTime);

        void LateUpdate() => actor?.ApplyHeadDirections(wardrobeHead.Materials);

        void OnDestroy() => ReleaseActor();

        sealed class WardrobeActor : IDisposable
        {
            internal WardrobePerformance.Outfit Outfit { get; }
            readonly PlayableGraph graph;
            readonly AnimationMixerPlayable mixer;
            readonly ShowcaseOriginalPhysicsPlayer physics;
            readonly ShowcaseFaceDetailPlayer faceDetails;
            readonly ShowcasePoseTracking poseTracking;
            readonly GameObject model;
            internal Transform FaceAnchor { get; }
            readonly Material[] headMaterials;
            int active;
            float elapsed, outgoingTime, blend;
            bool loop, outgoingLoop;

            internal WardrobeActor(GameObject model, WardrobePerformance.Outfit outfit,
                                   ShowcaseOriginalPhysicsPlayer physics, ShowcaseFaceDetailPlayer faceDetails)
            {
                Outfit = outfit;
                this.physics = physics;
                this.faceDetails = faceDetails;
                this.model = model;
                poseTracking = new ShowcasePoseTracking(model);
                FaceAnchor = model.GetComponentsInChildren<Transform>().FirstOrDefault(bone => bone.name == "Head_Face");
                headMaterials = model.GetComponentsInChildren<SkinnedMeshRenderer>().SelectMany(skin => skin.sharedMaterials).Where(material =>
                    material != null && material.HasProperty("_HeadDirection")).Distinct().ToArray();
                var animator = model.AddComponent<Animator>();
                animator.applyRootMotion = false;
                animator.fireEvents = false;
                animator.cullingMode = AnimatorCullingMode.AlwaysAnimate;
                graph = PlayableGraph.Create("Dressing-room animation");
                graph.SetTimeUpdateMode(DirectorUpdateMode.Manual);
                mixer = AnimationMixerPlayable.Create(graph, 2);
                AnimationPlayableOutput.Create(graph, "Dressing-room body", animator).SetSourcePlayable(mixer);
                graph.Play();
                Idle();
                graph.Evaluate(0f);
                poseTracking.Apply(Time.frameCount, 0);
            }

            internal void SetVisible(bool visible)
            {
                foreach (var renderer in model.GetComponentsInChildren<SkinnedMeshRenderer>())
                    renderer.forceRenderingOff = !visible;
            }

            internal void Idle(string outfitId = null) =>
                Play(ChooseMotion(null, Outfit.idlePoses, outfitId ?? Outfit.id)?.body ?? Outfit.idle, true);

            internal void Play(AnimationClip clip, bool repeat = false, bool snap = false)
            {
                int next = 1 - active;
                Playable replaced = mixer.GetInput(next);
                if (replaced.IsValid())
                {
                    graph.Disconnect(mixer, next);
                    graph.DestroyPlayable(replaced);
                }
                var playable = AnimationClipPlayable.Create(graph, clip);
                playable.SetApplyFootIK(false);
                playable.SetApplyPlayableIK(false);
                playable.SetSpeed(0);
                graph.Connect(playable, 0, mixer, next);
                outgoingTime = elapsed;
                outgoingLoop = loop;
                blend = !snap && mixer.GetInput(active).IsValid() ? 0 : 1;
                mixer.SetInputWeight(active, 1 - blend);
                mixer.SetInputWeight(next, blend);
                active = next;
                elapsed = 0;
                loop = repeat;
            }

            internal void Tick(float delta)
            {
                elapsed += delta;
                Sample(mixer.GetInput(active), elapsed, loop);
                if (blend < 1f)
                {
                    outgoingTime += delta;
                    Sample(mixer.GetInput(1 - active), outgoingTime, outgoingLoop);
                    blend = Mathf.MoveTowards(blend, 1f, delta / .20f);
                    mixer.SetInputWeight(active, blend);
                    mixer.SetInputWeight(1 - active, 1 - blend);
                }
                physics.RestoreAuthoredPose();
                poseTracking.RestoreAuthored();
                faceDetails?.RestoreWardrobePose();
                graph.Evaluate(0f);
                poseTracking.Apply(Time.frameCount, delta);
                physics.MarkAuthoredPoseEvaluated();
                faceDetails?.MarkWardrobePoseEvaluated();
            }

            internal void ApplyHeadDirections(System.Collections.Generic.IReadOnlyList<Material> replacementMaterials)
            {
                if (FaceAnchor == null) return;
                foreach (var material in headMaterials) WardrobeEnvironment.ApplyHeadDirections(material, FaceAnchor);
                for (int index = 0; index < replacementMaterials.Count; index++)
                    WardrobeEnvironment.ApplyHeadDirections(replacementMaterials[index], FaceAnchor);
            }

            static void Sample(Playable input, float time, bool repeat)
            {
                var clip = (AnimationClipPlayable)input;
                float length = clip.GetAnimationClip().length;
                clip.SetTime(repeat && length > 0f ? Mathf.Repeat(time, length) : Mathf.Min(time, length));
            }

            public void Dispose()
            {
                if (graph.IsValid()) graph.Destroy();
            }
        }
    }
}
