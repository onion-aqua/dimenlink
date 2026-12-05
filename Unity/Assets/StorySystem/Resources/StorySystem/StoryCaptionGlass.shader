Shader "UI/Campus/StoryCaptionGlass"
{
    Properties
    {
        [PerRendererData] _MainTex ("Sprite Texture", 2D) = "white" {}
        _GlassTint ("Glass Tint", Color) = (.10, .11, .14, .88)
        _SpeakerAccent ("Speaker Accent", Color) = (0, 0, 0, 0)
        _Liquid ("Liquid Glass", Float) = 0
        _Dark ("Dark Theme", Float) = 1
        _Card ("Card Glass", Float) = 0
        _Flat ("Flat Fill", Float) = 0
        _RadiusFraction ("Corner Radius", Float) = .048
        _GlassLens ("Radius, Lens Height, Displacement, Depth", Vector) = (0, 0, 0, 0)
        _GlassFinish ("Extra Blur, Brightness, Highlight, Directional", Vector) = (0, 0, 0, 0)
        _SelectionPress ("Selection Press", Range(0, 1)) = 0
        _StencilComp ("Stencil Comparison", Float) = 8
        _Stencil ("Stencil ID", Float) = 0
        _StencilOp ("Stencil Operation", Float) = 0
        _StencilWriteMask ("Stencil Write Mask", Float) = 255
        _StencilReadMask ("Stencil Read Mask", Float) = 255
        _ColorMask ("Color Mask", Float) = 15
        [Toggle(UNITY_UI_ALPHACLIP)] _UseUIAlphaClip ("Use Alpha Clip", Float) = 0
    }

    SubShader
    {
        Tags { "Queue"="Transparent" "IgnoreProjector"="True" "RenderType"="Transparent"
               "PreviewType"="Plane" }

        Stencil
        {
            Ref [_Stencil]
            Comp [_StencilComp]
            Pass [_StencilOp]
            ReadMask [_StencilReadMask]
            WriteMask [_StencilWriteMask]
        }
        Cull Off
        ZWrite Off
        ZTest [unity_GUIZTestMode]
        Blend SrcAlpha OneMinusSrcAlpha
        ColorMask [_ColorMask]

        Pass
        {
            CGPROGRAM
            #pragma target 3.0
            #pragma vertex Vert
            #pragma fragment Frag
            #pragma multi_compile_local _ UNITY_UI_CLIP_RECT
            #pragma multi_compile_local _ UNITY_UI_ALPHACLIP
            #include "UnityCG.cginc"
            #include "UnityUI.cginc"

            struct Attributes
            {
                float4 vertex : POSITION;
                float2 uv : TEXCOORD0;
                half4 color : COLOR;
            };

            struct Varyings
            {
                float4 vertex : SV_POSITION;
                float2 uv : TEXCOORD0;
                float2 localPosition : TEXCOORD1;
                half alpha : COLOR;
            };

            sampler2D _StoryCaptionBackdrop;
            half4 _GlassTint;
            half4 _SpeakerAccent;
            float4 _ClipRect;
            half _Liquid, _Dark, _Flat, _Card;
            float _RadiusFraction;
            float4 _GlassLens, _GlassFinish;
            float _StoryCaptionPixelsPerDp, _StoryCaptionBlurScale;
            half _SelectionPress;

            Varyings Vert(Attributes input)
            {
                Varyings output;
                output.vertex = UnityObjectToClipPos(input.vertex);
                output.uv = input.uv;
                output.localPosition = input.vertex.xy;
                output.alpha = input.color.a;
                return output;
            }

            float2 BackdropUV(float2 screenPosition)
            {
                float2 uv = screenPosition / _ScreenParams.xy;
                #if UNITY_UV_STARTS_AT_TOP
                // URP's intermediate scene texture has a bottom-left origin.
                uv.y = 1 - uv.y;
                #endif
                return uv;
            }

            // Rounded-rectangle optics adapted from AndroidLiquidGlass 2.0.1, Copyright 2025 Kyant, Apache-2.0.
            float2 RoundedRectangleNormal(float2 p, float2 halfSize, float radius)
            {
                float2 q = abs(p) - (halfSize - radius);
                float2 outside = max(q, 0);
                float outsideLength = length(outside);
                float x = step(q.y, q.x);
                float2 direction = outsideLength > .0001 ? outside / outsideLength : float2(x, 1 - x);
                return direction * sign(p);
            }

            half3 KeepTextContrast(half3 color)
            {
                half luminance = dot(color, half3(.213, .715, .072));
                half darkLimit = .165;
                half lightLimit = .32;
                #if defined(UNITY_COLORSPACE_GAMMA)
                darkLimit = .442;
                lightLimit = .601;
                #endif
                if (_Dark > .5) return color * (darkLimit / max(darkLimit, luminance));
                return lerp(color, 1, saturate((lightLimit - luminance) / max(1 - luminance, .001)));
            }

            half4 CatalogGlass(float2 viewportUV, float2 panelPosition, float2 halfSize, float radius,
                float edgeDepth, float pixelsPerDp)
            {
                half press = _Flat > .5 ? _SelectionPress : 1;
                half3 selectionTone = half3(_Dark, _Dark, _Dark);
                if (_Flat > .5 && press <= 0) return half4(selectionTone, .10);

                float normalRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
                float2 edgeNormal = RoundedRectangleNormal(panelPosition, halfSize, normalRadius);
                float2 centerDirection = panelPosition / max(length(panelPosition), .0001);
                float2 lensNormal = edgeNormal + centerDirection * _GlassLens.w;
                lensNormal /= max(length(lensNormal), .0001);
                float lensHeight = max(_GlassLens.y * pixelsPerDp * press, .0001);
                float edge = saturate(1 - edgeDepth / lensHeight);
                float displacement = (1 - sqrt(max(0, 1 - edge * edge))) * _GlassLens.z * pixelsPerDp * press;
                float2 refractedUV = viewportUV - lensNormal * displacement / _ScreenParams.xy;
                half4 backdrop = tex2D(_StoryCaptionBackdrop, saturate(refractedUV));
                half captured = step(abs(backdrop.a - .5), .01);
                half3 color = backdrop.rgb;
                if (_Flat > .5 && captured > .5 && displacement > .001)
                {
                    float2 relative = panelPosition / halfSize;
                    float spread = clamp(-displacement * relative.x * relative.y * .35,
                        -2.5 * pixelsPerDp, 2.5 * pixelsPerDp);
                    float2 dispersion = lensNormal * spread / _ScreenParams.xy;
                    color.r = tex2D(_StoryCaptionBackdrop, saturate(refractedUV + dispersion)).r;
                    color.b = tex2D(_StoryCaptionBackdrop, saturate(refractedUV - dispersion)).b;
                }
                float blurRadius = _GlassFinish.x * _StoryCaptionBlurScale;
                if (blurRadius > 0)
                {
                    float2 stepUV = blurRadius * pixelsPerDp / _ScreenParams.xy;
                    float2 horizontal = float2(stepUV.x, 0);
                    float2 vertical = float2(0, stepUV.y);
                    color = .28 * color + .18 * (
                        tex2D(_StoryCaptionBackdrop, saturate(refractedUV + horizontal)).rgb +
                        tex2D(_StoryCaptionBackdrop, saturate(refractedUV - horizontal)).rgb +
                        tex2D(_StoryCaptionBackdrop, saturate(refractedUV + vertical)).rgb +
                        tex2D(_StoryCaptionBackdrop, saturate(refractedUV - vertical)).rgb);
                }

                half3 tint = _GlassTint.rgb;
                #if !defined(UNITY_COLORSPACE_GAMMA)
                color = LinearToGammaSpace(color);
                tint = LinearToGammaSpace(tint);
                #endif
                half luminance = dot(color, half3(.213, .715, .072));
                color = saturate(lerp(luminance.xxx, color, 1.5) + _GlassFinish.y);
                color = lerp(tint, color, captured * (1 - _GlassTint.a));
                #if !defined(UNITY_COLORSPACE_GAMMA)
                color = GammaToLinearSpace(color);
                #endif
                // Keep captions and controls legible at the extremes of the scene backdrop.
                color = KeepTextContrast(color);

                float rimWidth = max(1, .5 * pixelsPerDp);
                half rim = 1 - smoothstep(rimWidth * .5, rimWidth * 1.5, edgeDepth);
                half directional = lerp(1, abs(dot(edgeNormal, float2(.7071068, -.7071068))), _GlassFinish.w);
                half opacity = lerp(.86, 1, captured);
                if (_Flat > .5)
                {
                    color = lerp(selectionTone, color * .97, press * captured);
                    opacity = lerp(.10, 1, press * captured);
                }
                color = saturate(color + rim * directional * _GlassFinish.z * press);
                return half4(color, opacity);
            }

            half4 Frag(Varyings input) : SV_Target
            {
                float2 halfSize = .5 / max(fwidth(input.uv), .00001);
                float2 centered = input.uv * 2 - 1;
                float2 panelPosition = centered * halfSize;
                bool catalog = _GlassLens.x > 0;
                float pixelsPerDp = max(_StoryCaptionPixelsPerDp, .0001);
                float corner = catalog ? _GlassLens.x * pixelsPerDp : min(_ScreenParams.x, _ScreenParams.y) * _RadiusFraction;
                float radius = min(min(halfSize.x, halfSize.y), corner);
                float2 rounded = abs(panelPosition) - halfSize + radius;
                float distance = length(max(rounded, 0)) + min(max(rounded.x, rounded.y), 0) - radius;
                float coverage = 1 - smoothstep(-1, 0, distance);

                half3 color = _GlassTint.rgb;
                half opacity = _GlassTint.a;
                if (catalog)
                {
                    half4 optical = CatalogGlass(BackdropUV(input.vertex.xy), panelPosition, halfSize, radius,
                        -distance, pixelsPerDp);
                    color = optical.rgb;
                    opacity = optical.a;
                }
                else if (_Flat < .5)
                {
                    float edgeDepth = -distance;
                    float bevelWidth = clamp(radius * .65, 6, 20);
                    float lens = 1 - smoothstep(0, bevelWidth, edgeDepth);
                    float2 normal = float2(ddx(distance), ddy(distance));
                    float2 viewportUV = BackdropUV(input.vertex.xy - normal * (lens * _Liquid * bevelWidth * .65));
                    half4 backdrop = tex2D(_StoryCaptionBackdrop, saturate(viewportUV));
                    // The blur pass writes half alpha so a missing capture uses the tint by itself.
                    half captured = step(abs(backdrop.a - .5), .01);
                    half3 nameGradient = lerp(_SpeakerAccent.rgb, 1, smoothstep(0, 1, input.uv.x));
                    half3 tint = lerp(_GlassTint.rgb, nameGradient, _SpeakerAccent.a);
                    half tintWeight = lerp(_GlassTint.a, 1 - _Liquid * .22, _SpeakerAccent.a);
                    color = lerp(tint, backdrop.rgb, captured * (1 - tintWeight));
                    if (_Card > .5) color = KeepTextContrast(color);

                    float rim = 1 - smoothstep(.65, 1.65, edgeDepth);
                    float upperLight = input.uv.y * (1 - .35 * input.uv.x);
                    half rimStrength = lerp(.11, .24, _Dark) * lerp(.34, 1, upperLight);
                    half sheen = lens * upperLight * lerp(.05, .08, _Dark);
                    color = lerp(color, 1, _Liquid * (rim * rimStrength + sheen));
                    opacity = lerp(lerp(.90, 1, _SpeakerAccent.a), 1, captured);
                }
                half alpha = input.alpha * coverage * opacity;
                #ifdef UNITY_UI_CLIP_RECT
                alpha *= UnityGet2DClipping(input.localPosition, _ClipRect);
                #endif
                #ifdef UNITY_UI_ALPHACLIP
                clip(alpha - .001);
                #endif
                return half4(color, alpha);
            }
            ENDCG
        }
    }

    Fallback Off
}
