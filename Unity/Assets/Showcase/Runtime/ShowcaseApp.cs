using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using TMPro;
using UnityEngine;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;

namespace Campus.Showcase
{
    /// <summary>Offline, single-character viewer. Source assets are never edited at runtime.</summary>
    public sealed class ShowcaseApp : MonoBehaviour
    {
        public string catalogResourcePath = ShowcaseCatalogData.DefaultResourcePath;
        public TMP_FontAsset uiFont;
        public Camera viewerCamera;
        public bool createStage = true;
        public int initialCharacterIndex;
        public bool minimalMainInterface = true;
        public bool nativeHostMode;

        public bool IsReady { get; private set; }
        public bool IsLoading { get; private set; }
        public bool IsLoaderRunning => loaderRunning;
        public bool IsResourceCleanupRunning { get; private set; }
        public string CurrentCharacterId { get; private set; } = "";
        public int CurrentIndex { get; private set; } = -1;
        public ShowcaseCharacter CurrentEntry => CurrentIndex >= 0 && CurrentIndex < CharacterCount ? catalog.entries[CurrentIndex] : null;
        public event Action<ShowcaseCharacter> CharacterSelectionRequested;
        public event Action<ShowcaseCharacter> CharacterLoaded;
        public int CharacterCount => catalog == null || catalog.entries == null ? 0 : catalog.entries.Length;
        public bool IsSunset { get; private set; } = true;
        public bool IsOutlineEnabled { get; private set; } = true;
        public bool IsAutoRotate { get; private set; }
        public bool IsCloseView { get; private set; }
        public bool IsReactionVoiceEnabled { get; private set; } = true;
        public bool IsInterfaceBlocked { get; private set; }
        readonly HashSet<object> interfaceBlockers = new HashSet<object>();
        public ShowcaseReactionPlayer Reactions { get; private set; }
        public GameObject CurrentCharacter => currentCharacter;
        public float OrbitYaw => yaw;
        public float OrbitDistance => distance;

        readonly ShowcaseCatalogData emptyCatalog = new ShowcaseCatalogData();
        ShowcaseCatalogData catalog;
        ShowcaseOverlay overlay;
        ShowcaseOrbitInput orbitInput;
        Action<Ray> waitingActorTap;
        GameObject currentCharacter;
        Transform characterContainer;
        Transform pedestal;
        bool storyStage, storyPedestalVisible, storyCharacterVisible;
        readonly List<Material> characterMaterials = new List<Material>();
        readonly List<Renderer> outlineRenderers = new List<Renderer>();
        readonly List<Material> stageMaterials = new List<Material>();
        ColorAdjustments colorAdjustments;
        VolumeProfile ownedVolumeProfile;
        int loadVersion;
        int requestedIndex = -1;
        bool loaderRunning;
        float characterHeight = 1.65f;
        float yaw;
        float pitch = 2f;
        float distance = 4.2f;
        float focusHeight = .42f;
        float presentationCenterX = .5f;
        bool landscapePresentation;
        bool wardrobe;
        ShowcaseCharacter[] builtInWardrobe;
        List<ShowcaseCharacter> savedLookCatalog;
        string appearanceOutfitId;
        Vector2 wardrobeRegion = new Vector2(.30f, .88f);
        Vector2 wardrobeHorizontalRegion = new Vector2(0f, 1f);
        float wardrobeZoom = 1f;
        Vector2 wardrobePan;
        bool wardrobeBrowsing, wardrobeHeadFocus;
        WardrobeEnvironment wardrobeEnvironment;
        ClassroomEnvironment explorationEnvironment;
        RoomExploration exploration;
        bool encounterCamera;
        string callShot;
        Transform callHead;
        internal System.Func<Ray, bool> EncounterActorTap { get; set; }
        internal Transform ExplorationActorAnchor => characterContainer;
        internal ClassroomEnvironment ExplorationEnvironment => explorationEnvironment;
        internal GameObject DisplayPedestal => pedestal != null ? pedestal.gameObject : null;
        internal bool ExplorationHasActorShadows => explorationEnvironment?.HasActorShadows == true;
        BoxCollider explorationFloor;
        string explorationScene;
        string explorationTime;
        public ShowcaseDressingRoom DressingRoom { get; private set; }
        internal string ExplorationPlace { get; private set; }
        internal bool IsDressingRoom => ExplorationPlace == "dressing_room";
        internal WardrobePart WardrobeHead { get; } = new WardrobePart(headPart: true);
        internal WardrobePart WardrobeBody { get; } = new WardrobePart(headPart: false);
        bool wardrobeHeadOverridden;
        internal string WornWardrobeOutfit => WardrobeBody.OutfitId ?? appearanceOutfitId;
        internal string WornWardrobeHead => wardrobeHeadOverridden ? WardrobeHead.Id : "";
        internal SavedWardrobeLook[] SavedWardrobeLooks { get; set; }

        internal SavedWardrobeLook SavedLookFor(string character) =>
            SavedWardrobeLooks == null ? null : Array.Find(SavedWardrobeLooks, look => look.characterId == character);

        public void SetPresentationCenter(float normalizedX)
        {
            presentationCenterX = Mathf.Clamp(normalizedX, .05f, .95f);
        }

        public void SetPresentationLayout(bool landscape)
        {
            landscapePresentation = landscape;
            if (!IsInterfaceBlocked) SetPresentationCenter(landscape ? .36f : .5f);
            if (viewerCamera == null) return;
            viewerCamera.ResetAspect();
            if (callShot != null) FrameCall(1f);
            else UpdateCamera();
        }

        void Awake()
        {
            catalog = emptyCatalog;
            Application.targetFrameRate = 60;
            Screen.sleepTimeout = SleepTimeout.NeverSleep;
            characterContainer = new GameObject("DisplayedCharacter").transform;
            characterContainer.SetParent(transform, false);
            SetupCameraAndStage();
            ResolvePostProcessing();
            uiFont = uiFont != null ? uiFont : Resources.Load<TMP_FontAsset>("ShowcaseUIFont");
            if (uiFont == null) uiFont = TMP_Settings.defaultFontAsset;
            if (!nativeHostMode) overlay = new ShowcaseOverlay(this, uiFont);
            orbitInput = new ShowcaseOrbitInput(this);
            try { catalog = ShowcaseCatalogData.Load(catalogResourcePath) ?? emptyCatalog; }
            catch (Exception error) { Debug.LogException(error); }
            if (CharacterCount == 0)
            {
                overlay?.SetStatus("尚未添加角色");
                Debug.LogError("Showcase catalog is empty or missing: " + catalogResourcePath);
                return;
            }
            SetSunset(true);
            if (!nativeHostMode) SelectCharacter(Mathf.Clamp(initialCharacterIndex, 0, CharacterCount - 1));
        }

