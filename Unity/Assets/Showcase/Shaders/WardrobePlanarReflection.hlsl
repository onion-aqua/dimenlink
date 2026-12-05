#ifndef CAMPUS_WARDROBE_PLANAR_REFLECTION_INCLUDED
#define CAMPUS_WARDROBE_PLANAR_REFLECTION_INCLUDED

TEXTURE2D(_WardrobePlanarFloor); SAMPLER(sampler_WardrobePlanarFloor);
TEXTURE2D(_WardrobePlanarMirror); SAMPLER(sampler_WardrobePlanarMirror);
TEXTURE2D(_WardrobePlanarSide); SAMPLER(sampler_WardrobePlanarSide);
float4 _WardrobePlanarReady;
float4x4 _WardrobePlanarRoomToLocal;
float4 _WardrobePlanarCenters[3], _WardrobePlanarExtents[3];
float4x4 _WardrobePlanarFloorVP, _WardrobePlanarMirrorVP, _WardrobePlanarSideVP;

bool WardrobePlanarUV(float4 clipPosition, out float2 uv)
{
    uv = .5 + .5 * clipPosition.xy / max(clipPosition.w, 1e-5);
    #if UNITY_UV_STARTS_AT_TOP
    uv.y = 1 - uv.y;
    #endif
    return clipPosition.w > 0 && all(uv >= 0) && all(uv <= 1);
}

half3 ApplyWardrobePlanarReflection(half3 baked, float3 positionWS, half receiver)
{
    if (receiver < .5 || !any(_WardrobePlanarReady.xyz)) return baked;
    float3 local = mul(_WardrobePlanarRoomToLocal, float4(positionWS, 1)).xyz;
    float2 uv;

    if (receiver < 1.5 && _WardrobePlanarReady.x > .5 &&
        all(abs(local - _WardrobePlanarCenters[0].xyz) < _WardrobePlanarExtents[0].xyz) &&
        WardrobePlanarUV(mul(_WardrobePlanarFloorVP, float4(positionWS, 1)), uv))
    {
        half3 reflected = SAMPLE_TEXTURE2D(_WardrobePlanarFloor, sampler_WardrobePlanarFloor, uv).rgb;
        float grazing = 1 - abs(normalize(GetWorldSpaceViewDir(positionWS)).y);
        return baked + reflected * (.04h + .2h * grazing * grazing);
    }

    if (receiver >= 1.5 && receiver < 2.5 && _WardrobePlanarReady.y > .5 &&
        all(abs(local - _WardrobePlanarCenters[1].xyz) < _WardrobePlanarExtents[1].xyz) &&
        WardrobePlanarUV(mul(_WardrobePlanarMirrorVP, float4(positionWS, 1)), uv))
    {
        half3 reflected = SAMPLE_TEXTURE2D(_WardrobePlanarMirror, sampler_WardrobePlanarMirror, uv).rgb;
        return lerp(baked, reflected, .88h);
    }

    if (receiver >= 2.5 && _WardrobePlanarReady.z > .5 &&
        all(abs(local - _WardrobePlanarCenters[2].xyz) < _WardrobePlanarExtents[2].xyz) &&
        WardrobePlanarUV(mul(_WardrobePlanarSideVP, float4(positionWS, 1)), uv))
    {
        half3 reflected = SAMPLE_TEXTURE2D(_WardrobePlanarSide, sampler_WardrobePlanarSide, uv).rgb;
        return lerp(baked, reflected, .5h);
    }

    return baked;
}
#endif
