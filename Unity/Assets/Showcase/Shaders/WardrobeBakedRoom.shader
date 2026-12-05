Shader "Campus/WardrobeBakedRoom"
{
    Properties
    {
        _BaseMap("Baked room irradiance", 2D) = "white" {}
        _RoomAlbedo("Surface albedo", 2D) = "white" {}
        _RoomNormal("Tangent normals", 2D) = "bump" {}
        _RoomDefinition("Metallic, emission, occlusion, smoothness", 2D) = "white" {}
        _RoomLightmap("Original RGBM lightmap", 2D) = "white" {}
        _RoomBaseColor("Surface tint", Color) = (1,1,1,1)
        [HDR] _RoomEmissionColor("Emission tint", Color) = (0,0,0,1)
        _RoomSurface("Metallic, smoothness, normal strength, reflection", Vector) = (1,1,1,1)
        _WardrobePlanarReceiver("Planar reflection receiver", Float) = 0
        _IrradianceScale("Baked irradiance range", Float) = 8
        _Cutoff("Alpha threshold", Range(0, 1)) = 0
        [HideInInspector] _SrcBlend("Source blend", Float) = 1
        [HideInInspector] _DstBlend("Destination blend", Float) = 0
        [HideInInspector] _ZWrite("Depth write", Float) = 1
    }
    SubShader
    {
        Tags { "RenderPipeline" = "UniversalPipeline" "RenderType" = "Opaque" }
        Pass
        {
            Name "Baked room surface"
            Tags { "LightMode" = "UniversalForwardOnly" }
            Blend [_SrcBlend] [_DstBlend]
            ZWrite [_ZWrite]
            Cull Off

            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Frag
            #pragma shader_feature_local_fragment _WARDROBE_LIGHTMAPPED
            #pragma multi_compile_fragment _ _ADDITIONAL_LIGHTS
            #pragma multi_compile _ _CLUSTER_LIGHT_LOOP
            #pragma multi_compile_fragment _ _ADDITIONAL_LIGHT_SHADOWS
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_BLENDING
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_BOX_PROJECTION
            #pragma multi_compile_fragment _ _REFLECTION_PROBE_ATLAS
            #pragma multi_compile_fragment _ _SHADOWS_SOFT _SHADOWS_SOFT_LOW _SHADOWS_SOFT_MEDIUM _SHADOWS_SOFT_HIGH
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Lighting.hlsl"
            #include "WardrobePlanarReflection.hlsl"

            TEXTURE2D(_BaseMap);
            SAMPLER(sampler_BaseMap);
            TEXTURE2D(_RoomAlbedo);
            SAMPLER(sampler_RoomAlbedo);
            TEXTURE2D(_RoomNormal);
            SAMPLER(sampler_RoomNormal);
            TEXTURE2D(_RoomDefinition);
            SAMPLER(sampler_RoomDefinition);
            TEXTURE2D(_RoomLightmap);
            SAMPLER(sampler_RoomLightmap);

            CBUFFER_START(UnityPerMaterial)
            float4 _RoomAlbedo_ST;
            float4 _RoomNormal_ST;
            float4 _RoomDefinition_ST;
            half4 _RoomBaseColor;
            half4 _RoomEmissionColor;
            half4 _RoomSurface;
            half _WardrobePlanarReceiver;
            half _IrradianceScale;
            half _Cutoff;
            CBUFFER_END

            struct Attributes
            {
                float4 positionOS : POSITION;
                float3 normalOS : NORMAL;
                float2 uv : TEXCOORD0;
                float2 sourceUV : TEXCOORD1;
            };

            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                float3 positionWS : TEXCOORD0;
                float2 uv : TEXCOORD1;
                float2 sourceUV : TEXCOORD2;
                float3 normalWS : TEXCOORD3;
            };

            Varyings Vert(Attributes input)
            {
                Varyings output;
                VertexPositionInputs positions = GetVertexPositionInputs(input.positionOS.xyz);
                output.positionCS = positions.positionCS;
                output.positionWS = positions.positionWS;
                output.uv = input.uv;
                output.sourceUV = input.sourceUV;
                output.normalWS = TransformObjectToWorldNormal(input.normalOS);
                return output;
            }

            half3 SampleRoomNormal(Varyings input, half3 normal)
            {
                float2 uv = TRANSFORM_TEX(input.sourceUV, _RoomNormal);
                float3 derivativeX = ddx(input.positionWS);
                float3 derivativeY = ddy(input.positionWS);
                float2 uvX = ddx(uv);
                float2 uvY = ddy(uv);
                float3 tx = cross(derivativeY, normal);
                float3 ty = cross(normal, derivativeX);
                float3 tangent = tx * uvX.x + ty * uvY.x;
                float3 bitangent = tx * uvX.y + ty * uvY.y;
                float normalization = rsqrt(max(1e-12, max(dot(tangent, tangent), dot(bitangent, bitangent))));
                half3 bump = SAMPLE_TEXTURE2D(_RoomNormal, sampler_RoomNormal, uv).xyz * 2.0h - 1.0h;
                half3 offset = (tangent * bump.x + bitangent * bump.y) * normalization * _RoomSurface.z;
                return normalize(offset + normal * max(bump.z, .01h));
            }

            half4 Frag(Varyings input) : SV_Target
            {
                half4 pigment = SAMPLE_TEXTURE2D(_RoomAlbedo, sampler_RoomAlbedo, TRANSFORM_TEX(input.sourceUV, _RoomAlbedo)) * _RoomBaseColor;
                half opacity = pigment.a;
                clip(opacity - _Cutoff);
                half4 definition = SAMPLE_TEXTURE2D(_RoomDefinition, sampler_RoomDefinition, TRANSFORM_TEX(input.sourceUV, _RoomDefinition));
                half metallic = saturate(definition.r * _RoomSurface.x);
                half smoothness = saturate(definition.a * _RoomSurface.y);
                half3 normal = SampleRoomNormal(input, normalize(input.normalWS));
                half3 view = GetWorldSpaceNormalizeViewDir(input.positionWS);
                half3 reflection = reflect(-view, normal);
                float2 screenUv = GetNormalizedScreenSpaceUV(input.positionCS);
                #if defined(_WARDROBE_LIGHTMAPPED)
                half4 rgbm = SAMPLE_TEXTURE2D(_RoomLightmap, sampler_RoomLightmap, input.uv);
                half3 diffuse = pigment.rgb * rgbm.rgb * (34.493242h * pow(rgbm.a, 2.2h));
                #else
                half3 diffuse = SAMPLE_TEXTURE2D(_BaseMap, sampler_BaseMap, input.uv).rgb * _IrradianceScale;
                #endif
                half3 emission = _RoomEmissionColor.rgb * definition.g;
                BRDFData brdf;
                half brdfAlpha = 1.0h;
                InitializeBRDFData(pigment.rgb, metallic, 0, smoothness, brdfAlpha, brdf);
                half fresnel = Pow4(1.0h - saturate(dot(normal, view)));
                half3 specular = _RoomSurface.w * GlossyEnvironmentReflection(reflection, input.positionWS,
                    brdf.perceptualRoughness, definition.b, screenUv) * EnvironmentBRDFSpecular(brdf, fresnel);
                half shadow = 1.0h;
                #if defined(_ADDITIONAL_LIGHT_SHADOWS)
                InputData inputData = (InputData)0;
                inputData.positionWS = input.positionWS;
                inputData.normalizedScreenSpaceUV = screenUv;
                uint count = GetAdditionalLightsCount();
                LIGHT_LOOP_BEGIN(count)
                    Light light = GetAdditionalLight(lightIndex, input.positionWS, half4(1, 1, 1, 1));
                    half shadowWeight = saturate(light.distanceAttenuation * 400.0h) * 0.35h;
                    shadow = min(shadow, lerp(1.0h, light.shadowAttenuation, shadowWeight));
                LIGHT_LOOP_END
                #endif
                half3 color = (diffuse + specular) * shadow + emission;
                return half4(ApplyWardrobePlanarReflection(color, input.positionWS, _WardrobePlanarReceiver), opacity);
            }
            ENDHLSL
        }
    }
}