        void Update()
        {
            if (!IsInterfaceBlocked || waitingActorTap != null) orbitInput?.Tick(!IsInterfaceBlocked);
            if (IsAutoRotate && IsReady && !IsLoading && !IsInterfaceBlocked && !DesignSystemTheme.ReduceMotion)
                yaw = Mathf.Repeat(yaw + Time.unscaledDeltaTime * 16f, 360f);
            UpdateCamera();
        }

        public void SetInterfaceBlocked(bool value)
        {
            SetInterfaceBlocked(this, value);
        }

        public void SetInterfaceBlocked(object owner, bool value)
        {
            if (owner == null) return;
            if (value) interfaceBlockers.Add(owner); else interfaceBlockers.Remove(owner);
            bool blocked = interfaceBlockers.Count > 0;
            if (IsInterfaceBlocked == blocked) return;
            IsInterfaceBlocked = blocked;
            orbitInput?.Reset();
        }

        public void SelectCharacter(int index)
        {
            if (CharacterCount == 0) return;
            orbitInput?.Reset();Reactions?.StopReaction();
            requestedIndex = (index % CharacterCount + CharacterCount) % CharacterCount;
            ++loadVersion;
            IsLoading = true;
            var entry = catalog.entries[requestedIndex];
            CharacterSelectionRequested?.Invoke(entry);
            overlay?.SetCharacter(entry.displayName, entry.outfitId, requestedIndex, CharacterCount);
            overlay?.SetStatus("正在准备角色…");
            // Keep only the latest selection; never start a second native load
            // while a previous load or its resource cleanup is still running.
            if (!loaderRunning)
            {
                loaderRunning = true;
                StartCoroutine(LoadRequestedCharacters());
            }
        }

        public void NextCharacter(int direction)
        {
            if (!wardrobe) SelectCharacter(requestedIndex + direction);
        }

        IEnumerator LoadRequestedCharacters()
        {
            try
            {
                while (true)
                {
                    int version = loadVersion;
                    int index = requestedIndex;
                    yield return LoadCharacter(index, version);

                    // Clean up completed obsolete requests too. A resource
                    // loaded for an abandoned selection must not remain cached.
                    yield return null;
                    IsResourceCleanupRunning = true;
                    yield return Resources.UnloadUnusedAssets();
                    IsResourceCleanupRunning = false;
                    if (version == loadVersion) break;
                    // A selection made during cleanup is still pending. The
                    // next iteration snapshots its newest index and version.
                }
            }
            finally
            {
                IsResourceCleanupRunning = false;
                loaderRunning = false;
            }
        }

        IEnumerator LoadCharacter(int index, int version)
        {
            if (version != loadVersion) yield break;
            IsLoading = true;
            var entry = catalog.entries[index];
            overlay?.SetCharacter(entry.displayName, entry.outfitId, index, CharacterCount);
            overlay?.SetStatus("正在准备角色…");
            var look = wardrobe ? null : SavedLookFor(entry.CharacterId);
            ShowcaseCharacter appearance = entry;
            GameObject prefab = null;
            WardrobePackedOutfit packed = null;
            yield return LoadAppearance(entry, look, (outfit, model, pack) => (appearance, prefab, packed) = (outfit, model, pack));
            if (version != loadVersion) yield break;
            if (prefab == null || (DressingRoom != null && !DressingRoom.CanAnimate(entry.id, packed)))
            {
                IsLoading = false;
                overlay?.SetStatus("暂时无法载入这个角色");
                Debug.LogError("Showcase model or wardrobe animation missing for " + entry.id);
                yield break;
            }

            var physicsPath = PhysicsPath(appearance);
            ShowcaseOriginalPhysicsProfile wardrobePhysics = packed?.physics;
            if (DressingRoom != null && packed == null)
            {
                var request = Resources.LoadAsync<ShowcaseOriginalPhysicsProfile>(physicsPath);
                yield return request;
                if (version != loadVersion) yield break;
                wardrobePhysics = request.asset as ShowcaseOriginalPhysicsProfile;
                if (wardrobePhysics == null || wardrobePhysics.outfitId != entry.id)
                {
                    IsLoading = false;
                    Debug.LogError("Showcase wardrobe physics missing for " + entry.id);
                    yield break;
                }
            }

            ReleaseCharacter();
            currentCharacter = Instantiate(prefab, characterContainer, false);
            if (DressingRoom != null) WardrobePlanarReflections.SetActorLayer(currentCharacter);
            currentCharacter.name = "Character_" + entry.id;
            currentCharacter.transform.localPosition = Vector3.zero;
            currentCharacter.transform.localRotation = Quaternion.identity;
            currentCharacter.transform.localScale = Vector3.one;
            var originalPhysics=currentCharacter.AddComponent<ShowcaseOriginalPhysicsPlayer>();
            originalPhysics.CaptureInitialTransforms();
            BuildMaterialInstances();
            ShowcaseReactionProfile interactionProfile = null;
            if (DressingRoom != null)
            {
                originalPhysics.Initialize(wardrobePhysics);
                WardrobeHead.Restore(currentCharacter, entry.CharacterId);
                wardrobeHeadOverridden = WardrobeHead.Id.Length != 0;
                DressingRoom.Bind(currentCharacter, entry.id, originalPhysics, packed);
            }
            else if (!entry.previewOnly)
            {
                var interactionRequest = Resources.LoadAsync<ShowcaseReactionProfile>(ReactionPath(entry));
                yield return interactionRequest;
                if (version != loadVersion) yield break;
                interactionProfile = interactionRequest.asset as ShowcaseReactionProfile;
            }
            if(interactionProfile!=null) {
                Reactions = BindActorReactions(currentCharacter, entry, interactionProfile, GetComponent<AudioSource>());
                var facialRequest=Resources.LoadAsync<ShowcaseFaceDetailProfile>("Showcase/FaceDetails/"+entry.CharacterId);
                yield return facialRequest;
                if(version!=loadVersion)yield break;
                var facialProfile=facialRequest.asset as ShowcaseFaceDetailProfile;
                BindActorFaceDetails(currentCharacter, Reactions, facialProfile);
            }
            NormalizePlacement(appearance.height);
            if (packed != null && DressingRoom != null)
            {
                Debug.Log($"WARDROBE_PACK_LOADED {entry.id} bones={originalPhysics.ActiveBoneCount} " +
                    $"colliders={originalPhysics.ColliderCount} hair={originalPhysics.HairDriverCount} " +
                    $"skirt={originalPhysics.SkirtDriverCount}");
            }
            else if (Reactions?.IsReady == true)
            {
                var physicsProfile = packed?.physics;
                if (physicsProfile == null)
                {
                    var physicsRequest = Resources.LoadAsync<ShowcaseOriginalPhysicsProfile>(physicsPath);
                    yield return physicsRequest;
                    if (version != loadVersion) yield break;
                    physicsProfile = physicsRequest.asset as ShowcaseOriginalPhysicsProfile;
                }
                if (physicsProfile != null)
                {
                    originalPhysics.Initialize(physicsProfile, Reactions);
                    Reactions.OriginalPhysics = originalPhysics;
                }
            }
            if (look != null)
            {
                yield return WardrobePart.EquipSavedLook(currentCharacter, appearance, look, WardrobeBody, WardrobeHead);
                if (version != loadVersion) yield break;
            }
            appearanceOutfitId = appearance.id;
            CurrentCharacterId = entry.id;
            CurrentIndex = index;
            IsReady = true;
            CharacterLoaded?.Invoke(entry);
            IsLoading = false;
            ApplyCharacterLighting();
            SetOutline(IsOutlineEnabled);
            ResetView();
            overlay?.SetStatus("");
            overlay?.RefreshControls();
            Debug.Log("SHOWCASE_READY " + CurrentCharacterId);
            if (look != null)
                Debug.Log($"SAVED_WARDROBE_READY character={entry.CharacterId} outfit={WornWardrobeOutfit} head={WardrobeHead.Id}");
        }

