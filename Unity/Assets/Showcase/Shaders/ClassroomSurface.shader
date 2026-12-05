Shader "Campus/ClassroomSurface"
{
    Properties
    {
        _BaseMap("Surface texture", 2D) = "white" {}
        _OpacityMap("Opacity texture", 2D) = "white" {}
        _CampusAlbedo("Reflective surface color", 2D) = "white" {}
        _CampusNormal("Surface normals", 2D) = "bump" {}
        [HideInInspector] _CampusWind("Wind direction and power", Vector) = (0,0,0,0)
        [HideInInspector] _CampusWindWave("Wind waves", Vector) = (0,0,0,0)
        [HideInInspector] _CampusWindGust("Wind gusts", Vector) = (0,0,0,0)
        _CampusDefinition("Metallic, emission, occlusion and smoothness", 2D) = "white" {}
        _CampusWaterSubNormal("Secondary water normals", 2D) = "bump" {}
        _CampusAlbedoTint("Reflective surface tint", Color) = (1,1,1,1)
        _CampusMaterial("Metallic, smoothness, normal strength and reflection", Vector) = (1,1,1,1)
        _CampusOcclusionStrength("Specular occlusion strength", Range(0,1)) = 1
        _CampusWaterMainFlow("Primary water tiling and speed", Vector) = (1,1,0,0)
        _CampusWaterSubFlow("Secondary water tiling and speed", Vector) = (1,1,0,0)
        _CampusWaterSubStrength("Secondary water normal strength", Float) = 0
        [HideInInspector] _CampusWaterSurfaceSRGB("Water surface texture uses sRGB", Float) = 0
        [HDR] _BaseColor("Surface scale and opacity", Color) = (1,1,1,1)
        [HideInInspector] _CampusBakedAtlas("Baked lighting atlas", Float) = 0
        [HideInInspector] _CampusLocalLightmap("Local lightmap multiplier", Vector) = (1,1,1,1)
        _Cutoff("Alpha threshold", Range(0,1)) = 0
        [HideInInspector] _WardrobePlanarReceiver("Planar reflection receiver", Float) = 0
        [HideInInspector] _SrcBlend("Source blend", Float) = 1
        [HideInInspector] _DstBlend("Destination blend", Float) = 0
        [HideInInspector] _ZWrite("Depth write", Float) = 1
        [HideInInspector] _Cull("Cull", Float) = 2
    }

    SubShader
    {
        Tags { "RenderPipeline" = "UniversalPipeline" "RenderType" = "Opaque" }

        HLSLINCLUDE
        #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"

        TEXTURE2D(_OpacityMap);
        SAMPLER(sampler_OpacityMap);

        CBUFFER_START(UnityPerMaterial)
        float4 _CampusAlbedo_ST;
        float4 _CampusNormal_ST;
        float4 _CampusDefinition_ST;
        float4 _CampusWaterSubNormal_ST;
        float4 _CampusWaterMainFlow;
        float4 _CampusWaterSubFlow;
        float4 _CampusWind;
        float4 _CampusWindWave;
        float4 _CampusWindGust;
        half4 _CampusAlbedoTint;
        half4 _CampusMaterial;
        half4 _BaseColor;
        half4 _CampusLocalLightmap;
        half _CampusOcclusionStrength;
        half _CampusWaterSubStrength;
        half _CampusWaterSurfaceSRGB;
        half _Cutoff;
        half _WardrobePlanarReceiver;
        CBUFFER_END

        half SurfaceOpacity(float2 uv)
        {
            half opacity = SAMPLE_TEXTURE2D(_OpacityMap, sampler_OpacityMap, uv).a * _BaseColor.a;
            clip(opacity - _Cutoff);
            return opacity;
        }

        float3 WindPosition(float3 position, float weight)
        {
            #if defined(_CAMPUS_VEGETATION_WIND)
            float2 direction = _CampusWind.xy;
            float phase = dot(position.xz, direction) * _CampusWindWave.z + _CampusWindWave.w;
            float wave = sin(TWO_PI * (_Time.y * _CampusWindWave.x - phase));
            float gust = sin(TWO_PI * (_Time.y * _CampusWindGust.y - phase * 0.63));
            float displacement = _CampusWind.z + _CampusWind.w * _CampusWindWave.y * wave + _CampusWindGust.x * gust;
            position.xz += direction * (displacement * weight);
            #endif
            return position;
        }
        ENDHLSL

        Pass
        {
            Name "Classroom baked surface"
            Tags { "LightMode" = "UniversalForwardOnly" }
            Blend [_SrcBlend] [_DstBlend]
            ZWrite [_ZWrite]
            Cull [_Cull]

            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex Vert
            #pragma fragment Frag
            #pragma shader_feature_local _ _CAMPUS_SURFACE_REFLECTION _CAMPUS_WATER_REFLECTION
            #pragma shader_feature_local_vertex _CAMPUS_VEGETATION_WIND
            #pragma multi_compile _ _MAIN_LIGHT_SHADOWS _MAIN_LIGHT_SHADOWS_CASCADE
            #pragma multi_compile_fragment _ _SHADOWS_SOFT _SHADOWS_SOFT_LOW _SHADOWS_SOFT_MEDIUM _SHADOWS_SOFT_HIGH
            #pragma multi_compile _ _CLUSTER_LIGHT_LOOP
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_BLENDING
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_BOX_PROJECTION
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_ATLAS
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Lighting.hlsl"
            #include "WardrobePlanarReflection.hlsl"

            TEXTURE2D(_BaseMap);
            SAMPLER(sampler_BaseMap);
            TEXTURE2D(_CampusAlbedo);
            SAMPLER(sampler_CampusAlbedo);
            TEXTURE2D(_CampusNormal);
            SAMPLER(sampler_CampusNormal);
            TEXTURE2D(_CampusDefinition);
            SAMPLER(sampler_CampusDefinition);
            TEXTURE2D(_CampusWaterSubNormal);
            SAMPLER(sampler_CampusWaterSubNormal);

            #if defined(_CAMPUS_SURFACE_REFLECTION) || defined(_CAMPUS_WATER_REFLECTION)
            #define CAMPUS_REFLECTIVE_SURFACE 1
            #endif

            struct Attributes
            {
                float4 positionOS : POSITION;
                float2 bakedUv : TEXCOORD0;
                float2 opacityUv : TEXCOORD1;
                float windWeight : TEXCOORD2;
                #if defined(CAMPUS_REFLECTIVE_SURFACE)
                float3 normalOS : NORMAL;
                #endif
            };

            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                float2 bakedUv : TEXCOORD0;
                float2 opacityUv : TEXCOORD1;
                float3 positionWS : TEXCOORD2;
                #if defined(CAMPUS_REFLECTIVE_SURFACE)
                float3 normalWS : TEXCOORD3;
                #endif
            };

            Varyings Vert(Attributes input)
            {
                Varyings output;
                VertexPositionInputs position = GetVertexPositionInputs(WindPosition(input.positionOS.xyz, input.windWeight));
                output.positionCS = position.positionCS;
                output.positionWS = position.positionWS;
                output.bakedUv = input.bakedUv;
                output.opacityUv = input.opacityUv;
                #if defined(CAMPUS_REFLECTIVE_SURFACE)
                output.normalWS = TransformObjectToWorldNormal(input.normalOS);
                #endif
                return output;
            }

            #if defined(CAMPUS_REFLECTIVE_SURFACE)
            half3 SurfaceNormal(float3 positionWS, half3 normal, float2 uv, half3 bump)
            {
                float3 positionX = ddx(positionWS);
                float3 positionY = ddy(positionWS);
                float2 uvX = ddx(uv);
                float2 uvY = ddy(uv);
                float3 basisX = cross(positionY, normal);
                float3 basisY = cross(normal, positionX);
                float3 tangent = basisX * uvX.x + basisY * uvY.x;
                float3 bitangent = basisX * uvX.y + basisY * uvY.y;
                float normalization = rsqrt(max(1e-12, max(dot(tangent, tangent), dot(bitangent, bitangent))));
                return normalize((tangent * bump.x + bitangent * bump.y) * normalization + normal * max(bump.z, .01h));
            }

            half3 ApplySurfaceReflection(half3 baked, Varyings input, half faceSign)
            {
                float2 sourceUv = input.opacityUv;
                half3 view = GetWorldSpaceNormalizeViewDir(input.positionWS);
                half3 geometricNormal = normalize(input.normalWS) * faceSign;
                float2 screenUv = GetNormalizedScreenSpaceUV(input.positionCS);
                #if defined(_CAMPUS_WATER_REFLECTION)
                float2 mainFlow = sourceUv * _CampusWaterMainFlow.xy + _Time.y * _CampusWaterMainFlow.zw;
                float2 mainUv = TRANSFORM_TEX(mainFlow, _CampusNormal);
                half2 encodedNormal = SAMPLE_TEXTURE2D(_CampusNormal, sampler_CampusNormal, mainUv).rg;
                #if !defined(UNITY_COLORSPACE_GAMMA)
                if (_CampusWaterSurfaceSRGB > .5h) encodedNormal = LinearToSRGB(encodedNormal);
                #endif
                half2 slopes = (encodedNormal * 2.0h - 1.0h) * _CampusMaterial.z;
                if (_CampusWaterSubStrength > 0.0h)
                {
                    float2 subFlow = sourceUv * _CampusWaterSubFlow.xy + _Time.y * _CampusWaterSubFlow.zw;
                    float2 subUv = TRANSFORM_TEX(subFlow, _CampusWaterSubNormal);
                    half2 subSlopes = SAMPLE_TEXTURE2D(_CampusWaterSubNormal, sampler_CampusWaterSubNormal, subUv).rg * 2.0h - 1.0h;
                    slopes += subSlopes * _CampusWaterSubStrength;
                }
                half3 bump = half3(slopes, sqrt(max(1.0h - dot(slopes, slopes), .01h)));
                half3 normal = SurfaceNormal(input.positionWS, geometricNormal, mainUv, bump);
                half grazing = 1.0h - saturate(dot(normal, view));
                half fresnel = .0204h + .9796h * Pow4(grazing) * grazing;
                half3 reflected = GlossyEnvironmentReflection(reflect(-view, normal), input.positionWS,
                    1.0h - saturate(_CampusMaterial.y), 1.0h, screenUv);
                return lerp(baked, reflected, saturate(fresnel * _CampusMaterial.w));
                #else
                float2 normalUv = TRANSFORM_TEX(sourceUv, _CampusNormal);
                half3 bump = SAMPLE_TEXTURE2D(_CampusNormal, sampler_CampusNormal, normalUv).rgb * 2.0h - 1.0h;
                bump.xy *= _CampusMaterial.z;
                half3 normal = SurfaceNormal(input.positionWS, geometricNormal, normalUv, bump);
                half3 pigment = SAMPLE_TEXTURE2D(_CampusAlbedo, sampler_CampusAlbedo,
                    TRANSFORM_TEX(sourceUv, _CampusAlbedo)).rgb * _CampusAlbedoTint.rgb;
                half4 definition = SAMPLE_TEXTURE2D(_CampusDefinition, sampler_CampusDefinition,
                    TRANSFORM_TEX(sourceUv, _CampusDefinition));
                half metallic = saturate(definition.r * _CampusMaterial.x);
                half smoothness = saturate(definition.a * _CampusMaterial.y);
                half occlusion = lerp(1.0h, definition.b, _CampusOcclusionStrength);
                BRDFData brdf;
                half alpha = 1.0h;
                InitializeBRDFData(pigment, metallic, 0, smoothness, alpha, brdf);
                half fresnel = Pow4(1.0h - saturate(dot(normal, view)));
                half3 reflected = GlossyEnvironmentReflection(reflect(-view, normal), input.positionWS,
                    brdf.perceptualRoughness, occlusion, screenUv);
                return baked + reflected * EnvironmentBRDFSpecular(brdf, fresnel) * _CampusMaterial.w;
                #endif
            }
            #endif

            half4 Frag(Varyings input, FRONT_FACE_TYPE facing : FRONT_FACE_SEMANTIC) : SV_Target
            {
                half opacity = SurfaceOpacity(input.opacityUv);
                half3 baked = SAMPLE_TEXTURE2D(_BaseMap, sampler_BaseMap, input.bakedUv).rgb * _BaseColor.rgb * _CampusLocalLightmap.rgb;
                #if defined(MAIN_LIGHT_CALCULATE_SHADOWS)
                float4 shadowCoord = TransformWorldToShadowCoord(input.positionWS);
                half attenuation = GetMainLight(shadowCoord, input.positionWS, half4(1, 1, 1, 1)).shadowAttenuation;
                baked *= lerp(_SubtractiveShadowColor.rgb, half3(1, 1, 1), attenuation);
                #endif
                #if defined(CAMPUS_REFLECTIVE_SURFACE)
                baked = ApplySurfaceReflection(baked, input, IS_FRONT_VFACE(facing, 1.0h, -1.0h));
                #endif
                return half4(ApplyWardrobePlanarReflection(baked, input.positionWS, _WardrobePlanarReceiver), opacity);
            }
            ENDHLSL
        }

        Pass
        {
            Name "DepthOnly"
            Tags { "LightMode" = "DepthOnly" }
            ZWrite On
            ColorMask R
            Cull [_Cull]

            HLSLPROGRAM
            #pragma vertex DepthVert
            #pragma fragment DepthFrag
            #pragma shader_feature_local_vertex _CAMPUS_VEGETATION_WIND

            struct DepthAttributes
            {
                float3 positionOS : POSITION;
                float2 opacityUv : TEXCOORD1;
                float windWeight : TEXCOORD2;
            };

            struct DepthVaryings
            {
                float4 positionCS : SV_POSITION;
                float2 opacityUv : TEXCOORD0;
            };

            DepthVaryings DepthVert(DepthAttributes input)
            {
                DepthVaryings output;
                output.positionCS = TransformObjectToHClip(WindPosition(input.positionOS, input.windWeight));
                output.opacityUv = input.opacityUv;
                return output;
            }

            float DepthFrag(DepthVaryings input) : SV_Target
            {
                SurfaceOpacity(input.opacityUv);
                return input.positionCS.z;
            }
            ENDHLSL
        }
    }
}
