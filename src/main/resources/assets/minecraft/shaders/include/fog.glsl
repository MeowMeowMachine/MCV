#version 150

// mcvfog: two-layer fog. Near layer: thick, about 80% at half the distance. Far layer: only silhouettes, fading slowly
// to nothing at fogEnd. Used for fog that starts close to the camera (FogTools scenes); the normal fog at the edge of
// the render distance (start/end near 1) and underwater fog (start below 0) keep the vanilla curve.
float mcvfog_curve(float dist, float fogStart, float fogEnd) {
    float t = clamp((dist - fogStart) / max(fogEnd - fogStart, 0.001), 0.0, 1.0);
    float single = t * t * (3.0 - 2.0 * t);
    float layered = (1.0 - exp(-3.0 * t)) / (1.0 - exp(-3.0));
    float w = fogStart > 0.0 ? smoothstep(0.3, 0.7, fogStart / fogEnd) : 1.0;
    return mix(layered, single, w);
}

vec4 linear_fog(vec4 inColor, float vertexDistance, float fogStart, float fogEnd, vec4 fogColor) {
    if (vertexDistance <= fogStart) {
        return inColor;
    }

    float fogValue = vertexDistance < fogEnd ? mcvfog_curve(vertexDistance, fogStart, fogEnd) : 1.0;
    return vec4(mix(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
}

float linear_fog_fade(float vertexDistance, float fogStart, float fogEnd) {
    if (vertexDistance <= fogStart) {
        return 1.0;
    } else if (vertexDistance >= fogEnd) {
        return 0.0;
    }

    return 1.0 - mcvfog_curve(vertexDistance, fogStart, fogEnd);
}

float fog_distance(vec3 pos, int shape) {
    if (shape == 0) {
        return length(pos);
    } else {
        float distXZ = length(pos.xz);
        float distY = abs(pos.y);
        return max(distXZ, distY);
    }
}