        internal IEnumerator LoadAppearance(ShowcaseCharacter entry, SavedWardrobeLook look,
            Action<ShowcaseCharacter, GameObject, WardrobePackedOutfit> loaded)
        {
            if (look != null && look.outfitId != entry.id)
            {
                var entries = wardrobe ? catalog.entries :
                    (IReadOnlyList<ShowcaseCharacter>)(savedLookCatalog ??= ReadWardrobeEntries(ReadBuiltInWardrobe()));
                foreach (var candidate in entries)
                {
                    if (candidate.id != look.outfitId || candidate.CharacterId != entry.CharacterId) continue;
                    GameObject model = null;
                    WardrobePackedOutfit packed = null;
                    yield return LoadOutfitPrefab(candidate, (prefab, pack) => (model, packed) = (prefab, pack));
                    if (model != null)
                    {
                        loaded(candidate, model, packed);
                        yield break;
                    }
                    break;
                }
            }
            yield return LoadOutfitPrefab(entry, (prefab, packed) => loaded(entry, prefab, packed));
        }

        static IEnumerator LoadOutfitPrefab(ShowcaseCharacter entry, Action<GameObject, WardrobePackedOutfit> loaded)
        {
            if (entry.wardrobeBundle == null)
            {
                var request = Resources.LoadAsync<GameObject>(entry.resourcePath);
                yield return request;
                loaded(request.asset as GameObject, null);
                yield break;
            }

            var load = AssetBundle.LoadFromFileAsync(entry.wardrobeBundle);
            yield return load;
            var bundle = load.assetBundle;
            WardrobePackedOutfit packed = null;
            if (bundle != null)
            {
                var request = bundle.LoadAssetAsync<WardrobePackedOutfit>(entry.id);
                yield return request;
                packed = request.asset as WardrobePackedOutfit;
                bundle.Unload(false);
            }
            loaded(packed != null && packed.physics != null && packed.performance != null ? packed.prefab : null, packed);
        }

        internal ShowcaseCharacter FindStoryCharacter(string characterId, string outfitId) =>
            CharacterCount == 0 ? null : Array.Find(catalog.entries, entry =>
                entry.id == outfitId && entry.CharacterId == characterId
                && !entry.previewOnly && string.IsNullOrEmpty(entry.wardrobeBundle));

        public static string ReactionPath(ShowcaseCharacter entry) => string.IsNullOrEmpty(entry.reactionResourcePath)
            ? "Showcase/Interactions/" + entry.CharacterId : entry.reactionResourcePath;

        internal static string PhysicsPath(ShowcaseCharacter entry) => string.IsNullOrEmpty(entry.physicsResourcePath)
            ? "Showcase/OriginalPhysics/" + entry.CharacterId : entry.physicsResourcePath;

        internal ShowcaseReactionPlayer BindActorReactions(GameObject instance, ShowcaseCharacter entry,
            ShowcaseReactionProfile profile, AudioSource externalVoice)
        {
            var reactions = instance.AddComponent<ShowcaseReactionPlayer>();
            reactions.VoiceEnabled = IsReactionVoiceEnabled;
            reactions.Initialize(profile, externalVoice);
            if (reactions.IsReady)
            {
                var decals = instance.AddComponent<ShowcaseFaceDecals>();
                if (decals.Initialize(entry.id)) reactions.FaceDecals = decals;
                else Destroy(decals);
                var emotions = instance.AddComponent<ShowcaseEmotionPlayer>();
                emotions.Initialize(reactions);
                reactions.Emotions = emotions;
            }
            instance.GetComponent<ExternalAvatarFacePlayer>()?.Initialize(reactions);
            return reactions;
        }

        internal void BindActorFaceDetails(GameObject instance, ShowcaseReactionPlayer reactions,
            ShowcaseFaceDetailProfile profile)
        {
            if (profile == null) return;
            var face = instance.AddComponent<ShowcaseFaceDetailPlayer>();
            face.Initialize(profile, reactions, viewerCamera);
            reactions.FaceDetails = face;
        }

        void BuildMaterialInstances() => BuildMaterialInstances(currentCharacter, characterMaterials, outlineRenderers);

        internal static void BuildMaterialInstances(GameObject model, List<Material> materials, List<Renderer> outlines)
        {
            var instances = new Dictionary<Material, Material>();
            foreach (var renderer in model.GetComponentsInChildren<Renderer>(true))
            {
                if (renderer.name.StartsWith("Outline_", StringComparison.OrdinalIgnoreCase))
                    outlines.Add(renderer);
                var slots = renderer.sharedMaterials;
                for (int i = 0; i < slots.Length; i++)
                {
                    var original = slots[i];
                    if (original == null) continue;
                    if (!instances.TryGetValue(original, out var instance))
                    {
                        instance = new Material(original) { name = original.name + " (Viewer)" };
                        instances.Add(original, instance);
                        materials.Add(instance);
                    }
                    slots[i] = instance;
                }
                renderer.sharedMaterials = slots;
            }
        }

        void NormalizePlacement(float sourceHeight)
        {
            characterHeight = NormalizePlacement(currentCharacter, characterContainer, sourceHeight, outlineRenderers);
            if (pedestal != null) pedestal.localScale = Vector3.one * characterHeight;
        }

