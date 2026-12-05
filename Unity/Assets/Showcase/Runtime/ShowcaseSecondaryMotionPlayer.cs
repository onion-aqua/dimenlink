using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;
using NVector3=System.Numerics.Vector3;

namespace Campus.Showcase
{
    /// <summary>Bounded secondary motion using recovered ActorSwing data. This solver is an explicit adaptation.</summary>
    [DefaultExecutionOrder(100)]
    public sealed class ShowcaseSecondaryMotionPlayer : MonoBehaviour
    {
        public bool IsReady {get;private set;}
        public bool SimulationEnabled {get;set;}=true;
        public int ActiveBoneCount=>nodes?.Length??0;
        public int CollisionCount {get;private set;}
        public int ResetCount {get;private set;}
        public int InvalidStateCount {get;private set;}
        public int StepCount {get;private set;}
        public float MaxDeflection {get;private set;}
        public float MaxPenetration {get;private set;}
        public double LastSimulationMilliseconds {get;private set;}
        public bool IsSleeping {get;private set;}
        const float Step=1f/120;
        ShowcaseSecondaryMotionProfile profile;ShowcaseReactionPlayer motion;
        Node[] nodes;Obstacle[] obstacles;Tie[] ties;Garment[] garments;
        float accumulator;Vector3 lastRootPosition;Quaternion lastRootRotation;bool wasEnabled=true;
        int lastFrame=-1;

        sealed class Node
        {
            public Transform bone;public ShowcaseSecondaryMotionProfile.Bone settings;
            public Quaternion authored,delta=Quaternion.identity,previousBase;
            public Vector3 position,velocity,anchor,previousPosition,angularOffset,angularVelocity;
            public Vector3 lastAuthoredTip;public Quaternion lastAuthoredRotation;
            public float length,frequency,damping,radius;
            public int[] contacts;public float[] tolerance;
            public bool rotary;
        }
        sealed class Obstacle
        {
            public Transform bone,end;public ShowcaseSecondaryMotionProfile.Collider settings;
            public Vector3 a,b;public float radiusA,radiusB;
        }
        sealed class Tie {public Node a,b;public float restLength,radius;}
        sealed class Garment
        {
            public Transform bone,reference;public ShowcaseSecondaryMotionProfile.Driver settings;
            public Quaternion authored,referenceRest;public Vector3 axisInBone,radialInParent;
        }
        static NVector3 N(Vector3 v)=>new NVector3(v.x,v.y,v.z);
        static Vector3 U(NVector3 v)=>new Vector3(v.X,v.Y,v.Z);
        static int Depth(Transform t){int result=0;while(t.parent!=null){result++;t=t.parent;}return result;}
        static float Scale(Transform t){var s=t.lossyScale;return Mathf.Max(Mathf.Abs(s.x),Mathf.Abs(s.y),Mathf.Abs(s.z));}
        static float Signed(float angle)=>Mathf.DeltaAngle(0,angle);

