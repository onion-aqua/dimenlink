using System;
using System.Collections.Generic;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEngine;
using Pose=Campus.Showcase.OriginalSwingCore.Pose;
using Config=Campus.Showcase.OriginalPhysicsConfiguration;

namespace Campus.Showcase
{
    /// <summary>Source configuration plus recovered ActorSwing arithmetic. Scene scheduling is implemented by this host.</summary>
    // Animation, gaze and wardrobe pose writes have completed by this point.
    // Keep the original solver as the final normal-frame transform writer.
    [DefaultExecutionOrder(900)]
    public sealed class ShowcaseOriginalPhysicsPlayer:MonoBehaviour
    {
        const float MaxHairDeflection = 60f;
        const float MaxHairAngularSpeed = 720f;
        const float HairRecoveryReduction = .13f;
        const float GarmentRecoveryReduction = .17f;

        public bool IsReady {get;private set;}
        public bool SimulationEnabled {get;set;}=true;
        public int ActiveBoneCount=>nodes?.Length??0;
        public int ColliderCount=>statics?.Length??0;
        public int HairDriverCount=>hairs?.Length??0;
        public int SkirtDriverCount=>skirts?.Length??0;
        public int ChainLayerCount=>chains?.Length??0;
        public int ChainSegmentCount=>chains?.Sum(c=>c.colliders.Length)??0;
        public int ProcessedChainLayerCount{get;private set;}
        public int ProcessedChainSegmentCount=>chains?.Take(ProcessedChainLayerCount).Sum(c=>c.colliders.Length)??0;
        public int ResetCount{get;private set;}
        public int StepCount{get;private set;}
        public int CollisionCount{get;private set;}
        public int InvalidStateCount{get;private set;}
        public float MaxDeflection{get;private set;}
        public float MaxSlide{get;private set;}
        public double LastSimulationMilliseconds{get;private set;}
        Node[] nodes;StaticCollider[] statics;Hair[] hairs;Skirt[] skirts;
        OriginalSwingCollision.JobCollider[] staticJobs;
        ChainLayer[] chains; Dictionary<int,ChainBatch> chainBatches; Node[][] depthLayers;
        Dictionary<Transform, InitialPose> initialPoses;
        Dictionary<string, Transform> baseBones;
        Config.Component[] baseComponents;
        WardrobeBinding wardrobeBody, wardrobeHair;
        Transform hips;
        ShowcaseReactionPlayer motion;bool resetPending;int lastFrame=-1;
        int authoredPoseFrame = -1;
        Vector3 previousRoot;Quaternion previousRootRotation;
        sealed class InitialPose{public Pose local,root;}
        sealed class WardrobeBinding
        {
            public Config.Component[] components;
            public Dictionary<string, Transform> bones;
        }
        sealed class Node:IComparable<Node>{
            public Transform transform;public Config.Component source;public OriginalSwingCore.OriginalBone parameters;
            public OriginalSwingCore.State state;public OriginalSwingCollision.JobCollider collider;
            public Pose authored,modeling;public Node parent,child,referenceNode;public int depth;public Transform reference;
            public InitialPose initial;
            public bool useLimits;public Vector3 minimum,maximum;public OriginalSwingCollision.AxisFlags referenceMin,referenceMax;
            public float seatDynamicCorrection;public Pose parentPose;public Quaternion defaultRotation;public Vector3 correction;
            public bool isHair;
            public Quaternion hairSwingOffset = Quaternion.identity;
            public OriginalSwingCore.PrewarmCache prewarmCache;
            public int CompareTo(Node other)=>depth-other.depth;
        }
        sealed class ChainLayer:IComparable<ChainLayer>{public Node[] bones;public OriginalSwingCollision.JobCollider[] colliders;public int depth;public float initialLoopLength,smoothing;public bool sourceAround;public bool[] collisions;public int CompareTo(ChainLayer other)=>depth-other.depth;}
        sealed class ChainBatch{public Node[] points;public Vector3[] positions,scratch;public bool[] collided,around;public int segmentCount;}
        sealed class StaticCollider{public Transform transform;public OriginalSwingCollision.JobCollider collider;}
        sealed class Hair{public Transform bone,head,neck;public OriginalQuartzDrivers.HairSettings settings;public Pose authored;}
        sealed class Skirt{public Transform bone,reference;public OriginalQuartzDrivers.SkirtSettings settings;public Quaternion initialReference;public Pose authored;}
        static int Depth(Transform t){int d=0;while(t.parent!=null){d++;t=t.parent;}return d;}
        static Pose Local(Transform t)=>new Pose(t.localPosition,t.localRotation);
        Pose RootPose(Transform t)=>new Pose(transform.InverseTransformPoint(t.position),Quaternion.Inverse(transform.rotation)*t.rotation);
        void SetRoot(Transform t,Pose p){t.SetPositionAndRotation(transform.TransformPoint(p.position),transform.rotation*p.rotation);}
        static OriginalSwingCollision.RawCollider Collider(JToken c)=>new OriginalSwingCollision.RawCollider{
            type=(OriginalSwingCollision.ColliderType)(int)c["type"],collisionMask=(int)c["collisionMask"],
            seatDynamicCorrectionDisableCollisionMask=(int?)c["seatDynamicCorrectionDisableCollisionMask"]??0,
            vector3_A=Config.Vector(c["vector3_A"]),vector3_B=Config.Vector(c["vector3_B"]),float_A=Config.Number(c["float_A"]),float_B=Config.Number(c["float_B"])};
        static OriginalSwingCollision.AxisFlags Flags(JToken t)=>new OriginalSwingCollision.AxisFlags(Config.Flag(t["x"]),Config.Flag(t["y"]),Config.Flag(t["z"]));
        // ActorAnimationInitializeData captures the assembled transform once, before animation starts.
        public void CaptureInitialTransforms()
        {
            baseBones = GetComponentsInChildren<Transform>(true).ToDictionary(bone => bone.name);
            initialPoses = baseBones.Values.ToDictionary(bone => bone,
                bone => new InitialPose { local = Local(bone), root = RootPose(bone) });
        }
        public void Initialize(ShowcaseOriginalPhysicsProfile profile,ShowcaseReactionPlayer owner = null)
        {
            if (profile == null || (owner != null && !owner.IsReady)) return;
            motion = owner;
            if(initialPoses==null)throw new InvalidOperationException("Capture initial transforms before initializing the animation player.");
            baseComponents = Config.Parse(profile).components;
            hips = baseBones[string.IsNullOrEmpty(profile.hipsBoneName) ? "Hips" : profile.hipsBoneName];
            foreach (var source in baseComponents.Where(c => c.type == "ActorSwingDynamicBone" && c.enabled && c.inScope))
            {
                if (baseBones.ContainsKey(source.name)) continue;
                if (!source.name.EndsWith("_End", StringComparison.Ordinal) ||
                    !baseBones.TryGetValue(source.parentName, out var parent))
                    throw new InvalidOperationException("Source physics node missing: " + source.name);
                var tip = new GameObject(source.name).transform;
                tip.SetParent(parent, false);
                tip.SetLocalPositionAndRotation(source.localPosition, source.localRotation);
                tip.localScale = source.localScale;
                baseBones.Add(source.name, tip);
                initialPoses.Add(tip, new InitialPose { local = Local(tip), root = RootPose(tip) });
            }
            BindPhysics(null, null);
        }