        internal static float NormalizePlacement(GameObject instance, Transform container, float sourceHeight,
            List<Renderer> outlines)
        {
            bool found = false;
            Bounds bounds = default;
            foreach (var renderer in instance.GetComponentsInChildren<Renderer>())
            {
                if (outlines.Contains(renderer)) continue;
                Mesh posedMesh = null;
                Bounds localBounds;
                if (renderer is SkinnedMeshRenderer skinned)
                {
                    posedMesh = new Mesh { name = "ViewerPoseBounds" };
                    skinned.BakeMesh(posedMesh, false);
                    if (posedMesh.vertexCount == 0) { Destroy(posedMesh); continue; }
                    posedMesh.RecalculateBounds();
                    localBounds = posedMesh.bounds;
                }
                else
                {
                    var filter = renderer.GetComponent<MeshFilter>();
                    if (filter == null || filter.sharedMesh == null) continue;
                    localBounds = filter.sharedMesh.bounds;
                }
                // Renderer.localBounds intentionally includes an anti-culling margin.
                // Frame only the posed surface, without changing source normals.
                for (int corner = 0; corner < 8; corner++)
                {
                    var localPoint = localBounds.center + Vector3.Scale(localBounds.extents,
                        new Vector3((corner & 1) == 0 ? -1f : 1f,
                            (corner & 2) == 0 ? -1f : 1f, (corner & 4) == 0 ? -1f : 1f));
                    var point = container.InverseTransformPoint(renderer.transform.TransformPoint(localPoint));
                    if (!found) { bounds = new Bounds(point, Vector3.zero); found = true; }
                    else bounds.Encapsulate(point);
                }
                if (posedMesh != null) Destroy(posedMesh);
            }
            if (found)
            {
                instance.transform.localPosition += new Vector3(-bounds.center.x, -bounds.min.y, -bounds.center.z);
                return Mathf.Max(bounds.size.y, .25f);
            }
            return Mathf.Max(sourceHeight, 1f);
        }

        public void SetCloseView(bool value)
        {
            IsCloseView = value;
            var region = wardrobe ? wardrobeRegion :
                nativeHostMode ? new Vector2(.08f, .84f) : overlay != null ? overlay.ViewingRegion() : new Vector2(.2f, .9f);
            float visibleHeight = Mathf.Max(region.y - region.x, .3f);
            float worldHeight = characterHeight * (value ? .42f : 1.06f) / visibleHeight;
            focusHeight = (value ? .80f : .50f) - ((region.x + region.y) * .5f - .5f) * worldHeight / characterHeight;
            distance = worldHeight / (2f * Mathf.Tan(viewerCamera.fieldOfView * .5f * Mathf.Deg2Rad));
            pitch = value ? 0f : 2f;
            UpdateCamera();
            overlay?.RefreshControls();
        }

        public void ResetView()
        {
            yaw = 0f;
            wardrobeZoom = 1f;
            wardrobePan = Vector2.zero;
            SetCloseView(false);
        }

        public float OrbitPitch => pitch;

        public void RestoreOrbit(float orbitYaw, float orbitPitch, float orbitDistance)
        {
            yaw = Mathf.Repeat(orbitYaw, 360f);
            pitch = Mathf.Clamp(orbitPitch, -15f, 30f);
            distance = Mathf.Clamp(orbitDistance, characterHeight * .45f, characterHeight * 4.5f);
            UpdateCamera();
        }

        public bool SelectHostCharacter(string outfitId, string characterId)
        {
            if (CharacterCount == 0 || string.IsNullOrEmpty(characterId)) return false;
            int index = Array.FindIndex(catalog.entries, entry => entry.id == outfitId && entry.CharacterId == characterId);
            if (index < 0) index = Array.FindIndex(catalog.entries, entry => entry.CharacterId == characterId);
            if (index < 0) return false;
            if (index != requestedIndex) SelectCharacter(index);
            return true;
        }

        public bool EnterWardrobe() => EnterExplorationPlace("dressing_room", null, "noon");

        internal void SetStoryStage(bool active)
        {
            if (storyStage == active) return;
            storyStage = active;
            if (characterContainer != null)
            {
                if (active) storyCharacterVisible = characterContainer.gameObject.activeSelf;
                characterContainer.gameObject.SetActive(!active && storyCharacterVisible);
            }
            if (pedestal != null)
            {
                if (active) storyPedestalVisible = pedestal.gameObject.activeSelf;
                pedestal.gameObject.SetActive(!active && storyPedestalVisible);
            }
            overlay?.SetVisible(!active);
            if (!active)
            {
                if (viewerCamera != null) UpdateCamera();
            }
        }

        internal string RemoteStageRelease { get; set; }
        internal string PackagedStageDirectory { get; set; }

        internal string RemoteStagePath(string key)
        {
            if (string.IsNullOrEmpty(key)) return null;
            if (!string.IsNullOrEmpty(PackagedStageDirectory))
                return Path.Combine(PackagedStageDirectory, key.ToLowerInvariant() + ".bundle");
            if (string.IsNullOrEmpty(RemoteStageRelease)) return null;
            return Path.Combine(Application.persistentDataPath, "remote-content", RemoteStageRelease, key.ToLowerInvariant() + ".bundle");
        }

        internal static string ExplorationAssetKey(string place, string scene, string time) =>
            place == "classroom" ? time switch
            {
                "evening" => "ClassroomEvening",
                "night" => "ClassroomNight",
                _ => "ClassroomNoon"
            } : scene;

        internal bool EnterExplorationPlace(string place, string scene, string time, GameObject stageModel = null)
        {
            if (string.IsNullOrEmpty(place)) place = "dressing_room";
            time = time is "morning" or "evening" or "night" ? time : "noon";
            if (place == "classroom" && time == "morning") time = "noon";
            var prefab = Resources.Load<GameObject>("Showcase/Wardrobe/Room");
            var room = prefab != null ? prefab.GetComponent<ShowcaseDressingRoom>() : null;
            if (room == null) return false;
            var stageLight = FindFirstObjectByType<Light>();
            var stageVolume = FindFirstObjectByType<Volume>();
            if (place == "dressing_room")
            {
                DressingRoom = Instantiate(room, transform);
                DressingRoom.Initialize(characterContainer, viewerCamera, WardrobeHead);
                wardrobeEnvironment = DressingRoom.GetComponent<WardrobeEnvironment>();
                wardrobeEnvironment?.Initialize(viewerCamera, stageLight, stageVolume);
                explorationScene = "dress_dressroom-00-00-noon";
                time = "noon";
            }
            else if (!LoadExplorationScene(place, scene, time, room, stageLight, stageVolume, stageModel)) return false;
            ExplorationPlace = place;
            explorationTime = time;
            builtInWardrobe = ReadBuiltInWardrobe();
            wardrobe = true;
            RefreshWardrobeCatalog();
            if (pedestal != null) pedestal.gameObject.SetActive(false);
            SetSunset(explorationTime == "evening");
            return true;
        }