        public void Initialize(ShowcaseSecondaryMotionProfile settings,ShowcaseReactionPlayer owner)
        {
            if(settings==null||owner==null||!owner.IsReady)return;
            profile=settings;motion=owner;
            var map=GetComponentsInChildren<Transform>(true).ToDictionary(t=>t.name);
            var list=new List<Node>();
            foreach(var source in profile.bones)
            {
                if(!map.TryGetValue(source.name,out var bone))throw new InvalidOperationException("Secondary motion bone missing: "+source.name);
                bool rotary=source.sourceDynamicType==1;
                if(!rotary&&source.tip.sqrMagnitude<1e-10f)continue;
                float mass=Mathf.Max(.15f,source.mass+.3f);
                list.Add(new Node{bone=bone,settings=source,rotary=rotary,
                    frequency=Mathf.Clamp((2.3f+Mathf.Clamp01(source.spring)*2.8f+Mathf.Sqrt(Mathf.Max(0,source.stiffness))*3)/Mathf.Sqrt(mass),2,12),
                    damping=Mathf.Lerp(.3f,.95f,Mathf.Clamp01(source.damping)),radius=Mathf.Max(0,source.pointRadius)*Scale(bone)});
            }
            nodes=list.OrderBy(n=>Depth(n.bone)).ThenBy(n=>n.bone.name,StringComparer.Ordinal).ToArray();
            garments=(profile.garmentDrivers??Array.Empty<ShowcaseSecondaryMotionProfile.Driver>()).Select(d=>{
                var bone=map[d.boneName];var reference=map[d.referenceBoneName];
                var child=nodes.FirstOrDefault(n=>n.bone.parent==bone&&n.settings.tip.sqrMagnitude>1e-10f);
                if(child==null)throw new InvalidOperationException("Garment driver has no source skirt direction: "+d.boneName);
                var axis=bone.InverseTransformDirection(child.bone.TransformDirection(child.settings.tip.normalized));
                var radial=Vector3.ProjectOnPlane(bone.position-reference.parent.position,transform.up);
                return new Garment{bone=bone,reference=reference,settings=d,authored=bone.localRotation,
                    referenceRest=Quaternion.Inverse(bone.parent.rotation)*reference.rotation,axisInBone=axis,
                    radialInParent=bone.parent.InverseTransformDirection(radial).normalized};
            }).ToArray();
            obstacles=profile.colliders.Select(c=>{
                if(!map.TryGetValue(c.boneName,out var bone))throw new InvalidOperationException("Secondary collider bone missing: "+c.boneName);
                Transform end=null;if(!string.IsNullOrEmpty(c.endBoneName))map.TryGetValue(c.endBoneName,out end);
                return new Obstacle{bone=bone,end=end,settings=c};}).ToArray();
            foreach(var node in nodes){node.contacts=Enumerable.Range(0,obstacles.Length).Where(i=>(node.settings.collisionMask&obstacles[i].settings.mask)!=0).ToArray();node.tolerance=new float[node.contacts.Length];}
            // Source layer names are joint positions. A segment's child identifies its simulated endpoint.
            var endpoints=nodes.Where(n=>!n.rotary&&!string.IsNullOrEmpty(n.settings.childName)).ToDictionary(n=>n.settings.childName);
            ties=profile.links.Where(l=>endpoints.ContainsKey(l.a)&&endpoints.ContainsKey(l.b)).Select(l=>new Tie{a=endpoints[l.a],b=endpoints[l.b],radius=l.radius}).ToArray();
            IsReady=nodes.Length>0;ResetToCurrentPose();UpdateObstacles();
            // Preserve the authored fitted silhouette where source collision primitives overlap it at rest.
            foreach(var node in nodes)for(int i=0;i<node.contacts.Length;i++){
                var c=obstacles[node.contacts[i]];node.tolerance[i]=ShowcaseSpringMath.CapsulePenetration(N(node.position),N(c.a),N(c.b),c.radiusA,c.radiusB,node.radius)+.0005f;
            }
            foreach(var tie in ties)tie.restLength=Vector3.Distance(tie.a.position,tie.b.position);
        }

