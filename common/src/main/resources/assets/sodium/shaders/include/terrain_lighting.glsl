// Lighting and bilinear color correction for block_layer_opaque.vsh. Must be imported after chunk_vertex.glsl.

#ifndef CELERITAS_NO_LIGHTMAP
uniform sampler2D u_LightTex; // The light map texture sampler

vec4 _sample_lightmap(sampler2D lightMap, ivec2 uv) {
    // Explicit LOD: Mesa's d3d12 driver lowers texture() on a linear GL_CLAMP sampler (the 1.8 lightmap) to a
    // derivative-based sample even in vertex shaders, which then fails to compile.
    return textureLod(lightMap, clamp(uv / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)), 0.0);
}
#endif

vec4 _light_color(ivec2 lightCoord) {
#ifdef CELERITAS_NO_LIGHTMAP
    return vec4(1.0);
#else
    return _sample_lightmap(u_LightTex, lightCoord);
#endif
}

// How far the lit colors of this vertex's quad are from varying bilinearly across it, which is split along its 0-2
// diagonal.
vec4 _vert_lit_rdh_factor(vec4 lightColor) {
    return _vert_rdh_factor * 2.0 * vec4(lightColor.rgb, 1.0);
}