        bool LoadExplorationScene(string place, string scene, string time, ShowcaseDressingRoom wardrobeRoom,
                                  Light stageLight, Volume stageVolume, GameObject stageModel)
        {
            string asset = ExplorationAssetKey(place, scene, time);
            if (string.IsNullOrEmpty(asset)) return false;
            var model = stageModel != null ? stageModel : Resources.Load<GameObject>("Showcase/Exploration/" + asset);
            if (model == null) return false;

            var instance = Instantiate(model, transform);
            Transform entrance = instance.transform.Find("Entrance");
            Transform stand = instance.transform.Find("ActorStand");
            BoxCollider floor = instance.transform.Find("Floor")?.GetComponent<BoxCollider>();
            var preset = wardrobeRoom.GetComponent<WardrobeEnvironment>();
            if (entrance == null || stand == null || floor == null || preset == null ||
                !instance.TryGetComponent<ClassroomEnvironment>(out var environment))
            {
                Destroy(instance);
                return false;
            }
            wardrobeEnvironment = environment.Initialize(viewerCamera, stageLight, stageVolume, preset, freeCamera: true);
            if (wardrobeEnvironment == null)
            {
                Destroy(instance);
                return false;
            }
            explorationEnvironment = environment;
            explorationScene = place == "classroom" ? "adv_schoolroom-00-00-" + time : asset;
            explorationFloor = floor;
            DressingRoom = instance.AddComponent<ShowcaseDressingRoom>();
            DressingRoom.entrance = entrance;
            DressingRoom.stand = stand;
            DressingRoom.performance = wardrobeRoom.performance;
            DressingRoom.Initialize(characterContainer, viewerCamera, WardrobeHead, exploring: true);
            return true;
        }

        internal void BeginExploration(bool actorPresent = true)
        {
            exploration = new RoomExploration(DressingRoom, viewerCamera, explorationFloor, ExplorationPlace)
                { ActorPresent = actorPresent };
            if (explorationFloor != null && DressingRoom.GetComponentInChildren<CampusBystanders>() == null)
                CampusBystanders.Populate(explorationEnvironment, explorationFloor,
                    DressingRoom.entrance, DressingRoom.stand, explorationScene, explorationTime);
            orbitInput.Reset();
            Debug.Log($"CAMPUS_EXPLORATION_READY place={ExplorationPlace} scene={explorationScene} time={explorationTime}");
            if (ExplorationPlace == "classroom")
            {
                string label = char.ToUpperInvariant(explorationTime[0]) + explorationTime.Substring(1);
                Debug.Log($"CLASSROOM_EXPLORATION_READY time={explorationTime} asset=Classroom{label}");
            }
        }

        internal bool IsNearExplorationActor => exploration != null && exploration.NearActor;
        internal void SetExplorationActorPresent(bool present)
        {
            if (exploration != null) exploration.ActorPresent = present;
        }

        internal void SetExplorationEncounterActors(Transform[] actors)
        {
            if (exploration != null) exploration.EncounterActors = actors;
        }

        internal void SetEncounterCamera(bool active)
        {
            if (encounterCamera == active) return;
            encounterCamera = active;
            exploration?.SetStick(false, Vector2.zero);
            if (!active) UpdateCamera();
        }

        internal bool RefreshExplorationActorLighting() => explorationEnvironment?.RefreshActorLighting() == true;

        internal SceneCameraClearance ExplorationCameraClearance => exploration?.CameraClearance;

        internal void MoveInExploration(string direction) => exploration?.Step(direction);

        internal void SetExplorationStick(bool active, Vector2 direction) => exploration?.SetStick(active, direction);

        internal bool GreetExplorationActor() =>
            IsNearExplorationActor && DressingRoom.TryGreet(WornWardrobeOutfit);

        internal void EndWardrobeExploration()
        {
            exploration = null;
            orbitInput.Reset();
            DressingRoom.EndExploration();
            ResetView();
        }

        internal bool ApplyCallLighting()
        {
            if (wardrobeEnvironment != null) return true;
            var room = Resources.Load<GameObject>("Showcase/Wardrobe/Room");
            if (room == null || !room.TryGetComponent<WardrobeEnvironment>(out var preset)) return false;
            wardrobeEnvironment = preset.CreateForCall(characterContainer, viewerCamera,
                FindFirstObjectByType<Light>(), FindFirstObjectByType<Volume>());
            ApplyCharacterLighting();
            return true;
        }

        internal void UpdateCallHeadLighting(Transform face)
        {
            foreach (var material in characterMaterials)
                WardrobeEnvironment.ApplyHeadDirections(material, face);
            foreach (var material in WardrobeHead.Materials)
                WardrobeEnvironment.ApplyHeadDirections(material, face);
        }

        internal void RefreshWardrobeCatalog()
        {
            var entries = ReadWardrobeEntries(builtInWardrobe);
            string requested = requestedIndex >= 0 && requestedIndex < CharacterCount ? catalog.entries[requestedIndex].id : null;
            catalog = new ShowcaseCatalogData { entries = entries.ToArray() };
            CurrentIndex = entries.FindIndex(entry => entry.id == CurrentCharacterId);
            requestedIndex = entries.FindIndex(entry => entry.id == requested);
        }

        ShowcaseCharacter[] ReadBuiltInWardrobe()
        {
            var source = Resources.Load<TextAsset>("Showcase/Wardrobe/catalog");
            var outfits = new List<ShowcaseCharacter>(catalog.entries);
            if (source != null)
                outfits.AddRange(JsonUtility.FromJson<ShowcaseCatalogData>(source.text).entries);
            return outfits.ToArray();
        }

        static List<ShowcaseCharacter> ReadWardrobeEntries(ShowcaseCharacter[] builtIn)
        {
            var entries = new List<ShowcaseCharacter>(builtIn);
            var ids = new HashSet<string>(StringComparer.Ordinal);
            foreach (var entry in entries) ids.Add(entry.id);
            string root = Path.Combine(Application.persistentDataPath, "wardrobe-packs");
            if (Directory.Exists(root))
            {
                var folders = Directory.GetDirectories(root);
                Array.Sort(folders, StringComparer.Ordinal);
                foreach (string folder in folders)
                {
                    if (Path.GetFileName(folder).StartsWith(".", StringComparison.Ordinal)) continue;
                    string bundle = Path.Combine(folder, "models.bundle");
                    string index = Path.Combine(folder, "catalog.json");
                    if (!File.Exists(bundle) || !File.Exists(index)) continue;
                    var pack = JsonUtility.FromJson<ShowcaseCatalogData>(File.ReadAllText(index));
                    foreach (var entry in pack.entries)
                    {
                        if (!ids.Add(entry.id)) continue;
                        entry.wardrobeBundle = bundle;
                        entry.previewOnly = true;
                        entries.Add(entry);
                    }
                }
            }
            return entries;
        }

