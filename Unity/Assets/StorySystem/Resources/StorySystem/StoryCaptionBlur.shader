Shader "Hidden/Campus/StoryCaptionBlur"
{
    SubShader
    {
        Tags { "RenderPipeline" = "UniversalPipeline" }
        ZWrite Off
        ZTest Always
        Cull Off

        HLSLINCLUDE
        #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
        #include "Packages/com.unity.render-pipelines.core/Runtime/Utilities/Blit.hlsl"

        float _StoryCaptionBlurScale;

        half3 ReadBackdrop(float2 uv)
        {
            return SAMPLE_TEXTURE2D_X_LOD(_BlitTexture, sampler_LinearClamp, uv, 0).rgb;
        }

        half4 Blur(float2 uv, float2 direction)
        {
            float2 stride = _BlitTexture_TexelSize.xy * direction * (1.55 * _StoryCaptionBlurScale);
            half3 color = ReadBackdrop(uv) * .227027;
            color += (ReadBackdrop(uv + stride * 1.384615) + ReadBackdrop(uv - stride * 1.384615)) * .316216;
            color += (ReadBackdrop(uv + stride * 3.230769) + ReadBackdrop(uv - stride * 3.230769)) * .070270;
            return half4(color, .5);
        }

        half4 BlurHorizontal(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            return Blur(input.texcoord, float2(1, 0));
        }

        half4 BlurVertical(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            return Blur(input.texcoord, float2(0, 1));
        }
        ENDHLSL

        Pass
        {
            Name "Horizontal"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment BlurHorizontal
            ENDHLSL
        }
        Pass
        {
            Name "Vertical"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment BlurVertical
            ENDHLSL
        }
    }
}