        internal bool BindWardrobePart(string part, Config.Component[] components, Dictionary<string, Transform> bones)
        {
            if (!IsReady) return false;
            var replacement = components == null ? null : new WardrobeBinding { components = components, bones = bones };
            var body = part == "body" ? replacement : wardrobeBody;
            var hair = part == "hair" ? replacement : wardrobeHair;
            RestoreAuthoredPose();
            try { BindPhysics(body, hair); }
            catch (Exception error) when (error is InvalidOperationException || error is KeyNotFoundException || error is ArgumentException)
            {
                Debug.LogWarning($"Wardrobe {part} physics could not bind: {error.Message}");
                return false;
            }
            wardrobeBody = body;
            wardrobeHair = hair;
            return true;
        }

        void BindPhysics(WardrobeBinding body, WardrobeBinding hair)
        {
            var replaced = baseComponents.Where(c => (body == null || c.part != "body") && (hair == null || c.part != "hair"));
            var components = replaced.Concat(body?.components ?? Array.Empty<Config.Component>())
                .Concat(hair?.components ?? Array.Empty<Config.Component>()).ToArray();
            var partPoses = new Dictionary<Transform, InitialPose>();
            Transform Resolve(string part, string name, bool crossPart = false)
            {
                if (name == null) return null;
                var binding = part == "body" ? body : part == "hair" ? hair : null;
                if (binding == null) return baseBones.GetValueOrDefault(name);
                if (binding.bones.TryGetValue(name, out var bone)) return bone;
                return crossPart ? baseBones.GetValueOrDefault(name) : null;
            }
            Transform Require(string part, string name, bool crossPart = false) => Resolve(part, name, crossPart) ??
                throw new InvalidOperationException("Source physics node missing: " + name);
            InitialPose Initial(Transform bone)
            {
                if (initialPoses.TryGetValue(bone, out var initial) || partPoses.TryGetValue(bone, out initial)) return initial;
                var local = Local(bone);
                initial = new InitialPose { local = local, root = Pose.Multiply(Initial(bone.parent).root, local) };
                partPoses.Add(bone, initial);
                return initial;
            }
            var dynamic = components.Where(c => c.type == "ActorSwingDynamicBone" && c.enabled && c.inScope);
            var nodes=dynamic.Select(c=>{
                var t=Require(c.part,c.name);var d=c.data;var local=Local(t);var initial=Initial(t);
                var p=new OriginalSwingCore.OriginalBone{dynamicType=(int)d["dynamicType"],resetType=(int)d["resetType"],damping=Config.Number(d["damping"]),stiffness=Config.Number(d["stiffness"]),spring=Config.Number(d["spring"]),pendulum=Config.Number(d["pendulum"]),pendulumRange=Config.Number(d["pendulumRange"]),mass=Config.Number(d["mass"]),rootWeight=Config.Number(d["rootWeight"]),axisAddXToY=Config.Number(d["axisAddXToY"]),axisAddXToZ=Config.Number(d["axisAddXToZ"]),wind=Config.Number(d["wind"]),useWindGlobalForce=Config.Flag(d["useWindGlobalForce"])};
                var region = (string)c.record["adaptation"]?["region"];
                bool isHair = c.part == "hair" || region == "hair";
                bool isGarment = region == "garment" || region == null && c.part == "body";
                if (p.dynamicType == OriginalSwingCore.Swing && (isHair || isGarment))
                {
                    // A softer pull back to the animated pose lets the existing spring carry through the stop.
                    p.damping = Mathf.Lerp(p.damping, 1f, isHair ? HairRecoveryReduction : GarmentRecoveryReduction);
                    if (p.spring > 0f && p.spring < .9f)
                        p.spring = Mathf.Lerp(p.spring, .9f, .15f);
                }
                var state=OriginalSwingCore.Initialize(ref p,initial.local,initial.root);
                var refBone=Resolve(c.part,c.Reference("referenceLimitInfo.bone"),true);
                var limit=d["limitInfo"];var model=d["modelingTransform"];
                var n=new Node{transform=t,source=c,parameters=p,state=state,initial=initial,authored=local,modeling=new Pose(Config.Vector(model["localPosition"]),Config.Rotation(model["localRotation"])),depth=Depth(t),reference=refBone,
                    useLimits=Config.Flag(limit["useLimit"]),minimum=new Vector3((float)limit["axisX"]["x"],(float)limit["axisY"]["x"],(float)limit["axisZ"]["x"]),maximum=new Vector3((float)limit["axisX"]["y"],(float)limit["axisY"]["y"],(float)limit["axisZ"]["y"]),referenceMin=Flags(d["referenceLimitInfo"]["min"]),referenceMax=Flags(d["referenceLimitInfo"]["max"]),seatDynamicCorrection=Config.Number(d["seatDynamicCorrection"])};
                n.isHair = isHair;
                n.collider=OriginalSwingCollision.Build(Collider(d["dynamicCollider"]),true,state.selfPose.position,t.parent!=null?RootPose(t.parent).position:Vector3.zero,state.selfPose.rotation,t.lossyScale,t.parent!=null);return n;
            }).ToArray();
            // Campus SortDynamicBone uses List<T>.Sort and CompareTo compares hierarchy depth only.
            // Keep its equal-depth behavior; a stable LINQ OrderBy changes reference evaluation order.
            var sortedNodes=new List<Node>(nodes);sortedNodes.Sort();nodes=sortedNodes.ToArray();
            var byTransform=nodes.ToDictionary(n=>n.transform);
            foreach(var n in nodes){if(n.transform.parent!=null)byTransform.TryGetValue(n.transform.parent,out n.parent);if(n.reference!=null)byTransform.TryGetValue(n.reference,out n.referenceNode);var children=nodes.Where(c=>c.transform.parent==n.transform).ToArray();if(children.Length>1)throw new InvalidOperationException("Unexpected branching source dynamic chain: "+n.source.name);n.child=children.FirstOrDefault();}
            // Campus defers reference-limited bones and their descendants until primary bones have
            // been solved. Depth can decrease at that boundary: preserve contiguous runs, not GroupBy.
            var primary=new List<Node>();var secondary=new List<Node>();var deferred=new HashSet<Node>();
            foreach(var n in nodes){if(n.reference!=null||n.parent!=null&&deferred.Contains(n.parent)){secondary.Add(n);deferred.Add(n);}else primary.Add(n);}
            primary.AddRange(secondary);nodes=primary.ToArray();
            var runs=new List<Node[]>();var run=new List<Node>();
            foreach(var n in nodes){if(run.Count>0&&run[0].depth!=n.depth){runs.Add(run.ToArray());run.Clear();}run.Add(n);}
            if(run.Count>0)runs.Add(run.ToArray());
            var chainLayers=new List<ChainLayer>();
            foreach(var component in components.Where(c=>c.type=="ActorSwingChain"&&c.enabled)){
                var layers=(JArray)component.data["chains"]["layers"];
                int baseDepth=Depth(Require(component.part,component.Reference("chains.layers[0].bones[0]")));
                for(int layerIndex=0;layerIndex<layers.Count;layerIndex++){
                    var layer=layers[layerIndex];if(!Config.Flag(layer["active"]))continue;
                    int boneCount=((JArray)layer["bones"]).Count;var bones=new Node[boneCount];
                    for(int i=0;i<boneCount;i++)bones[i]=byTransform[Require(component.part,component.Reference($"chains.layers[{layerIndex}].bones[{i}]"))];
                    bool around=Config.Flag(layer["around"]);int segments=around?boneCount:boneCount-1;
                    var record=new ChainLayer{bones=bones,depth=baseDepth+layerIndex,sourceAround=around,smoothing=Config.Number(layer["smoothing"]),colliders=new OriginalSwingCollision.JobCollider[segments],collisions=new bool[boneCount]};
                    for(int i=0;i<segments;i++){
                        var from=bones[i];var to=bones[(i+1)%boneCount];
                        var fromPose=from.initial.root;var toPose=to.initial.root;
                        record.colliders[i]=OriginalSwingCollision.BuildChain(Config.Number(layer["radius"]),from.collider.collisionMask,to.collider.collisionMask,fromPose.position,toPose.position,from.transform.lossyScale);
                        record.initialLoopLength+=Vector3.Distance(fromPose.position,toPose.position);
                    }
                    chainLayers.Add(record);
                }
            }
            chainLayers.Sort();
            var chains=chainLayers.Where(c=>!c.bones.Any(deferred.Contains)).Concat(chainLayers.Where(c=>c.bones.Any(deferred.Contains))).ToArray();
            var chainBatches=new Dictionary<int,ChainBatch>();
            for(int first=0;first<chains.Length;){
                int end=first+1;while(end<chains.Length&&chains[end].depth==chains[first].depth)end++;
                var points=new List<Node>();var aroundFlags=new List<bool>();
                for(int i=first;i<end;i++)for(int segment=0;segment<chains[i].colliders.Length;segment++){points.Add(chains[i].bones[segment]);aroundFlags.Add(chains[i].sourceAround);}
                int segmentCount=points.Count;var last=chains[end-1];if(!last.sourceAround)points.Add(last.bones[last.bones.Length-1]);
                chainBatches.Add(first,new ChainBatch{points=points.ToArray(),segmentCount=segmentCount,positions=new Vector3[points.Count],scratch=new Vector3[points.Count],collided=new bool[segmentCount],around=aroundFlags.ToArray()});
                first=end;
            }
            var statics=components.Where(c=>c.type=="ActorSwingStaticBone"&&c.enabled).Select(c=>{
                var t=Require(c.part,c.name);var pose=RootPose(t);return new StaticCollider{transform=t,collider=OriginalSwingCollision.Build(Collider(c.data["staticCollider"]),true,pose.position,t.parent!=null?RootPose(t.parent).position:Vector3.zero,pose.rotation,t.lossyScale,t.parent!=null)};
            }).ToArray();
            var skirts=components.Where(c=>c.type=="ActorAnimationQuartzDriverSkirtBone"&&c.enabled).Select(c=>{
                var s=c.data["setting"];var reference=Require(c.part,c.Reference("setting.referenceBone"),true);var setting=new OriginalQuartzDrivers.SkirtSettings{rotationOrder=(int)s["rotationOrder"],connectionAxis=(int)s["connectionAxis"],innerCoefficient=Config.Vector(s["innerCoefficient"]),outerCoefficient=Config.Vector(s["outerCoefficient"]),limitMin=Config.Vector(s["limitMin"]),limitMax=Config.Vector(s["limitMax"])};
                var bone=Require(c.part,c.name);
                return new Skirt{bone=bone,reference=reference,initialReference=Initial(reference).local.rotation,settings=OriginalQuartzDrivers.ConvertSkirtToUnity(setting,reference.name),authored=Local(bone)};
            }).ToArray();
            var hairs=components.Where(c=>c.type=="ActorAnimationQuartzDriverHairBone"&&c.enabled).Select(c=>{
                var s=c.data["setting"];var setting=new OriginalQuartzDrivers.HairSettings{translateConnectionAxis=(int)s["translateConnectionAxis"],rotationOrder=(int)s["rotationOrder"],rotateConnectionAxis=(int)s["rotateConnectionAxis"],composeType=(int)s["composeType"],headTranslateCoefficient=Config.Vector(s["headTranslateCoefficient"]),headTranslateLimitMin=Config.Vector(s["headTranslateLimitMin"]),headTranslateLimitMax=Config.Vector(s["headTranslateLimitMax"]),headRotateCoefficient=Config.Vector(s["headRotateCoefficient"]),headRotateLimitMin=Config.Vector(s["headRotateLimitMin"]),headRotateLimitMax=Config.Vector(s["headRotateLimitMax"]),neckRotateCoefficient=Config.Vector(s["neckRotateCoefficient"]),neckRotateLimitMin=Config.Vector(s["neckRotateLimitMin"]),neckRotateLimitMax=Config.Vector(s["neckRotateLimitMax"])};
                var bone=Require(c.part,c.name);
                return new Hair{bone=bone,head=Require(c.part,c.Reference("setting.referenceHeadBone")??"Head",true),neck=Require(c.part,c.Reference("setting.referenceNeckBone")??"Neck",true),settings=OriginalQuartzDrivers.ConvertHairToUnity(setting),authored=Local(bone)};
            }).ToArray();
            this.nodes = nodes;
            depthLayers = runs.ToArray();
            this.chains = chains;
            this.chainBatches = chainBatches;
            this.statics = statics;
            staticJobs = new OriginalSwingCollision.JobCollider[statics.Length];
            this.skirts = skirts;
            this.hairs = hairs;
            ProcessedChainLayerCount = 0;
            IsReady=true;ResetToCurrentPose();
        }
        internal void MarkAuthoredPoseEvaluated() => authoredPoseFrame = Time.frameCount;