        public string[] WardrobeOutfits() => Array.ConvertAll(catalog.entries, entry => entry.id);

        internal ShowcaseCharacter[] WardrobeEntries() => catalog.entries;

        internal string CharacterForOutfit(string id) => string.IsNullOrEmpty(id) ? null :
            Array.Find(catalog.entries, entry => entry.id == id)?.CharacterId ?? id.Split('-')[0];

        public bool SelectWardrobeOutfit(string id)
        {
            if (!wardrobe || string.IsNullOrEmpty(id)) return false;
            int index = Array.FindIndex(catalog.entries, entry => entry.id == id);
            if (index < 0) return false;
            if (index != requestedIndex || !IsLoading && CurrentCharacterId != id) SelectCharacter(index);
            return true;
        }

        public bool HasWardrobeOutfit(string id) => wardrobe && Array.Exists(catalog.entries, entry => entry.id == id);

        internal bool CanLoadWardrobeOutfit(string id, string role)
        {
            if (string.IsNullOrEmpty(id)) return false;
            if (HasWardrobeOutfit(id)) return true;
            string body = "mdl_chr_" + id + "_body";
            return System.Text.RegularExpressions.Regex.IsMatch(id, "^" + role + "-[a-z0-9]+-[0-9]+$") &&
                File.Exists(Path.Combine(Application.persistentDataPath, "wardrobe-sources", body + ".unity3d")) &&
                OriginalPhysicsConfiguration.HasWardrobePart(role, body);
        }

        internal IEnumerator WearWardrobeOutfit(string id, Action<bool> complete)
        {
            if (HasWardrobeOutfit(id))
            {
                if (id == CurrentCharacterId && !IsLoading)
                {
                    WardrobeBody.Clear();
                    if (!wardrobeHeadOverridden) WardrobeHead.Clear();
                    DressingRoom.RefreshOutfitPose(id);
                    ApplyCharacterOutline();
                }
                else
                {
                    SelectWardrobeOutfit(id);
                    yield return null;
                    while (IsLoading) yield return null;
                }
                complete(CurrentCharacterId == id);
                yield break;
            }
            bool equipped = false;
            yield return WardrobeBody.Equip(currentCharacter, CurrentEntry.CharacterId,
                "mdl_chr_" + id + "_body", success => equipped = success);
            if (equipped)
            {
                if (!wardrobeHeadOverridden) yield return EquipDefaultWardrobeHead();
                DressingRoom.RefreshOutfitPose(id);
                ApplyCharacterLighting();
                ApplyCharacterOutline();
            }
            complete(equipped);
        }

        public void SetWardrobeViewingRegion(float bottom, float top, float left, float right, bool browsing, bool headFocus)
        {
            if (!wardrobe || top - bottom < .2f) return;
            if (wardrobeBrowsing != browsing)
            {
                wardrobeBrowsing = browsing;
                orbitInput.Reset();
            }
            wardrobeHeadFocus = browsing && headFocus;
            var region = new Vector2(Mathf.Clamp01(bottom), Mathf.Clamp01(top));
            var horizontal = right - left >= .25f
                ? new Vector2(Mathf.Clamp01(left), Mathf.Clamp01(right)) : new Vector2(0f, 1f);
            if ((wardrobeRegion - region).sqrMagnitude < .0001f &&
                (wardrobeHorizontalRegion - horizontal).sqrMagnitude < .0001f) return;
            wardrobeRegion = region;
            wardrobeHorizontalRegion = horizontal;
            UpdateCamera();
        }

        public void TapCharacter(Vector2 screenPosition)
        {
            if (IsLoading || viewerCamera == null) return;
            var ray = viewerCamera.ScreenPointToRay(screenPosition);
            if (IsInterfaceBlocked)
            {
                waitingActorTap?.Invoke(ray);
                return;
            }
            if (EncounterActorTap?.Invoke(ray) == true) return;
            if (exploration != null)
            {
                exploration.TapFloor(screenPosition);
                return;
            }
            if (!IsReady || wardrobe || Reactions == null) return;
            if(Reactions.HitTest(ray))Reactions.TryReact();
        }

        internal void SetWaitingActorTap(Action<Ray> callback)
        {
            if (waitingActorTap == callback) return;
            waitingActorTap = callback;
            orbitInput?.Reset();
        }
        public void SetReactionVoice(bool enabled){IsReactionVoiceEnabled=enabled;if(Reactions!=null)Reactions.VoiceEnabled=enabled;overlay?.RefreshControls();}
        void OnApplicationFocus(bool focused)
        {
            if (!focused) ResetStageInput();
        }

        void OnApplicationPause(bool paused)
        {
            if (paused) ResetStageInput();
        }

        void ResetStageInput()
        {
            orbitInput?.Reset();
            exploration?.SetStick(false, Vector2.zero);
            if (waitingActorTap != null) Reactions?.StopDialogueTap();
            if (!storyStage) Reactions?.StopReaction();
        }

        public void SetAutoRotate(bool value)
        {
            IsAutoRotate = value;
            overlay?.RefreshControls();
        }

        public void SetOutline(bool value)
        {
            IsOutlineEnabled = value;
            ApplyCharacterOutline();
            overlay?.RefreshControls();
        }

        void ApplyCharacterOutline()
        {
            foreach (var renderer in outlineRenderers)
                if (renderer != null) renderer.enabled = IsOutlineEnabled &&
                    !WardrobeHead.Replaces(renderer) && !WardrobeBody.Replaces(renderer);
            WardrobeHead.SetOutline(IsOutlineEnabled);
            WardrobeBody.SetOutline(IsOutlineEnabled);
        }

        public void SetSunset(bool value)
        {
            IsSunset = value;
            ApplyCharacterLighting();
            if (viewerCamera != null)
                viewerCamera.backgroundColor = value ? new Color(.91f, .84f, .74f) : new Color(.85f, .88f, .89f);
            if (colorAdjustments != null)
            {
                colorAdjustments.postExposure.Override(value ? -.1f : 0f);
                colorAdjustments.contrast.Override(value ? 5.5f : 0f);
                colorAdjustments.saturation.Override(value ? 7.5f : 0f);
                colorAdjustments.colorFilter.Override(Color.white);
            }
            overlay?.RefreshControls();
        }

