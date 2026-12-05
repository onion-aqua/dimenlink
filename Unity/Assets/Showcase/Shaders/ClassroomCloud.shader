Shader "Campus/ClassroomCloud"
{
    Properties
    {
        [NoScaleOffset] _CloudMap("Cloud atlas", 2D) = "black" {}
        [HDR] _CloudColor("Cloud emission", Color) = (1,1,1,1)
        _CloudMotion("Rotation per second and height offset", Vector) = (0,0,0,0)
    }

    SubShader
    {
        Tags { "Queue" = "Transparent-150" "RenderType" = "Transparent" "RenderPipeline" = "UniversalPipeline" }
        Cull Off
        ZWrite Off
        ZTest LEqual
        Blend One OneMinusSrcAlpha, Zero One

        Pass
        {
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Frag
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"

            TEXTURE2D(_CloudMap);
            SAMPLER(sampler_CloudMap);
            CBUFFER_START(UnityPerMaterial)
            half4 _CloudColor;
            float4 _CloudMotion;
            CBUFFER_END

            struct Attributes
            {
                float3 positionOS : POSITION;
                float2 uv : TEXCOORD0;
            };

            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                float2 uv : TEXCOORD0;
            };

            Varyings Vert(Attributes input)
            {
                float sine, cosine;
                sincos(radians(_Time.y * _CloudMotion.x), sine, cosine);
                float3 position = input.positionOS;
                position.xz = mul(float2x2(cosine, sine, -sine, cosine), position.xz);
                position.y += _CloudMotion.y;
                Varyings output;
                output.positionCS = TransformObjectToHClip(position);
                // Project at sky depth so opaque scenery occludes clouds at any far clip distance.
                output.positionCS.z = output.positionCS.w * UNITY_RAW_FAR_CLIP_VALUE;
                output.uv = input.uv;
                return output;
            }

            half4 Frag(Varyings input) : SV_Target
            {
                half4 cloud = SAMPLE_TEXTURE2D(_CloudMap, sampler_CloudMap, input.uv);
                return half4(cloud.rgb * _CloudColor.rgb * cloud.a, cloud.a);
            }
            ENDHLSL
        }
    }
}