        public void RestoreAuthoredPose(){if(!IsReady)return;foreach(var n in nodes){n.transform.localPosition=n.authored.position;n.transform.localRotation=n.authored.rotation;}foreach(var s in skirts){s.bone.localPosition=s.authored.position;s.bone.localRotation=s.authored.rotation;}foreach(var h in hairs){h.bone.localPosition=h.authored.position;h.bone.localRotation=h.authored.rotation;}}
        public void ResetToCurrentPose()
        {
            if (!IsReady || nodes == null) return;
            foreach (var node in nodes)
            {
                node.authored = Local(node.transform);
                node.state = OriginalSwingCore.Initialize(ref node.parameters, node.initial.local, node.initial.root);
                node.prewarmCache = default;
                node.hairSwingOffset = Quaternion.identity;
            }
            previousRoot = transform.position;
            previousRootRotation = transform.rotation;
            resetPending = false;
            MaxDeflection = MaxSlide = 0;
            ResetCount++;
        }
        void Drivers(){foreach(var s in skirts){s.authored=Local(s.bone);s.bone.localRotation=OriginalQuartzDrivers.CalculateSkirt(s.initialReference,s.reference.localRotation,s.settings);}foreach(var h in hairs){h.authored=Local(h.bone);var pose=OriginalQuartzDrivers.CalculateHair(h.head.localRotation,h.neck.localRotation,h.settings);h.bone.localPosition=pose.position;h.bone.localRotation=pose.rotation;}}
        void LateUpdate()
        {
            if (!IsReady || authoredPoseFrame != Time.frameCount || lastFrame == Time.frameCount ||
                (motion != null && !motion.isActiveAndEnabled)) return;
            lastFrame = Time.frameCount;
            if(!SimulationEnabled){resetPending=true;return;}Drivers();
            foreach(var n in nodes)n.authored=Local(n.transform);
            float dt=Time.unscaledDeltaTime;if(resetPending||dt>.2f||Vector3.Distance(previousRoot,transform.position)>.5f||Quaternion.Angle(previousRootRotation,transform.rotation)>60)ResetToCurrentPose();previousRoot=transform.position;previousRootRotation=transform.rotation;
            var watch=System.Diagnostics.Stopwatch.StartNew();CollisionCount=0;MaxDeflection=MaxSlide=0;
            for(int i=0;i<statics.Length;i++){var s=statics[i];var pose=RootPose(s.transform);OriginalSwingCollision.Update(ref s.collider,pose.position,s.transform.parent!=null?RootPose(s.transform.parent).position:Vector3.zero,pose.rotation);staticJobs[i]=s.collider;}
            int chainCursor=0;
            foreach(var layer in depthLayers){
                foreach(var n in layer)Advance(n);
                ProcessChains(layer[0].depth+1,ref chainCursor);
                foreach(var n in layer){
                    var c=n.child;if(c==null)continue;
                    if(c.parameters.dynamicType==OriginalSwingCore.Swing){
                        var rotation=OriginalSwingCore.SwingCandidate(n.state.selfPose,c.state.selfPose,c.parameters.boneAxis);
                        rotation=OriginalSwingCollision.LimitSwing(rotation,n.parentPose.rotation,n.useLimits,n.minimum,n.maximum,false,n.seatDynamicCorrection,n.referenceNode!=null,n.referenceNode!=null?n.referenceNode.state.selfPose.rotation:Quaternion.identity,n.referenceMin,n.referenceMax);
                        if (n.isHair)
                        {
                            // Limit the simulated rotation in the parent frame, so head motion stays immediate.
                            var offset = Quaternion.Inverse(n.parentPose.rotation) * rotation;
                            offset = Quaternion.RotateTowards(Quaternion.identity, offset, MaxHairDeflection);
                            n.hairSwingOffset = Quaternion.RotateTowards(n.hairSwingOffset, offset,
                                MaxHairAngularSpeed * dt);
                            rotation = n.parentPose.rotation * n.hairSwingOffset;
                        }
                        n.state.selfPose=OriginalSwingCore.FinishSwing(n.state.selfPose,n.defaultRotation,rotation,1);
                        c.state.selfPose=Pose.Multiply(n.state.selfPose,c.state.localPose);
                    }else c.state.selfPose=OriginalSwingCore.CalcDynamicSlide(n.state.selfPose,c.state.selfPose,c.state.localPose,c.useLimits,c.minimum,c.maximum,1);
                }
            }
            StepCount++;
            ProcessedChainLayerCount=chainCursor;
            // Original job writes Swing parent rotation OR Slide child position, never all TRS values.
            foreach(var n in nodes){var c=n.child;if(c==null)continue;
                if(!Finite(n.state.selfPose)||!Finite(c.state.selfPose)){InvalidStateCount++;continue;}
                if(c.parameters.dynamicType==OriginalSwingCore.Swing)n.transform.rotation=transform.rotation*n.state.selfPose.rotation;
                else c.transform.position=transform.TransformPoint(c.state.selfPose.position+n.correction);
            }
            foreach(var n in nodes){MaxDeflection=Mathf.Max(MaxDeflection,Quaternion.Angle(n.authored.rotation,n.transform.localRotation));MaxSlide=Mathf.Max(MaxSlide,Vector3.Distance(n.authored.position,n.transform.localPosition));}
            watch.Stop();LastSimulationMilliseconds=watch.Elapsed.TotalMilliseconds;
        }
        void Advance(Node n)
        {
            if(n.child==null)return;
            var previousParentRotation=n.state.selfPose.rotation;
            n.correction=OriginalSwingCore.RootCorrectionCancelPosition(hips.localPosition,1,1,1,n.parameters.rootWeight,n.parameters.rootWeight);
            if(n.parent!=null)n.parentPose=Pose.Multiply(n.parent.state.selfPose,n.state.localPose);
            else{n.state.selfPose=Pose.Multiply(RootPose(n.transform.parent),n.state.localPose);n.state.selfPose.position-=n.correction;n.parentPose=n.state.selfPose;}
            var c=n.child;if(c==null)return;n.defaultRotation=n.state.selfPose.rotation;
            var target=Pose.Multiply(n.state.selfPose,c.state.localPose);
            bool prewarming=n.state.prewarmCount>0;float remaining=prewarming?n.state.prewarmCount*.5f*OriginalSwingCore.NativeStepSeconds:OriginalSwingCore.NativeStepSeconds;
            if(prewarming){c.state.selfPose.position=target.position;n.state.prewarmCount=0;n.state.childSpeed=Vector3.zero;n.prewarmCache=default;}
            while(remaining>0){
                var candidate=c.state.selfPose;
                candidate.position=OriginalSwingCore.IntegrateChild(ref n.state,n.parameters,c.parameters,n.state.selfPose,candidate,target,1,Vector3.zero,previousParentRotation,remaining,prewarming);
                if(c.parameters.dynamicType==OriginalSwingCore.Swing){
                    n.state.selfPose.rotation=OriginalSwingCore.IntegrateSwingRotation(n.state.selfPose,candidate,c.parameters.boneAxis,n.defaultRotation);
                    candidate.position=OriginalSwingCore.UpdateSpringPosition(n.state.selfPose.position,candidate.position,c.parameters.boneLength);
                }
                var parentPosition=n.state.selfPose.position+n.correction;candidate.position+=n.correction;
                OriginalSwingCollision.Update(ref c.collider,candidate.position,parentPosition,n.state.selfPose.rotation);
                OriginalSwingCollision.CheckDynamicCollision(ref c.collider,staticJobs,false,parentPosition,n.state.selfPose.rotation,c.parameters.boneLength,ref candidate.position,out var collision);
                CollisionCount+=collision.hitCheckCount;candidate.position-=n.correction;c.state.selfPose=candidate;
                remaining-=OriginalSwingCore.NativeStepSeconds;
                if(prewarming&&OriginalSwingCore.CachePrewarmPosition(ref n.prewarmCache,candidate.position))break;
            }
        }
        void ProcessChains(int depth,ref int cursor)
        {
            if(cursor>=chains.Length||chains[cursor].depth!=depth)return;
            int first=cursor;while(cursor<chains.Length&&chains[cursor].depth==depth)cursor++;
            for(int i=first;i<cursor;i++)CollideChain(chains[i]);
            var batch=chainBatches[first];for(int i=0;i<batch.points.Length;i++)batch.positions[i]=batch.points[i].state.selfPose.position;
            int at=0;for(int i=first;i<cursor;i++)for(int j=0;j<chains[i].colliders.Length;j++)batch.collided[at++]=chains[i].collisions[j];
            if(OriginalSwingChain.SmoothBatch(batch.positions,batch.collided,batch.around,batch.scratch,batch.segmentCount,chains[first].smoothing,chains[first].initialLoopLength)){
                for(int i=0;i<batch.points.Length;i++)batch.points[i].state.selfPose.position=batch.positions[i];
                for(int i=first;i<cursor;i++)CollideChain(chains[i]);
            }
        }
        void CollideChain(ChainLayer layer)
        {
                for(int i=0;i<layer.colliders.Length;i++){
                    var from=layer.bones[i];var to=layer.bones[(i+1)%layer.bones.Length];
                    if(from.parent==null||to.parent==null)throw new InvalidOperationException("Active original chain requires dynamic parent bones.");
                    var fromCorrection=OriginalSwingCore.RootCorrectionCancelPosition(hips.localPosition,1,1,1,from.parameters.rootWeight,from.parameters.rootWeight);
                    var toCorrection=OriginalSwingCore.RootCorrectionCancelPosition(hips.localPosition,1,1,1,to.parameters.rootWeight,to.parameters.rootWeight);
                    var a=from.state.selfPose.position+fromCorrection;var b=to.state.selfPose.position+toCorrection;
                    var collider=layer.colliders[i];OriginalSwingCollision.Update(ref collider,a,b,from.state.selfPose.rotation);
                    OriginalSwingCollision.CheckChainCollision(ref collider,staticJobs,false,ref a,ref b,from.state.selfPose.rotation,
                        new OriginalSwingCollision.ChainEndpoint{parentPosition=from.parent.state.selfPose.position,parentRootWeight=from.parent.parameters.rootWeight,boneLength=from.parameters.boneLength},
                        new OriginalSwingCollision.ChainEndpoint{parentPosition=to.parent.state.selfPose.position,parentRootWeight=to.parent.parameters.rootWeight,boneLength=to.parameters.boneLength},
                        hips.localPosition,1,false,1,out var collision);
                    CollisionCount+=collision.hitCheckCount;layer.colliders[i]=collider;layer.collisions[i]=collision.hitCheckCount!=0;
                    from.state.selfPose.position=a-fromCorrection;to.state.selfPose.position=b-toCorrection;
                }
        }
        static bool Finite(Pose p)=>float.IsFinite(p.position.x)&&float.IsFinite(p.position.y)&&float.IsFinite(p.position.z)&&float.IsFinite(p.rotation.x)&&float.IsFinite(p.rotation.y)&&float.IsFinite(p.rotation.z)&&float.IsFinite(p.rotation.w);
        void OnEnable(){resetPending=true;}
        void OnDisable()
        {
            if (motion != null) motion.ReapplyAuthoredPose();
            else RestoreAuthoredPose();
            authoredPoseFrame = -1;
            resetPending = true;
        }
        void OnDestroy(){IsReady=false;}
    }
}
