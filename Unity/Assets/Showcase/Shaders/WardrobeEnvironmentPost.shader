Shader "Hidden/Campus/WardrobeEnvironmentPost"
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

        TEXTURE2D_X(_WardrobeOriginalColor);
        TEXTURE2D_X_FLOAT(_WardrobeFogDepth);
        float4 _WardrobePostParams;
        float4 _WardrobeFogColor;
        float4 _CampusSphereFogBounds;
        float4 _CampusSphereFogSettings;
        float4 _CampusSphereFogColor;

        float4 SampleColor(float2 uv)
        {
            return SAMPLE_TEXTURE2D_X_LOD(_BlitTexture, sampler_LinearClamp, uv, 0);
        }

        float4 Prefilter(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float2 uv = input.texcoord;
            float2 corner = _BlitTexture_TexelSize.xy;
            return (SampleColor(uv + corner) + SampleColor(uv - corner) +
                    SampleColor(uv + corner * float2(-1, 1)) +
                    SampleColor(uv + corner * float2(1, -1))) * .25;
        }

        float4 Diffuse(float2 uv, float2 direction)
        {
            const float weights[5] = { 1, .9, .75, .5, .25 };
            float2 stride = direction * _BlitTexture_TexelSize.xy * _WardrobePostParams.x;
            float4 sum = min(SampleColor(uv), 1);
            UNITY_UNROLL for (int tap = 1; tap <= 4; tap++)
            {
                float2 offset = stride * tap;
                sum += weights[tap] * (min(SampleColor(uv - offset), 1) + min(SampleColor(uv + offset), 1));
            }
            return sum / 5.8;
        }

        float4 Horizontal(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            return Diffuse(input.texcoord, float2(1, 0));
        }

        float4 BloomPrefilter(Varyings input) : SV_Target
        {
            float4 color = min(Prefilter(input), 65504.0);
            float brightness = max(color.r, max(color.g, color.b));
            return color * (max(0.0, brightness - _WardrobePostParams.x) / max(brightness, 0.0001));
        }

        float3 BloomLow(float2 uv)
        {
            float2 offset = .5 * _WardrobePostParams.x * _BlitTexture_TexelSize.xy;
            return .25 * (SampleColor(uv + offset).rgb + SampleColor(uv - offset).rgb +
                          SampleColor(uv + float2(offset.x, -offset.y)).rgb +
                          SampleColor(uv + float2(-offset.x, offset.y)).rgb);
        }

        float4 BloomUpsample(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 high = SAMPLE_TEXTURE2D_X_LOD(_WardrobeOriginalColor, sampler_LinearClamp, input.texcoord, 0);
            return float4(high.rgb + BloomLow(input.texcoord), high.a);
        }

        float4 BloomComposite(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 original = SAMPLE_TEXTURE2D_X_LOD(_WardrobeOriginalColor, sampler_LinearClamp, input.texcoord, 0);
            return float4(original.rgb + BloomLow(input.texcoord) * _WardrobePostParams.yzw, original.a);
        }

        float4 Vertical(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            return Diffuse(input.texcoord, float2(0, 1));
        }

        float4 Composite(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 original = SAMPLE_TEXTURE2D_X_LOD(_WardrobeOriginalColor, sampler_LinearClamp, input.texcoord, 0);
            float3 color = min(max(original.rgb, SampleColor(input.texcoord).rgb), 1);
            float threshold = _WardrobePostParams.x;
            float3 inv = 1 - color;
            float3 curve = lerp(color * color / threshold, 1 - inv * inv / (1 - threshold), step(threshold, color));
            float3 diffuse = lerp(color, curve, _WardrobePostParams.y);
            float blend = _WardrobePostParams.z;
            return float4((original.rgb + diffuse * blend) / (1 + blend), original.a);
        }

        float4 Tonemap(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 original = SampleColor(input.texcoord);
            float3 x = max(original.rgb, 0);
            float m = clamp(_WardrobePostParams.x, 0.0001, 0.9999);
            float a = max(_WardrobePostParams.y, 0.0001);
            float c = _WardrobePostParams.z;
            float l = _WardrobePostParams.w;
            float headroom = max((1 - m) * (1 - l), 0.0001);
            float shoulderStart = m + (1 - m) * l / a;
            float3 shoulder = 1 - headroom * exp(-a / headroom * max(x - shoulderStart, 0));
            float3 toe = m * pow(abs(x / m), c);
            float3 linearSegment = m + a * (x - m);
            float3 toeWeight = 1 - smoothstep(0, m, x);
            float3 shoulderWeight = step(shoulderStart, x);
            float3 color = toe * toeWeight + linearSegment * (1 - toeWeight - shoulderWeight) + shoulder * shoulderWeight;
            return float4(saturate(color), original.a);
        }

        float4 SceneFog(Varyings input) : SV_Target
        {
            UNITY_SETUP_STEREO_EYE_INDEX_POST_VERTEX(input);
            float4 original = SampleColor(input.texcoord);
            float rawDepth = SAMPLE_TEXTURE2D_X_LOD(_WardrobeFogDepth, sampler_PointClamp, input.texcoord, 0).r;
            #if UNITY_REVERSED_Z
            bool sky = rawDepth <= 0.0;
            float deviceDepth = rawDepth;
            #else
            bool sky = rawDepth >= 1.0;
            float deviceDepth = lerp(UNITY_NEAR_CLIP_VALUE, 1.0, rawDepth);
            #endif

            float eyeDepth = IsPerspectiveProjection() ? LinearEyeDepth(rawDepth, _ZBufferParams)
                : LinearDepthToEyeDepth(rawDepth);
            float depthAmount = (!sky || _WardrobePostParams.z >= .5)
                ? 1.0 - exp(-_WardrobePostParams.x * eyeDepth) : 0.0;
            float3 fogColor = depthAmount * _WardrobeFogColor.rgb;
            float opacity = min(depthAmount, _WardrobePostParams.y);

            float radius = _CampusSphereFogBounds.w;
            if (radius > 0.0 && _CampusSphereFogSettings.x > 0.0)
            {
                float3 endpoint = ComputeWorldSpacePosition(input.texcoord, deviceDepth, UNITY_MATRIX_I_VP);
                float3 ray = endpoint - GetCameraPositionWS();
                float rayLength = length(ray);
                float3 offset = (GetCameraPositionWS() - _CampusSphereFogBounds.xyz) / radius;
                float along = dot(ray / max(rayLength, 0.0001), offset);
                float discriminant = 1.0 - dot(offset, offset) + along * along;
                if (discriminant > 0.0)
                {
                    float halfChord = sqrt(discriminant);
                    float entry = max(-halfChord, along);
                    float exitPoint = min(halfChord, along + rayLength / radius);
                    // Integral of the source sphere's parabolic density along the visible chord.
                    float average = discriminant - (entry * entry + entry * exitPoint + exitPoint * exitPoint) / 3.0;
                    float sphereAmount = exitPoint > entry
                        ? 0.75 * (exitPoint - entry) * average * _CampusSphereFogSettings.x : 0.0;
                    fogColor += sphereAmount * _CampusSphereFogColor.rgb;
                    opacity += min(sphereAmount, _CampusSphereFogSettings.y);
                }
            }
            original.rgb = lerp(original.rgb, fogColor, saturate(opacity));
            return original;
        }
        ENDHLSL

        Pass
        {
            Name "Diffusion Prefilter"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Prefilter
            ENDHLSL
        }
        Pass
        {
            Name "Diffusion Horizontal"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Horizontal
            ENDHLSL
        }
        Pass
        {
            Name "Diffusion Vertical"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Vertical
            ENDHLSL
        }
        Pass
        {
            Name "Diffusion Composite"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Composite
            ENDHLSL
        }
        Pass
        {
            Name "GT Tonemapping"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment Tonemap
            ENDHLSL
        }
        Pass
        {
            Name "Scene Fog"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment SceneFog
            ENDHLSL
        }
        Pass
        {
            Name "Bloom Prefilter"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment BloomPrefilter
            ENDHLSL
        }
        Pass
        {
            Name "Bloom Upsample"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment BloomUpsample
            ENDHLSL
        }
        Pass
        {
            Name "Bloom Composite"
            HLSLPROGRAM
            #pragma vertex Vert
            #pragma fragment BloomComposite
            ENDHLSL
        }
    }
}