        void ApplyCharacterLighting()
        {
            if (currentCharacter != null && explorationEnvironment != null && explorationEnvironment.HasActorShadows)
                foreach (var skin in currentCharacter.GetComponentsInChildren<SkinnedMeshRenderer>(true))
                    if (!skin.name.StartsWith("Outline_", StringComparison.Ordinal))
                        skin.shadowCastingMode = ShadowCastingMode.On;

            ApplyActorLighting(characterMaterials, IsSunset);
            ApplyActorLighting(WardrobeHead.Materials, IsSunset);
            ApplyActorLighting(WardrobeBody.Materials, IsSunset);
        }

        internal void ApplyActorLighting(IEnumerable<Material> materials, bool sunset)
        {
            var light = sunset ? new Vector4(.8666667f, .7561498f, .682353f, 1f) : Vector4.one;
            var shade = sunset ? new Vector4(.735849f, .565771f, .675978f, 1f) : new Vector4(.8f, .8f, .85f, 1f);
            var rim = sunset ? new Vector4(1.4395f, .63065f, .36176f, .5f) : new Vector4(.15f, .18f, .22f, .5f);
            var highlight = sunset ? new Vector4(.981132f, .671591f, .467426f, 1f) : Vector4.one;
            foreach (var material in materials)
            {
                if (wardrobeEnvironment != null)
                {
                    wardrobeEnvironment.ApplyActorLighting(material);
                    continue;
                }
                SetVector(material, "_OutlineParam", new Vector4(.1f, .2f, 1f, 1f));
                SetVector(material, "_MatCapLightColor", light);
                SetVector(material, "_ShadeMultiplyColor", shade);
                SetVector(material, "_MatCapMainLight", Direction(-40f, 15f, 0f));
                SetVector(material, "_MatCapParam", new Vector4(.3f, 0f, 1f, 0f));
                SetVector(material, "_MatCapRimLight", Direction(20f, 15f, 32f));
                SetVector(material, "_MatCapRimColor", rim);
                SetVector(material, "_EyeHighlightColor", highlight);
                SetVector(material, "_ShadeAdditiveColor", Vector4.zero);
                SetVector(material, "_GlobalLightParameter", Vector4.zero);
            }
        }

        internal IEnumerator EquipWardrobeHead(string id, Action<bool> complete)
        {
            bool useOverride = !string.IsNullOrEmpty(id);
            bool equipped = true;
            if (useOverride)
            {
                yield return WardrobeHead.Equip(currentCharacter, CurrentEntry.CharacterId, id,
                    success => equipped = success);
            }
            else yield return EquipDefaultWardrobeHead();

            if (equipped)
            {
                wardrobeHeadOverridden = useOverride;
                ApplyCharacterLighting();
                ApplyCharacterOutline();
            }
            complete(equipped);
        }

        IEnumerator EquipDefaultWardrobeHead() =>
            WardrobeHead.EquipDefaultHead(currentCharacter, CurrentEntry.CharacterId, WardrobeBody.OutfitId);

        internal static Vector4 Direction(float yawDegrees, float pitchDegrees, float w)
        {
            float y = yawDegrees * Mathf.Deg2Rad, p = pitchDegrees * Mathf.Deg2Rad;
            return new Vector4(Mathf.Sin(y) * Mathf.Cos(p), Mathf.Sin(p), Mathf.Cos(y) * Mathf.Cos(p), w);
        }

        static void SetVector(Material material, string property, Vector4 value)
        {
            if (material.HasProperty(property)) material.SetVector(property, value);
        }

        public void Orbit(Vector2 screenDelta)
        {
            if ((!IsReady && exploration == null) || IsInterfaceBlocked) return;
            if (exploration != null)
            {
                exploration.Look(screenDelta);
                return;
            }
            if (wardrobe)
            {
                if (wardrobeBrowsing) return;
                yaw = Mathf.Clamp(yaw - screenDelta.x / Mathf.Max(Screen.width, 1) * 110f, -30f, 36f);
                pitch = Mathf.Clamp(pitch + screenDelta.y / Mathf.Max(Screen.height, 1) * 105f, -13f, 28f);
                return;
            }
            IsAutoRotate = false;
            yaw = Mathf.Repeat(yaw - screenDelta.x / Mathf.Max(Screen.width, 1) * 260f, 360f);
            pitch = Mathf.Clamp(pitch + screenDelta.y / Mathf.Max(Screen.height, 1) * 85f, -15f, 30f);
            overlay?.RefreshControls();
        }

        public void Zoom(float factor)
        {
            if (!IsReady || IsInterfaceBlocked || factor <= 0f || exploration != null) return;
            if (DressingRoom != null)
            {
                if (!wardrobeBrowsing) wardrobeZoom = Mathf.Clamp(wardrobeZoom * factor, .40f, 1.12f);
                return;
            }
            distance = Mathf.Clamp(distance * factor, characterHeight * .45f, characterHeight * 4.5f);
        }

        internal void PanWardrobeView(Vector2 screenDelta)
        {
            if (!wardrobe || wardrobeBrowsing || !IsReady || IsInterfaceBlocked || exploration != null) return;
            wardrobePan += screenDelta / Mathf.Max(Screen.height, 1) * DressingRoom.VisibleWorldHeight;
            wardrobePan.x = Mathf.Clamp(wardrobePan.x, -.50f, .50f);
            wardrobePan.y = Mathf.Clamp(wardrobePan.y, -.85f, .85f);
        }

        internal void SetCallShot(string shot, Transform head)
        {
            if (!DialogueCameraFraming.CallShot(shot) && shot != "knee_up") return;
            bool opening = callShot == null;
            callShot = shot;
            callHead = head;
            if (opening) FrameCall(1f);
        }

        internal void EndCallCamera()
        {
            callShot = null;
            callHead = null;
        }

        void FrameCall(float blend)
        {
            var feet = characterContainer.position;
            var head = callHead != null ? callHead.position : feet + Vector3.up * (characterHeight * .9f);
            float height = Mathf.Max(.8f, head.y - feet.y);
            var crop = DialogueCameraFraming.Crop(callShot);
            var bottom = new Vector3(head.x, feet.y + crop.bottom * height, head.z);
            var crown = head + Vector3.up * (.12f * height);
            var aim = Vector3.Lerp(bottom, crown, .46f);
            float halfSpan = Mathf.Max((crown.y - bottom.y) / 1.48f,
                crop.halfWidth * height / (.88f * Mathf.Max(.1f, viewerCamera.aspect)));
            float reach = halfSpan / Mathf.Tan(viewerCamera.fieldOfView * .5f * Mathf.Deg2Rad);
            float natural = Mathf.Atan2(feet.y + 1.47f - head.y, reach) * Mathf.Rad2Deg;
            float rise = Mathf.Tan(DialogueCameraFraming.Elevation(null, natural) * Mathf.Deg2Rad) * reach;
            var position = aim + transform.forward * reach + Vector3.up * rise;
            var rotation = Quaternion.LookRotation(aim - position, Vector3.up);
            var camera = viewerCamera.transform;
            camera.SetPositionAndRotation(Vector3.Lerp(camera.position, position, blend),
                Quaternion.Slerp(camera.rotation, rotation, blend));
        }

