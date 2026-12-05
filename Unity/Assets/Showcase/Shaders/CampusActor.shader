Shader "Campus/ShowcaseActor"
{
    Properties
    {
        [MainTexture] _BaseMap("Original BaseMap", 2D) = "white" {}
        _ShadeMap("Original ShadeMap (alpha = skin mode)", 2D) = "white" {}
        _DefMap("Original DefMap (linear packed data)", 2D) = "gray" {}
        _RampMap("Original RampMap", 2D) = "white" {}
        _RampAddMap("Original RampAddMap", 2D) = "black" {}
        _HighlightMap("Original HighlightMap", 2D) = "white" {}
        [HideInInspector] _WardrobeReflectionMap("Dressing room actor reflection", Cube) = "" {}
        [HideInInspector] _WardrobeEyeReflectionMap("Dressing room eye reflection", Cube) = "" {}
        [HideInInspector] _WardrobeReflectionColor("Dressing room actor reflection multiplier", Vector) = (0,0,0,0)
        [HideInInspector] _WardrobeEyeReflectionColor("Dressing room eye reflection multiplier", Vector) = (0,0,0,0)
        [HideInInspector] _FaceDecalAtlas("Face decal atlas", 2D) = "white" {}
        [HideInInspector] _FaceDecalCount("Active face decals", Float) = 0
        [MainColor] _BaseColor("Original BaseColor", Color) = (1,1,1,1)
        _MultiplyColor("Original MultiplyColor", Vector) = (1,1,1,1)
        _RampAddColor("Original RampAddColor", Vector) = (1,1,1,1)
        _DefValue("Fallback DefValue", Vector) = (.5,0,0,0)
        _SpecularThreshold("Original hair threshold", Vector) = (.15,0,0,0)
        _FadeParam("Original hair fade", Vector) = (.75,2,.4,4)
        _HeadRightWS("Head right in world", Vector) = (1,0,0,0)
        _HeadDirection("Head forward in world", Vector) = (0,0,1,0)
        _HeadUpDirection("Head up in world", Vector) = (0,1,0,0)
        _ShaderType("Original ShaderType", Float) = 0
        _SkinSaturation("Original skin saturation", Float) = 1
        _UseShadeMap("ShadeMap present", Float) = 1
        _UseDefMap("DefMap present", Float) = 1
        _UseRampMap("RampMap present", Float) = 1
        _UseRampAdd("RampAdd variant enabled", Float) = 0
        _UseHighlight("HighlightMap present", Float) = 0
        _HairFade("Enable original angular hair fade", Float) = 0
        _MatCapLightColor("Profile main light", Vector) = (.8666667,.7561498,.682353,1)
        _ShadeMultiplyColor("Profile shade multiplier", Vector) = (.735849,.565771,.675978,1)
        _ShadeAdditiveColor("Profile shade addition", Vector) = (0,0,0,0)
        _MatCapMainLight("Profile MatCap direction / world flag", Vector) = (-.620885,.258819,.739942,0)
        _MatCapParam("Profile offset / unused / shade ratio", Vector) = (.3,0,1,0)
        _MatCapRimLight("Profile rim direction / exponent", Vector) = (.330366,.258819,.907673,32)
        _MatCapRimColor("Profile rim RGB / painted ratio", Vector) = (1.4395,.63065,.36176,.5)
        _EyeHighlightColor("Profile eye highlight", Vector) = (.981132,.671591,.467426,1)
        _GlobalLightParameter("Profile SH intensity", Vector) = (0,0,0,0)
        [Toggle] _AlphaClip("Source alpha-test variant", Float) = 0
        _Cutoff("Compiled source clip threshold", Float) = .33
        [Enum(UnityEngine.Rendering.CullMode)] _Cull("Source culling", Float) = 2
        [Enum(UnityEngine.Rendering.BlendMode)] _SrcBlend("Source blend", Float) = 1
        [Enum(UnityEngine.Rendering.BlendMode)] _DstBlend("Destination blend", Float) = 0
        [Toggle] _ZWrite("Depth write", Float) = 1
    }
    SubShader
    {
        Tags { "RenderPipeline"="UniversalPipeline" "RenderType"="Opaque" "Queue"="Geometry" }
        HLSLINCLUDE
        #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
        #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Lighting.hlsl"
        TEXTURE2D(_BaseMap); SAMPLER(sampler_BaseMap);
        TEXTURE2D(_ShadeMap); SAMPLER(sampler_ShadeMap);
        TEXTURE2D(_DefMap); SAMPLER(sampler_DefMap);
        TEXTURE2D(_RampMap); SAMPLER(sampler_RampMap);
        TEXTURE2D(_RampAddMap); SAMPLER(sampler_RampAddMap);
        TEXTURE2D(_HighlightMap); SAMPLER(sampler_HighlightMap);
        TEXTURECUBE(_WardrobeReflectionMap); SAMPLER(sampler_WardrobeReflectionMap);
        TEXTURECUBE(_WardrobeEyeReflectionMap); SAMPLER(sampler_WardrobeEyeReflectionMap);
        TEXTURE2D(_FaceDecalAtlas); SAMPLER(sampler_FaceDecalAtlas);
        CBUFFER_START(UnityPerMaterial)
        float4 _BaseMap_ST, _ShadeMap_ST, _DefMap_ST, _HighlightMap_ST;
        float4 _BaseColor, _MultiplyColor, _RampAddColor, _DefValue, _SpecularThreshold;
        float4 _FadeParam, _HeadRightWS, _HeadDirection, _HeadUpDirection;
        float4 _MatCapLightColor, _ShadeMultiplyColor, _ShadeAdditiveColor;
        float4 _MatCapMainLight, _MatCapParam, _MatCapRimLight, _MatCapRimColor;
        float4 _EyeHighlightColor, _GlobalLightParameter;
        float4 _WardrobeReflectionColor, _WardrobeEyeReflectionColor;
        float _ShaderType, _SkinSaturation, _UseShadeMap, _UseDefMap, _UseRampMap;
        float _UseRampAdd, _UseHighlight, _HairFade;
        float _AlphaClip, _Cutoff, _Cull, _SrcBlend, _DstBlend, _ZWrite;
        float _FaceDecalCount;
        float4x4 _FaceDecalHead, _FaceDecalProjectors[8];
        float4 _FaceDecalUV[8];
        float _FaceDecalStrength[8];
        CBUFFER_END
        struct Attributes
        {
            float4 positionOS : POSITION;
            float3 normalOS : NORMAL;
            float2 uv : TEXCOORD0;
            float4 color : COLOR;
            UNITY_VERTEX_INPUT_INSTANCE_ID
        };
        struct Varyings
        {
            float4 positionCS : SV_POSITION;
            float3 positionWS : TEXCOORD0;
            float3 normalWS : TEXCOORD1;
            float2 uv : TEXCOORD2;
            float2 vertexParameters : TEXCOORD3;
            UNITY_VERTEX_INPUT_INSTANCE_ID
            UNITY_VERTEX_OUTPUT_STEREO
        };
        Varyings ActorVertex(Attributes input)
        {
            Varyings output = (Varyings)0;
            UNITY_SETUP_INSTANCE_ID(input);
            UNITY_TRANSFER_INSTANCE_ID(input, output);
            UNITY_INITIALIZE_VERTEX_OUTPUT_STEREO(output);
            output.positionWS = TransformObjectToWorld(input.positionOS.xyz);
            output.positionCS = TransformWorldToHClip(output.positionWS);
            output.normalWS = TransformObjectToWorldNormal(input.normalOS);
            output.uv = input.uv * _BaseMap_ST.xy + _BaseMap_ST.zw;
            // Original UNorm8 COLOR is packed data, never gamma-correct it.
            uint packedAlpha = (uint)round(saturate(input.color.a) * 255.0);
            output.vertexParameters = float2(packedAlpha >> 4, packedAlpha & 15) / 15.0;
            return output;
        }
        float3 MatCapNormal(float3 normalWS, float3 viewDirectionWS, float3 cameraUp)
        {
            // Direct Unity source basis; the Blender conversion uses a different handedness.
            float3 right = cross(viewDirectionWS, cameraUp);
            float3 up = cross(right, viewDirectionWS);
            return float3(dot(normalWS, right), dot(normalWS, up), dot(normalWS, viewDirectionWS));
        }
        float Luma(float3 rgb) { return dot(rgb, float3(.2126729,.7151522,.072175)); }
        float3 FaceDecalMultiplier(float3 positionWS)
        {
            float4 head = mul(_FaceDecalHead, float4(positionWS, 1));
            float3 multiplier = 1;
            [loop] for (int slot = 0; slot < (int)_FaceDecalCount; slot++)
            {
                float3 p = mul(_FaceDecalProjectors[slot], head).xyz;
                if (any(abs(p) > .5)) continue;
                float4 scaleBias = _FaceDecalUV[slot];
                float2 uv = (p.xy + .5) * scaleBias.xy + scaleBias.zw;
                float4 mark = SAMPLE_TEXTURE2D_LOD(_FaceDecalAtlas, sampler_FaceDecalAtlas, uv, 0);
                multiplier *= lerp(1, mark.rgb, mark.a * _FaceDecalStrength[slot]);
            }
            return multiplier;
        }
        float4 ActorFragment(Varyings input, FRONT_FACE_TYPE frontFace : FRONT_FACE_SEMANTIC) : SV_Target
        {
            UNITY_SETUP_INSTANCE_ID(input);
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 baseSample = SAMPLE_TEXTURE2D(_BaseMap, sampler_BaseMap, input.uv);
            if (_AlphaClip > .5) clip(baseSample.a - _Cutoff);
            float3 N = normalize(input.normalWS);
            if (_Cull < .5) N *= IS_FRONT_VFACE(frontFace, 1.0, -1.0);
            float3 V = SafeNormalize(GetWorldSpaceViewDir(input.positionWS));
            float3 cameraUp = mul((float3x3)UNITY_MATRIX_I_V, float3(0,1,0));
            float3 Nm = MatCapNormal(N, V, cameraUp);
            float NdotL = dot(_MatCapMainLight.w > .5 ? N : Nm, _MatCapMainLight.xyz);
            bool isEye = abs(_ShaderType - 4) < .1;
            bool isEyeHighlight = abs(_ShaderType - 5) < .1;
            #if defined(_CAMPUS_BYSTANDER_DIFFUSE)
                if (!isEye && !isEyeHighlight)
                {
                    float lit = smoothstep(-.45, .65, NdotL);
                    float3 shade = lerp(lerp(1.0.xxx, _ShadeMultiplyColor.rgb, .55), 1.0.xxx, lit);
                    return float4(baseSample.rgb * _BaseColor.rgb * _MatCapLightColor.rgb * shade, 1);
                }
            #endif
            float4 D = _DefValue;
            if (_UseDefMap > .5) D = SAMPLE_TEXTURE2D(_DefMap, sampler_DefMap, input.uv);
            float4 S = float4(baseSample.rgb, 0);
            if (_UseShadeMap > .5) S = SAMPLE_TEXTURE2D(_ShadeMap, sampler_ShadeMap, input.uv);
            float u = saturate(.5 * NdotL + D.r - .5 * _MatCapParam.x);
            bool isFace = abs(_ShaderType - 9) < .1;
            bool isHair = abs(_ShaderType - 8) < .1;
            if (isFace)
            {
                float3 headRight = SafeNormalize(_HeadRightWS.xyz);
                float3 reflectedN = N - 2 * dot(N, headRight) * headRight;
                float reflectedDot = dot(_MatCapMainLight.w > .5 ? reflectedN : MatCapNormal(reflectedN,V,cameraUp), _MatCapMainLight.xyz);
                float reflectedU = saturate(.5 * reflectedDot + D.r - .5 * _MatCapParam.x);
                u = lerp(u, max(u, reflectedU), D.b);
            }
            float3 baseColor = baseSample.rgb;
            float specularMask = saturate(D.a);
            if (isHair)
            {
                bool reservedUV = input.uv.x > .75 && input.uv.y > .75;
                if (_UseHighlight > .5)
                {
                    float3 H = SafeNormalize(_MatCapMainLight.xyz + float3(0,0,1));
                    float spec = pow(saturate(dot(Nm,H)),4);
                    float low = _SpecularThreshold.x - _SpecularThreshold.y;
                    float high = _SpecularThreshold.x + _SpecularThreshold.y;
                    spec = high - low < 1e-6 ? step(low,spec) : smoothstep(low,high,spec);
                    spec *= specularMask * (reservedUV ? 0 : 1);
                    float3 highlight = SAMPLE_TEXTURE2D(_HighlightMap,sampler_HighlightMap,input.uv).rgb;
                    baseColor = lerp(baseColor,highlight,spec);
                }
                specularMask *= reservedUV ? 1 : 0;
            }
            if (_UseRampAdd > .5)
            {
                float addU = saturate(2 * D.r - 1 + dot(N,V));
                float4 A = SAMPLE_TEXTURE2D(_RampAddMap,sampler_RampAddMap,float2(addU,input.vertexParameters.y));
                float3 addition = A.rgb * _RampAddColor.rgb * (1-A.a);
                baseColor += addition;
                S.rgb += addition;
            }
            float4 ramp = float4(1,1,1,0);
            if (_UseRampMap > .5) ramp = SAMPLE_TEXTURE2D(_RampMap,sampler_RampMap,float2(u,0));
            float3 ordinary = lerp(baseColor,S.rgb * _ShadeMultiplyColor.rgb,ramp.a * _MatCapParam.z);
            float3 skinMultiplier = lerp(float3(1,1,1),ramp.rgb * lerp(float3(1,1,1),_ShadeMultiplyColor.rgb,ramp.a),_MatCapParam.z);
            float3 painted = lerp(ordinary,baseColor * skinMultiplier,S.a);
            painted = lerp(Luma(painted).xxx,painted,lerp(1,_SkinSaturation,S.a)) * _BaseColor.rgb;
            if (isEyeHighlight) painted *= _EyeHighlightColor.rgb;
            float metal = isFace ? 0 : saturate(D.b);
            float smoothness = saturate(D.g);
            float roughness = max((1-smoothness)*(1-smoothness),.0078125);
            float roughness2 = roughness * roughness;
            float diffuseScale = isEye ? .96 : .96 * (1-metal);
            float3 F0 = isEye ? painted : lerp(float3(.04,.04,.04),painted,metal);
            float grazing = isEye ? saturate(smoothness+.04) : saturate(smoothness+1-diffuseScale);
            float3 F = lerp(F0,grazing.xxx,pow(1-saturate(Nm.z),4)) / (roughness2+1);
            float3 halfDirection = SafeNormalize(_MatCapMainLight.xyz + float3(0,0,1));
            float NdotH = saturate(dot(Nm,halfDirection));
            float LdotH = saturate(dot(_MatCapMainLight.xyz,halfDirection));
            float denominator = NdotH*NdotH*(roughness2-1)+1.00001;
            float directSpec = roughness2 / max(1e-6, max(LdotH*LdotH,.1)*denominator*denominator*(roughness*4+2));
            directSpec = clamp(directSpec*saturate(NdotL)-.00006103515625,0,1000);
            float3 reflectedLight = 0;
            if (specularMask > 0)
            {
                float3 reflectionDirection = reflect(-V, N);
                float lod = 6 * roughness * (1.7 - .7 * roughness);
                if (isEye && any(_WardrobeEyeReflectionColor.rgb > 0))
                    reflectedLight = SAMPLE_TEXTURECUBE_LOD(_WardrobeEyeReflectionMap, sampler_WardrobeEyeReflectionMap,
                        reflectionDirection, lod).rgb * _WardrobeEyeReflectionColor.rgb;
                else if (any(_WardrobeReflectionColor.rgb > 0))
                    reflectedLight = SAMPLE_TEXTURECUBE_LOD(_WardrobeReflectionMap, sampler_WardrobeReflectionMap,
                        reflectionDirection, lod).rgb * _WardrobeReflectionColor.rgb;
            }
            float3 color = (painted * diffuseScale + F * (directSpec + reflectedLight) * specularMask) * _MatCapLightColor.rgb;
            color += max(0,SampleSH(N)) * _GlobalLightParameter.x * painted * diffuseScale;
            float3 normalVS = mul((float3x3)UNITY_MATRIX_V,N);
            float rim = pow(saturate(1-dot(normalVS,_MatCapRimLight.xyz)),_MatCapRimLight.w);
            rim *= min(2*D.r,1) * input.vertexParameters.x;
            color += lerp(float3(1,1,1),painted,_MatCapRimColor.a) * _MatCapRimColor.rgb * rim;
            color += _ShadeAdditiveColor.rgb * ramp.a;
            if (isFace && _FaceDecalCount > 0) color *= FaceDecalMultiplier(input.positionWS);
            color *= _MultiplyColor.rgb;
            float alpha = baseSample.a * _BaseColor.a * _MultiplyColor.a;
            if (isHair)
            {
                alpha = _MultiplyColor.a;
                if (_HairFade > .5)
                {
                    float fadeX = saturate((_FadeParam.x-dot(_HeadDirection.xyz,V))*_FadeParam.y);
                    float fadeY = saturate((abs(dot(_HeadUpDirection.xyz,V))-_FadeParam.z)*_FadeParam.w);
                    alpha *= 1-baseSample.a*(1-max(fadeX,fadeY));
                }
            }
            if (_DstBlend < .5 || _AlphaClip > .5) alpha = 1;
            // Premultiplied eye / translucent source variants; additive highlights retain black=zero.
            if (_SrcBlend > .5 && _SrcBlend < 1.5 && _DstBlend > 9.5) color *= alpha;
            return float4(clamp(color,0,100),alpha);
        }
        float4 DepthFragment(Varyings input) : SV_Target
        {
            if (_AlphaClip > .5) clip(SAMPLE_TEXTURE2D(_BaseMap,sampler_BaseMap,input.uv).a-_Cutoff);
            return 0;
        }
        ENDHLSL
        Pass
        {
            Name "CampusForward"
            Tags { "LightMode"="UniversalForwardOnly" }
            Cull [_Cull]
            ZWrite [_ZWrite]
            Blend [_SrcBlend] [_DstBlend]
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex ActorVertex
            #pragma fragment ActorFragment
            #pragma multi_compile_instancing
            #pragma shader_feature_local_fragment _ _CAMPUS_BYSTANDER_DIFFUSE
            ENDHLSL
        }
        Pass
        {
            Name "DepthOnly"
            Tags { "LightMode"="DepthOnly" }
            Cull [_Cull]
            ZWrite On
            ColorMask 0
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex ActorVertex
            #pragma fragment DepthFragment
            #pragma multi_compile_instancing
            ENDHLSL
        }
        Pass
        {
            Name "ShadowCaster"
            Tags { "LightMode"="ShadowCaster" }
            Cull [_Cull]
            ZWrite On
            ZTest LEqual
            ColorMask 0
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex ShadowVertex
            #pragma fragment DepthFragment
            #pragma multi_compile_instancing
            #pragma multi_compile_vertex _ _CASTING_PUNCTUAL_LIGHT_SHADOW
            float3 _LightDirection;
            float3 _LightPosition;
            Varyings ShadowVertex(Attributes input)
            {
                Varyings output = ActorVertex(input);
                float3 direction = _LightDirection;
                #if defined(_CASTING_PUNCTUAL_LIGHT_SHADOW)
                direction = normalize(_LightPosition-output.positionWS);
                #endif
                output.positionCS = TransformWorldToHClip(ApplyShadowBias(output.positionWS,output.normalWS,direction));
                #if UNITY_REVERSED_Z
                output.positionCS.z = min(output.positionCS.z,output.positionCS.w*UNITY_NEAR_CLIP_VALUE);
                #else
                output.positionCS.z = max(output.positionCS.z,output.positionCS.w*UNITY_NEAR_CLIP_VALUE);
                #endif
                return output;
            }
            ENDHLSL
        }
    }
    Fallback Off
}
