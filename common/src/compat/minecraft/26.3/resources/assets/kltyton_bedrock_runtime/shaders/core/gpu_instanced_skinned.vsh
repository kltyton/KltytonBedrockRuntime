#version 330
#extension GL_ARB_separate_shader_objects : require

#if defined(PER_FACE_LIGHTING) || !defined(NO_CARDINAL_LIGHTING)
#include <minecraft:light.glsl>
#endif
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
#include <minecraft:sample_lightmap.glsl>
#endif

// Binding 0 (stepRate = 0): static mesh vertex attributes
layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV0;
layout(location = 3) in uvec4 BoneIndices;
layout(location = 4) in vec4 BoneWeights;

// Binding 1 (stepRate = 1): per-instance attributes
layout(location = 5) in vec4 InstMatRow0;
layout(location = 6) in vec4 InstMatRow1;
layout(location = 7) in vec4 InstMatRow2;
layout(location = 8) in vec4 InstColor;
layout(location = 9) in ivec4 InstLightOverlay;
layout(location = 10) in uint InstSkinOffset;

uniform samplerBuffer BonePalette;

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler1;
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
uniform sampler2D Sampler2;
#endif

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;

#ifdef PER_FACE_LIGHTING
layout(location = 2) out vec4 vertexPerFaceColorBack;
layout(location = 3) out vec4 vertexPerFaceColorFront;
#else
layout(location = 2) out vec4 vertexColor;
#endif

#ifndef EMISSIVE
layout(location = 4) out vec4 lightMapColor;
#endif

#ifndef NO_OVERLAY
layout(location = 5) out vec4 overlayColor;
#endif

layout(location = 6) out vec2 texCoord0;

void applyBoneInfluence(int baseTexel, uint boneIndex, float weight,
                        vec3 bindPos, vec3 bindNormal,
                        inout vec3 accumPos, inout vec3 accumNormal) {
    if (weight <= 0.0) {
        return;
    }
    int t = baseTexel + int(boneIndex) * 3;
    vec4 r0 = texelFetch(BonePalette, t);
    vec4 r1 = texelFetch(BonePalette, t + 1);
    vec4 r2 = texelFetch(BonePalette, t + 2);
    vec4 p4 = vec4(bindPos, 1.0);
    accumPos += weight * vec3(dot(r0, p4), dot(r1, p4), dot(r2, p4));
    accumNormal += weight * vec3(dot(r0.xyz, bindNormal), dot(r1.xyz, bindNormal), dot(r2.xyz, bindNormal));
}

void main() {
    vec3 modelPos = Position;
    vec3 modelNormal = Normal;

    if (InstSkinOffset != 0xFFFFFFFFu) {
        int baseTexel = int(InstSkinOffset);
        vec3 skinnedPos = vec3(0.0);
        vec3 skinnedNormal = vec3(0.0);
        applyBoneInfluence(baseTexel, BoneIndices.x, BoneWeights.x, Position, Normal, skinnedPos, skinnedNormal);
        applyBoneInfluence(baseTexel, BoneIndices.y, BoneWeights.y, Position, Normal, skinnedPos, skinnedNormal);
        applyBoneInfluence(baseTexel, BoneIndices.z, BoneWeights.z, Position, Normal, skinnedPos, skinnedNormal);
        applyBoneInfluence(baseTexel, BoneIndices.w, BoneWeights.w, Position, Normal, skinnedPos, skinnedNormal);
        modelPos = skinnedPos;
        float nLen = length(skinnedNormal);
        modelNormal = nLen > 1e-5 ? (skinnedNormal / nLen) : Normal;
    }

    vec4 mp4 = vec4(modelPos, 1.0);
    vec3 instPos = vec3(
        dot(InstMatRow0, mp4),
        dot(InstMatRow1, mp4),
        dot(InstMatRow2, mp4)
    );
    vec3 instNormal = vec3(
        dot(InstMatRow0.xyz, modelNormal),
        dot(InstMatRow1.xyz, modelNormal),
        dot(InstMatRow2.xyz, modelNormal)
    );
    float instNormLen = length(instNormal);
    vec3 finalNormal = instNormLen > 1e-5 ? (instNormal / instNormLen) : vec3(0.0, 1.0, 0.0);

    gl_Position = ProjMat * ModelViewMat * vec4(instPos, 1.0);

    sphericalVertexDistance = fog_spherical_distance(instPos);
    cylindricalVertexDistance = fog_cylindrical_distance(instPos);

#ifdef PER_FACE_LIGHTING
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, finalNormal);
    vertexPerFaceColorBack = minecraft_mix_light_separate(-light, InstColor);
    vertexPerFaceColorFront = minecraft_mix_light_separate(light, InstColor);
#elif defined(NO_CARDINAL_LIGHTING)
    vertexColor = InstColor;
#else
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, finalNormal, InstColor);
#endif

#if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
    lightMapColor = sample_lightmap(Sampler2, InstLightOverlay.zw);
#endif

#if !defined(NO_OVERLAY) && !defined(OIT_ALPHA_ONLY)
    overlayColor = texelFetch(Sampler1, InstLightOverlay.xy, 0);
#endif

    texCoord0 = UV0;
}
