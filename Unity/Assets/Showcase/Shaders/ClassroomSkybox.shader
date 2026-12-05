Shader "Campus/ClassroomSkybox"
{
    Properties
    {
        [NoScaleOffset] _MainTex("HDR panorama", 2D) = "black" {}
        _Tint("Tint", Color) = (1, 1, 1, 1)
        _Exposure("Exposure", Range(0,8)) = 1
        _Rotation("Rotation", Float) = 0
    }

    SubShader
    {
        Tags { "Queue" = "Background" "RenderType" = "Background" "PreviewType" = "Skybox" "RenderPipeline" = "UniversalPipeline" }
        Cull Off
        ZWrite Off

        Pass
        {
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Frag
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"

            TEXTURE2D(_MainTex);
            SAMPLER(sampler_MainTex);

            CBUFFER_START(UnityPerMaterial)
            half4 _Tint;
            float _Exposure;
            float _Rotation;
            CBUFFER_END

            struct Attributes
            {
                float4 positionOS : POSITION;
                UNITY_VERTEX_INPUT_INSTANCE_ID
            };

            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                float3 direction : TEXCOORD0;
                UNITY_VERTEX_OUTPUT_STEREO
            };

            Varyings Vert(Attributes input)
            {
                UNITY_SETUP_INSTANCE_ID(input);
                Varyings output;
                UNITY_INITIALIZE_VERTEX_OUTPUT_STEREO(output);
                float sine, cosine;
                sincos(radians(_Rotation), sine, cosine);
                float3 position = input.positionOS.xyz;
                position.xz = mul(float2x2(cosine, -sine, sine, cosine), position.xz);
                output.positionCS = TransformObjectToHClip(position);
                output.direction = input.positionOS.xyz;
                return output;
            }

            half4 Frag(Varyings input) : SV_Target
            {
                UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
                float3 direction = normalize(input.direction);
                float2 angles = float2(atan2(direction.z, direction.x), acos(clamp(direction.y, -1.0, 1.0)));
                float2 uv = float2(0.5, 1.0) - angles * float2(0.5 / PI, 1.0 / PI);
                half4 packed = SAMPLE_TEXTURE2D(_MainTex, sampler_MainTex, uv);
                // The source panorama stores its HDR multiplier in the ETC2 alpha channel.
                float3 radiance = packed.rgb * (34.493242 * PositivePow(packed.a, 2.2));
                radiance *= _Tint.rgb * _Exposure;

                return half4(radiance, 1);
            }
            ENDHLSL
        }
    }
}
