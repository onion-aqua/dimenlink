Shader "Campus/Showcase/Sliding Cheek Sweat"
{
    Properties
    {
        _BaseMap("Sweat Texture", 2D) = "white" {}
        _BaseColor("Color", Color) = (1, 1, 1, 1)
    }

    SubShader
    {
        Tags { "RenderPipeline" = "UniversalPipeline" "RenderType" = "Transparent" "Queue" = "Transparent" }

        Pass
        {
            Blend SrcAlpha OneMinusSrcAlpha
            Cull Off
            ZWrite Off

            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Frag
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"

            TEXTURE2D(_BaseMap);
            SAMPLER(sampler_BaseMap);

            CBUFFER_START(UnityPerMaterial)
                float4 _BaseMap_ST;
                half4 _BaseColor;
            CBUFFER_END

            struct Attributes
            {
                float3 positionOS : POSITION;
                half4 color : COLOR;
                float4 uvAndCenter : TEXCOORD0;
            };

            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                half4 color : COLOR;
                float2 uv : TEXCOORD0;
            };

            Varyings Vert(Attributes input)
            {
                Varyings output;
                output.positionCS = TransformObjectToHClip(input.positionOS);
                output.color = input.color * _BaseColor;
                // Particle UV0 and Custom1.xy share TEXCOORD0.
                output.uv = (input.uvAndCenter.xy - input.uvAndCenter.zw) * _BaseMap_ST.xy + 0.5;
                return output;
            }

            half4 Frag(Varyings input) : SV_Target
            {
                half4 color = SAMPLE_TEXTURE2D(_BaseMap, sampler_BaseMap, saturate(input.uv)) * input.color;
                float2 inside = step(0, input.uv) * step(input.uv, 1);
                color.a *= inside.x * inside.y;
                return color;
            }
            ENDHLSL
        }
    }
}
