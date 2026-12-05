Shader "Campus/ShowcaseOutline"
{
    Properties
    {
        _MatCapLightColor("Source light color", Vector) = (.8666667,.7561498,.682353,1)
        _MultiplyOutlineColor("Source outline multiplier", Vector) = (1,1,1,1)
        _MultiplyColor("Source multiply alpha", Vector) = (1,1,1,1)
        _OutlineParam("Calibrated near/far/distance/scale", Vector) = (.1,.2,1,1)
        _OutlineDepthBias("Apply original packed clip depth bias", Float) = 1
        _EnableOutline("Source pass enabled", Float) = 1
    }
    SubShader
    {
        Tags { "RenderPipeline"="UniversalPipeline" "RenderType"="Opaque" "Queue"="Geometry+1" }
        Pass
        {
            Name "SourceVertexOutline"
            Tags { "LightMode"="UniversalForwardOnly" }
            Cull Front
            ZWrite On
            ZTest LEqual
            Blend One Zero
            HLSLPROGRAM
            #pragma target 3.5
            #pragma vertex OutlineVertex
            #pragma fragment OutlineFragment
            #pragma multi_compile_instancing
            #include "Packages/com.unity.render-pipelines.universal/ShaderLibrary/Core.hlsl"
            CBUFFER_START(UnityPerMaterial)
            float4 _MatCapLightColor, _MultiplyOutlineColor, _MultiplyColor, _OutlineParam;
            float _OutlineDepthBias, _EnableOutline;
            CBUFFER_END
            struct Attributes
            {
                float4 positionOS : POSITION;
                float3 normalOS : NORMAL;
                float4 color : COLOR;
                UNITY_VERTEX_INPUT_INSTANCE_ID
            };
            struct Varyings
            {
                float4 positionCS : SV_POSITION;
                float3 color : TEXCOORD0;
                UNITY_VERTEX_INPUT_INSTANCE_ID
                UNITY_VERTEX_OUTPUT_STEREO
            };
            Varyings OutlineVertex(Attributes input)
            {
                Varyings output = (Varyings)0;
                UNITY_SETUP_INSTANCE_ID(input);
                UNITY_TRANSFER_INSTANCE_ID(input,output);
                UNITY_INITIALIZE_VERTEX_OUTPUT_STEREO(output);
                uint4 packed = (uint4)round(saturate(input.color)*255);
                float3 outlineColor = float3(packed.r >> 4, packed.r & 15, packed.g >> 4) / 15.0;
                float widthMask = (packed.b & 15) / 15.0;
                float depthBias = (packed.b >> 4) * .0000666666747;
                float3 positionWS = TransformObjectToWorld(input.positionOS.xyz);
                float distanceToCamera = distance(positionWS,_WorldSpaceCameraPos);
                float width = lerp(_OutlineParam.x,_OutlineParam.y,min(distanceToCamera*_OutlineParam.z*_OutlineParam.w,1));
                float3 expanded = input.positionOS.xyz + input.normalOS * .01 * width * widthMask;
                output.positionCS = TransformObjectToHClip(expanded);
                // The original recovered Vulkan program subtracts directly in clip space.
                #if UNITY_REVERSED_Z
                output.positionCS.z -= depthBias*_OutlineDepthBias;
                #else
                output.positionCS.z += depthBias*_OutlineDepthBias;
                #endif
                output.color = outlineColor * min(_MatCapLightColor.rgb,1) * _MultiplyOutlineColor.rgb;
                return output;
            }
            float4 OutlineFragment(Varyings input) : SV_Target
            {
                UNITY_SETUP_INSTANCE_ID(input);
                clip(_EnableOutline-.5);
                return float4(input.color,_MultiplyColor.a);
            }
            ENDHLSL
        }
    }
    Fallback Off
}