        public void RestoreAuthoredPose()
        {
            if(!IsReady)return;
            // Animator may skip writing constant curves: explicitly remove last frame's simulation first.
            foreach(var n in nodes)if(n.bone!=null)n.bone.localRotation=n.authored;
            foreach(var g in garments)if(g.bone!=null)g.bone.localRotation=g.authored;
        }
        public void ResetToCurrentPose()
        {
            if(!IsReady)return;
            foreach(var n in nodes){n.authored=n.bone.localRotation;n.delta=Quaternion.identity;n.position=n.bone.TransformPoint(n.settings.tip);n.velocity=Vector3.zero;n.anchor=n.bone.position;n.previousBase=n.bone.rotation;n.angularOffset=n.angularVelocity=Vector3.zero;n.length=Vector3.Distance(n.anchor,n.position);n.lastAuthoredTip=n.position;n.lastAuthoredRotation=n.bone.rotation;}
            accumulator=0;lastRootPosition=transform.position;lastRootRotation=transform.rotation;MaxDeflection=MaxPenetration=0;IsSleeping=false;ResetCount++;
        }
        void UpdateObstacles()
        {
            foreach(var c in obstacles){
                float scale=Scale(c.bone);c.radiusA=Mathf.Max(0,c.settings.radiusA)*scale;c.radiusB=Mathf.Max(0,c.settings.radiusB)*scale;
                var center=c.bone.TransformPoint(c.settings.center);
                if(c.settings.sourceType==1){var axis=c.settings.axis==0?Vector3.right:c.settings.axis==1?Vector3.up:Vector3.forward;var half=c.bone.TransformVector(axis)*Mathf.Max(0,c.settings.length)*.5f;c.a=center-half;c.b=center+half;}
                else if(c.settings.sourceType==2&&c.end!=null){c.a=center;c.b=c.end.position+c.bone.TransformVector(c.settings.center);}
                else {c.a=c.b=center;c.radiusB=c.radiusA;}
            }
        }
        void ApplyGarmentPose()
        {
            foreach(var g in garments){
                g.authored=g.bone.localRotation;
                var reference=Quaternion.Inverse(g.bone.parent.rotation)*g.reference.rotation;
                var change=reference*Quaternion.Inverse(g.referenceRest);
                var restDirection=g.authored*g.axisInBone;
                bool outward=Vector3.Dot(change*restDirection-restDirection,g.radialInParent)>0;
                var localChange=Quaternion.Inverse(g.authored)*change*g.authored;
                var angles=localChange.eulerAngles;angles=new Vector3(Signed(angles.x),Signed(angles.y),Signed(angles.z));
                angles=Vector3.Scale(angles,outward?g.settings.outer:g.settings.inner);
                angles=new Vector3(Mathf.Clamp(angles.x,g.settings.minAngles.x,g.settings.maxAngles.x),Mathf.Clamp(angles.y,g.settings.minAngles.y,g.settings.maxAngles.y),Mathf.Clamp(angles.z,g.settings.minAngles.z,g.settings.maxAngles.z));
                g.bone.localRotation=g.authored*Quaternion.Euler(angles);
            }
        }
        void LateUpdate()
        {
            if(!IsReady||!motion.IsReady||!motion.isActiveAndEnabled||motion.PoseEvaluatedFrame!=Time.frameCount||lastFrame==Time.frameCount)return;
            lastFrame=Time.frameCount;
            ApplyGarmentPose();
            if(!SimulationEnabled||!profile.simulationEnabled){if(wasEnabled)ResetToCurrentPose();wasEnabled=false;return;}
            if(!wasEnabled){ResetToCurrentPose();wasEnabled=true;}
            var watch=System.Diagnostics.Stopwatch.StartNew();
            float elapsed=Time.unscaledDeltaTime;
            if(!ShowcaseSpringMath.Finite(elapsed)||elapsed>.2f||Vector3.Distance(transform.position,lastRootPosition)>.5f||Quaternion.Angle(transform.rotation,lastRootRotation)>60){ResetToCurrentPose();return;}
            lastRootPosition=transform.position;lastRootRotation=transform.rotation;
            bool poseMoving=false,still=true;
            foreach(var n in nodes){
                n.authored=n.bone.localRotation;var point=n.bone.TransformPoint(n.settings.tip);var rotation=n.bone.rotation;
                poseMoving|=(point-n.lastAuthoredTip).sqrMagnitude>1e-10f||Quaternion.Angle(rotation,n.lastAuthoredRotation)>.03f;
                still&=n.velocity.sqrMagnitude<.000025f&&n.angularVelocity.sqrMagnitude<.01f;
                n.lastAuthoredTip=point;n.lastAuthoredRotation=rotation;
            }
            if(!poseMoving&&still&&MaxDeflection<.05f){
                foreach(var n in nodes){n.delta=Quaternion.identity;n.position=n.lastAuthoredTip;n.velocity=Vector3.zero;n.anchor=n.bone.position;n.previousBase=n.bone.rotation;n.angularOffset=n.angularVelocity=Vector3.zero;}
                accumulator=0;MaxDeflection=MaxPenetration=0;CollisionCount=0;IsSleeping=true;watch.Stop();LastSimulationMilliseconds=watch.Elapsed.TotalMilliseconds;return;
            }
            IsSleeping=false;
            foreach(var tie in ties)tie.restLength=Vector3.Distance(tie.a.bone.TransformPoint(tie.a.settings.tip),tie.b.bone.TransformPoint(tie.b.settings.tip));
            UpdateObstacles();accumulator=Mathf.Min(accumulator+Mathf.Max(0,elapsed),8*Step);CollisionCount=0;MaxDeflection=MaxPenetration=0;
            int steps=Mathf.FloorToInt(accumulator/Step);accumulator-=steps*Step;
            for(int s=0;s<steps;s++){
                foreach(var n in nodes)n.bone.localRotation=n.authored;
                foreach(var n in nodes){n.previousPosition=n.position;if(n.rotary)AdvanceRotation(n);else AdvancePoint(n);}
                // Nearby strips keep the source garment's connectivity instead of opening independent wedges.
                for(int pass=0;pass<1;pass++){
                    foreach(var tie in ties){var d=tie.b.position-tie.a.position;float length=d.magnitude,maximum=tie.restLength*1.06f+tie.radius*.1f;if(length>maximum&&length>1e-6f){var correction=d*((length-maximum)/length*.5f);tie.a.position+=correction;tie.b.position-=correction;}}
                    foreach(var n in nodes)if(!n.rotary)ConstrainPoint(n);
                }
                foreach(var n in nodes)if(!n.rotary){
                    var axis=n.position-n.bone.position;if(axis.sqrMagnitude>1e-10f){axis.Normalize();n.velocity-=axis*Vector3.Dot(n.velocity,axis);}
                    n.velocity=Vector3.ClampMagnitude(n.velocity,2);n.anchor=n.bone.position;n.previousBase=n.bone.parent.rotation*n.authored;
                }
                StepCount++;
            }
            // Even frames shorter than one solver step must reapply the last offset after Animator's fresh pose.
            foreach(var n in nodes){n.bone.localRotation=n.authored*n.delta;MaxDeflection=Mathf.Max(MaxDeflection,Quaternion.Angle(Quaternion.identity,n.delta));}
            // Report the final rendered pose, not a transient intermediate constraint violation.
            MaxPenetration=0;
            foreach(var n in nodes)if(!n.rotary)for(int i=0;i<n.contacts.Length;i++){
                var c=obstacles[n.contacts[i]];var point=n.bone.TransformPoint(n.settings.tip);
                MaxPenetration=Mathf.Max(MaxPenetration,ShowcaseSpringMath.CapsulePenetration(N(point),N(c.a),N(c.b),Mathf.Max(0,c.radiusA+n.radius-n.tolerance[i]),Mathf.Max(0,c.radiusB+n.radius-n.tolerance[i]),0));
            }
            watch.Stop();LastSimulationMilliseconds=watch.Elapsed.TotalMilliseconds;
        }
        void AdvancePoint(Node n)
        {
            float inertia=Mathf.Clamp01(profile.inertia);
            var transport=n.bone.rotation*Quaternion.Inverse(n.previousBase);
            var followed=n.bone.position+transport*(n.position-n.anchor);
            n.position=Vector3.Lerp(n.position,followed,1-inertia);n.velocity=Vector3.Lerp(n.velocity,transport*n.velocity,1-inertia);
            var target=n.bone.TransformPoint(n.settings.tip);n.length=Vector3.Distance(n.bone.position,target);
            var position=N(n.position);var velocity=N(n.velocity);
            ShowcaseSpringMath.Integrate(ref position,ref velocity,N(target),Step,n.frequency*Mathf.Clamp(profile.responseScale,.25f,3),n.damping);
            n.position=U(position);n.velocity=U(velocity);ConstrainPoint(n);
        }
        void AdvanceRotation(Node n)
        {
            // Zero-length source sleeve joints use rotation inertia, without inventing a lever length.
            var basis=n.bone.rotation;var difference=Quaternion.Inverse(n.previousBase)*basis;
            difference.ToAngleAxis(out float angle,out var axis);if(angle>180)angle-=360;
            if(ShowcaseSpringMath.Finite(N(axis))&&Mathf.Abs(angle)<90)n.angularOffset-=axis*(angle*Mathf.Clamp01(profile.inertia));
            else n.angularOffset=n.angularVelocity=Vector3.zero;
            var offset=N(n.angularOffset);var velocity=N(n.angularVelocity);
            ShowcaseSpringMath.Integrate(ref offset,ref velocity,NVector3.Zero,Step,n.frequency*Mathf.Clamp(profile.responseScale,.25f,3),n.damping);
            n.angularOffset=ClampAngles(n,U(offset));n.angularVelocity=U(velocity);n.delta=BoundDelta(n.angularOffset);n.bone.localRotation=n.authored*n.delta;n.previousBase=basis;n.position=n.bone.position;
        }
        Quaternion BoundDelta(Vector3 angles)
        {
            float cap=Mathf.Clamp(profile.maxAngle,0,60);if(cap<=0)return Quaternion.identity;
            var rotation=Quaternion.Euler(angles).normalized;
            if(Quaternion.Angle(Quaternion.identity,rotation)>cap){rotation.ToAngleAxis(out float angle,out var axis);rotation=Quaternion.AngleAxis(cap*(angle>180?-1:1),axis);}
            return rotation.normalized;
        }
        Vector3 ClampAngles(Node n,Vector3 angles)
        {
            float cap=Mathf.Clamp(profile.maxAngle,0,60);angles=new Vector3(Signed(angles.x),Signed(angles.y),Signed(angles.z));
            var minimum=Vector3.one*-cap;var maximum=Vector3.one*cap;
            if(n.settings.useLimits){minimum=Vector3.Max(minimum,n.settings.minAngles);maximum=Vector3.Min(maximum,n.settings.maxAngles);}
            return new Vector3(Mathf.Clamp(angles.x,Mathf.Min(0,minimum.x),Mathf.Max(0,maximum.x)),Mathf.Clamp(angles.y,Mathf.Min(0,minimum.y),Mathf.Max(0,maximum.y)),Mathf.Clamp(angles.z,Mathf.Min(0,minimum.z),Mathf.Max(0,maximum.z)));
        }
        void ConstrainPoint(Node n)
        {
            n.bone.localRotation=n.authored;var pivot=n.bone.position;var baseRotation=n.bone.rotation;var rest=n.bone.TransformVector(n.settings.tip);
            if(rest.sqrMagnitude<1e-10f)return;
            if(!ShowcaseSpringMath.Finite(N(n.position))){n.position=pivot+rest;n.velocity=Vector3.zero;InvalidStateCount++;}
            for(int pass=0;pass<2;pass++){
                for(int i=0;i<n.contacts.Length;i++){
                    var c=obstacles[n.contacts[i]];float a=Mathf.Max(0,c.radiusA+n.radius-n.tolerance[i]),b=Mathf.Max(0,c.radiusB+n.radius-n.tolerance[i]);
                    var before=n.position;n.position=U(ShowcaseSpringMath.ProjectCapsule(N(before),N(c.a),N(c.b),a,b,0,N(rest)));
                    if((before-n.position).sqrMagnitude>1e-12f){CollisionCount++;n.velocity*=.7f;}
                }
                n.position=U(ShowcaseSpringMath.ProjectLength(N(n.position),N(pivot),n.length,N(rest)));
                var desired=Quaternion.FromToRotation(rest,n.position-pivot)*baseRotation;
                var delta=Quaternion.Inverse(baseRotation)*desired;
                n.delta=BoundDelta(ClampAngles(n,delta.eulerAngles));n.bone.localRotation=n.authored*n.delta;
                n.position=n.bone.TransformPoint(n.settings.tip);
            }
            for(int i=0;i<n.contacts.Length;i++){
                var c=obstacles[n.contacts[i]];float depth=ShowcaseSpringMath.CapsulePenetration(N(n.position),N(c.a),N(c.b),Mathf.Max(0,c.radiusA+n.radius-n.tolerance[i]),Mathf.Max(0,c.radiusB+n.radius-n.tolerance[i]),0);
                MaxPenetration=Mathf.Max(MaxPenetration,depth);
            }
        }
        void OnEnable(){wasEnabled=false;}
        void OnDisable(){if(motion!=null)motion.ReapplyAuthoredPose();wasEnabled=false;}
        void OnDestroy(){IsReady=false;nodes=null;obstacles=null;ties=null;garments=null;}
    }
}