        void UpdateCamera()
        {
            if (viewerCamera == null || storyStage || encounterCamera) return;
            if (exploration != null)
            {
                exploration.Frame(Time.unscaledDeltaTime);
                if (EncounterActorTap == null && RefreshExplorationActorLighting())
                    ApplyCharacterLighting();
                return;
            }
            if (DressingRoom != null)
            {
                if (!IsDressingRoom) return;
                DressingRoom.Frame(characterHeight, wardrobeRegion, wardrobeHorizontalRegion,
                    wardrobeBrowsing ? 1f : wardrobeZoom, wardrobeBrowsing ? 0f : yaw,
                    wardrobeBrowsing ? 2f : pitch, wardrobeBrowsing ? Vector2.zero : wardrobePan,
                    wardrobeHeadFocus);
                return;
            }
            if (callShot != null)
            {
                FrameCall(1f - Mathf.Exp(-12f * Time.unscaledDeltaTime));
                return;
            }
            var target = new Vector3(0f, characterHeight * focusHeight, 0f);
            var rotation = Quaternion.Euler(-pitch, yaw, 0f);
            float framingDistance = distance * (landscapePresentation ? 1.08f : 1f);
            float worldWidth = 2f * framingDistance * Mathf.Tan(viewerCamera.fieldOfView * .5f * Mathf.Deg2Rad) * viewerCamera.aspect;
            target += rotation * Vector3.right * ((.5f - presentationCenterX) * worldWidth);
            viewerCamera.transform.position = target + rotation * new Vector3(0f, 0f, framingDistance);
            viewerCamera.transform.LookAt(target, Vector3.up);
        }

        void SetupCameraAndStage()
        {
            if (viewerCamera == null) viewerCamera = Camera.main;
            if (viewerCamera == null)
            {
                viewerCamera = new GameObject("ShowcaseCamera", typeof(Camera), typeof(AudioListener)).GetComponent<Camera>();
                viewerCamera.tag = "MainCamera";
            }
            if (FindFirstObjectByType<AudioListener>() == null) viewerCamera.gameObject.AddComponent<AudioListener>();
            viewerCamera.clearFlags = CameraClearFlags.SolidColor;
            viewerCamera.fieldOfView = 32f;
            DialogueCameraFraming.ConfigureProjection(viewerCamera);
            viewerCamera.nearClipPlane = .03f;
            viewerCamera.farClipPlane = 100f;
            viewerCamera.allowHDR = true;
            viewerCamera.GetUniversalAdditionalCameraData().renderPostProcessing = true;
            if (!createStage) return;
            var stageReference = Resources.Load<Material>("ShowcaseStageReference");
            Shader fallbackShader = null;
            if (stageReference == null || stageReference.shader == null || !stageReference.shader.isSupported)
            {
                Debug.LogError("ShowcaseStageReference is missing or unsupported; attempting the explicit URP/Lit fallback.");
                stageReference = null;
                fallbackShader = Shader.Find("Universal Render Pipeline/Lit");
                if (fallbackShader == null || !fallbackShader.isSupported)
                {
                    Debug.LogError("URP/Lit fallback is unavailable; the optional display pedestal was skipped.");
                    return;
                }
            }
            pedestal = new GameObject("DisplayPedestal").transform;
            pedestal.SetParent(transform, false);
            AddStageDisc("PedestalBase", pedestal, new Vector3(0f, -.029f, 0f), new Vector3(.78f, .012f, .78f), new Color(.60f, .46f, .34f), stageReference, fallbackShader);
            AddStageDisc("PedestalTop", pedestal, new Vector3(0f, -.014f, 0f), new Vector3(.73f, .014f, .73f), new Color(.91f, .86f, .77f), stageReference, fallbackShader);
            if (FindFirstObjectByType<Light>() == null)
            {
                var light = new GameObject("ShowcaseStageLight").AddComponent<Light>();
                light.type = LightType.Directional;
                light.intensity = 1f;
                light.transform.rotation = Quaternion.Euler(45f, -25f, 0f);
            }
        }

        void AddStageDisc(string name, Transform parent, Vector3 position, Vector3 scale, Color color,
            Material reference, Shader fallbackShader)
        {
            var disc = GameObject.CreatePrimitive(PrimitiveType.Cylinder);
            disc.name = name;
            disc.transform.SetParent(parent, false);
            disc.transform.localPosition = position;
            disc.transform.localScale = scale;
            var collider = disc.GetComponent<CapsuleCollider>();
            if (collider != null) Destroy(collider);
            var material = reference != null ? new Material(reference) : new Material(fallbackShader);
            material.name = name + " (Viewer)";
            material.SetColor("_BaseColor", color);
            material.SetFloat("_Smoothness", .2f);
            disc.GetComponent<MeshRenderer>().sharedMaterial = material;
            stageMaterials.Add(material);
        }

        void ResolvePostProcessing()
        {
            foreach (var volume in FindObjectsByType<Volume>(FindObjectsSortMode.None))
            {
                if (volume.sharedProfile == null || !volume.sharedProfile.Has<ColorAdjustments>()) continue;
                ownedVolumeProfile = volume.profile;
                ownedVolumeProfile.TryGet(out colorAdjustments);
                break;
            }
        }

        void ReleaseCharacter()
        {
            if (wardrobeHeadOverridden) WardrobeHead.Detach();
            else WardrobeHead.Clear();
            WardrobeBody.Clear();
            if (DressingRoom != null) DressingRoom.ReleaseActor();
            if (Reactions != null) Reactions.StopReaction();
            Reactions = null;
            if (currentCharacter != null)
            {
                currentCharacter.SetActive(false);
                Destroy(currentCharacter);
            }
            foreach (var material in characterMaterials) if (material != null) Destroy(material);
            characterMaterials.Clear();
            outlineRenderers.Clear();
        }

        void OnDestroy()
        {
            ++loadVersion;
            ReleaseCharacter();
            WardrobeHead.Clear();
            overlay?.Dispose();
            foreach (var material in stageMaterials) if (material != null) Destroy(material);
            if (ownedVolumeProfile != null) Destroy(ownedVolumeProfile);
        }
    }
}
