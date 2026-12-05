using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;
using UnityEngine.UIElements;
using Object = UnityEngine.Object;

namespace Campus.Story.Editor
{
    public sealed partial class StoryAssetRegistryWindow
    {
        const string ReviewsPath = "Assets/StorySystem/Intelligence/Assets/semantic-reviews.json";
        const string Phase3CDataset = "../work/story-system-phase3c/dataset/asset-catalog.json";
        const string Phase3ADataset = "../work/story-system-phase3a/dataset/asset-catalog.json";
        PreviewRenderUtility animationPreview;
        GameObject previewActor;
        Texture2D evidenceImage;

        void OnDisable() => ReleaseReviewPreview();

        static JObject ReadReviewCatalog()
        {
            string file = File.Exists(Phase3CDataset) ? Phase3CDataset : Phase3ADataset;
            return File.Exists(file) ? JObject.Parse(File.ReadAllText(file)) : new JObject();
        }

        static JObject ReadReviewDocument() => JObject.Parse(File.ReadAllText(ReviewsPath));

        void ReleaseReviewPreview()
        {
            animationPreview?.Cleanup();
            animationPreview = null;
            previewActor = null;
            if (evidenceImage != null) DestroyImmediate(evidenceImage);
            evidenceImage = null;
        }

        void DrawReview(VisualElement panel, StoryAssetRegistry registry, StoryAsset entry, JObject catalog, Action next)
        {
            ReleaseReviewPreview();
            panel.Clear();
            if (entry == null) return;
            var metadata = new Label($"来源  {entry.SourceId}   ·   轨道  {entry.Track ?? entry.Type}\n" +
                $"时长  {entry.DurationSeconds:0.###} s   ·   {(entry.Loop ? "循环" : "单次")}");
            panel.Add(metadata);
            if (entry.Type is not ("body_motion" or "face_motion" or "expression" or "camera")) return;

            var targets = ((JArray)catalog[entry.Type == "camera" ? "cameraProfiles" : "assets"])?
                .OfType<JObject>().Where(item => (string)item["assetId"] == entry.AssetId).ToArray()
                ?? Array.Empty<JObject>();
            var profileKeys = targets.Select(target => (string)target["profileId"]).Where(key => key != null).ToList();
            var body = new VisualElement();
            if (profileKeys.Count > 0)
            {
                var profile = new DropdownField("镜头", profileKeys, 0);
                panel.Add(profile);
                profile.RegisterValueChangedCallback(change => DrawTarget(change.newValue));
            }
            panel.Add(body);
            DrawTarget(profileKeys.FirstOrDefault());

            void DrawTarget(string profileId)
            {
                ReleaseReviewPreview();
                body.Clear();
                var target = targets.FirstOrDefault(item => (string)item["profileId"] == profileId);
                var outfits = entry.OutfitIds.Where(value => !string.IsNullOrWhiteSpace(value)).ToList();
                if (entry.Type == "camera")
                    body.Add(new Label("角色与服装  " +
                        string.Join("  ·  ", ((JArray)target?["actorBindings"])?.Select(binding =>
                            $"{(string)binding["characterId"]}/{(string)binding["outfitId"]}") ?? Array.Empty<string>())));

                var preview = new VisualElement();
                body.Add(preview);
                if (entry.Asset is AnimationClip clip && outfits.Count > 0)
                {
                    var outfit = new DropdownField("当前服装", outfits, 0);
                    body.Insert(0, outfit);
                    outfit.RegisterValueChangedCallback(change => DrawAnimationPreview(preview, registry, entry, clip, change.newValue));
                    DrawAnimationPreview(preview, registry, entry, clip, outfit.value);
                }
                else ShowEvidence(preview, (string)target?["previewPath"]);

                var rows = (JArray)ReadReviewDocument()["reviews"];
                string key = profileId == null ? "assetId" : "profileId";
                string id = profileId ?? entry.AssetId;
                var recorded = rows.OfType<JObject>().FirstOrDefault(item => (string)item[key] == id);
                string approved = (string)recorded?["semantic"]?["primaryIntent"];
                string recommended = (string)target?["recommendedSemantic"]?["primaryIntent"];
                body.Add(new Label($"播放  {entry.StatusId}  ·  审核  {(recorded == null ? "待人工" : "human_reviewed")}\n" +
                    $"当前语义  {approved ?? "未审核"}  ·  推荐语义  {recommended ?? "暂无"}"));
                if (entry.CharacterId != null)
                    body.Add(new Label("角色绑定  " + entry.CharacterId + "  ·  服装兼容  " + string.Join("、", outfits)));

                var intent = new TextField("语义标记") { value = approved ?? recommended ?? "" };
                var reviewer = new TextField("审核者") { value = (string)recorded?["reviewedBy"] ?? "" };
                var evidence = new TextField("审核依据") { multiline = true, value = (string)recorded?["reviewEvidence"] ?? "" };
                var status = new Label();
                body.Add(intent);
                body.Add(reviewer);
                body.Add(evidence);
                var controls = new VisualElement { style = { flexDirection = FlexDirection.Row } };
                body.Add(controls);
                var save = new Button(() =>
                {
                    try
                    {
                        string tag = intent.value.Trim();
                        string name = reviewer.value.Trim();
                        string reason = evidence.value.Trim();
                        if (!Regex.IsMatch(tag, "^[a-z][a-z0-9_]{0,47}$") || name.Length == 0 || reason.Length == 0)
                            throw new InvalidDataException("请输入语义标记、实际审核者及所观察到的依据。");
                        if (!EditorUtility.DisplayDialog("记录人工语义审核", $"{id}\n{tag}\n{reason}",
                                "保存审核", "取消")) return;
                        SaveReview(key, id, tag, name, reason);
                        DrawTarget(profileId);
                    }
                    catch (Exception error) when (error is IOException or UnauthorizedAccessException)
                    {
                        status.text = error.Message;
                    }
                }) { text = "保存人工审核" };
                bool hasBinding = entry.Type == "camera" ? profileId != null && File.Exists((string)target?["previewPath"])
                    : !string.IsNullOrEmpty(entry.CharacterId) && outfits.Count > 0;
                save.SetEnabled(entry.Status == StoryAssetStatus.PlaybackVerified && entry.HasRuntimeReference && hasBinding);
                controls.Add(save);
                controls.Add(new Button(next) { text = "下一项" });
                body.Add(status);
            }
        }

        static void SaveReview(string key, string id, string tag, string reviewer, string evidence)
        {
            var document = ReadReviewDocument();
            var rows = (JArray)document["reviews"];
            var item = rows.OfType<JObject>().FirstOrDefault(row => (string)row[key] == id);
            if (item == null)
            {
                item = new JObject { [key] = id };
                rows.Add(item);
            }
            item["reviewedBy"] = reviewer;
            item["reviewEvidence"] = evidence;
            var semantic = item["semantic"] as JObject ?? new JObject();
            semantic["primaryIntent"] = tag;
            item["semantic"] = semantic;
            string temporary = ReviewsPath + ".tmp";
            File.WriteAllText(temporary, document.ToString() + "\n");
            File.Replace(temporary, ReviewsPath, null);
            AssetDatabase.ImportAsset(ReviewsPath);
        }

        void ShowEvidence(VisualElement panel, string path)
        {
            if (string.IsNullOrEmpty(path) || !File.Exists(path)) return;
            evidenceImage = new Texture2D(2, 2);
            if (!evidenceImage.LoadImage(File.ReadAllBytes(path))) return;
            var image = new Image { image = evidenceImage, scaleMode = ScaleMode.ScaleToFit };
            image.style.height = 230;
            panel.Add(image);
        }

        void DrawAnimationPreview(VisualElement panel, StoryAssetRegistry registry, StoryAsset entry, AnimationClip clip, string outfit)
        {
            ReleaseReviewPreview();
            panel.Clear();
            var binding = registry.Entries.FirstOrDefault(asset => asset.Type == "character" &&
                asset.CharacterId == entry.CharacterId && asset.OutfitIds.Contains(outfit));
            var prefab = binding?.LoadAsset<GameObject>();
            if (prefab == null)
            {
                panel.Add(new HelpBox("找不到该角色和服装的预览模型。", HelpBoxMessageType.Info));
                return;
            }
            var preview = animationPreview = new PreviewRenderUtility();
            var actor = previewActor = preview.InstantiatePrefabInScene(prefab);
            var animators = actor.GetComponentsInChildren<Animator>();
            foreach (var animator in animators) animator.enabled = false;
            var head = actor.GetComponentsInChildren<Transform>().FirstOrDefault(bone => bone.name == "Head");
            Vector3 cameraTarget = head == null ? actor.transform.position + Vector3.up * .85f
                : entry.Type == "face_motion" ? head.position : Vector3.Lerp(actor.transform.position, head.position, .54f);
            preview.camera.transform.position = cameraTarget + new Vector3(0, .04f, entry.Type == "face_motion" ? .9f : 3.6f);
            preview.camera.transform.LookAt(cameraTarget);
            preview.camera.fieldOfView = 32f;
            preview.camera.nearClipPlane = .03f;
            preview.camera.clearFlags = CameraClearFlags.SolidColor;
            preview.camera.backgroundColor = new Color(.12f, .17f, .23f);
            preview.lights[0].intensity = 1.3f;
            preview.lights[1].intensity = .6f;
            preview.ambientColor = new Color(.52f, .55f, .6f);

            var slider = new Slider("采样时间", 0, clip.length) { showInputField = true };
            bool playing = false;
            double previousTime = 0;
            var play = new Button { text = "播放" };
            play.clicked += () =>
            {
                playing = !playing;
                previousTime = EditorApplication.timeSinceStartup;
                if (playing && slider.value >= clip.length) slider.value = 0;
                play.text = playing ? "暂停" : "播放";
            };
            var screen = new IMGUIContainer(() =>
            {
                Rect rect = GUILayoutUtility.GetRect(1, 238, GUILayout.ExpandWidth(true));
                if (Event.current.type != EventType.Repaint || animationPreview != preview || previewActor != actor) return;
                clip.SampleAnimation(actor, Mathf.Min(slider.value, Mathf.Max(0, clip.length - .00001f)));
                preview.BeginPreview(rect, GUIStyle.none);
                preview.Render(allowScriptableRenderPipeline: true);
                GUI.DrawTexture(rect, preview.EndPreview(), ScaleMode.ScaleToFit, false);
            });
            panel.Add(screen);
            panel.Add(slider);
            panel.Add(play);
            slider.RegisterValueChangedCallback(_ => screen.MarkDirtyRepaint());
            screen.schedule.Execute(() =>
            {
                if (!playing) return;
                double now = EditorApplication.timeSinceStartup;
                float time = slider.value + (float)(now - previousTime);
                previousTime = now;
                if (time >= clip.length && entry.Loop) time = Mathf.Repeat(time, clip.length);
                if (time >= clip.length)
                {
                    playing = false;
                    play.text = "播放";
                }
                slider.value = Mathf.Min(time, clip.length);
            }).Every(33);
        }
    }
}
