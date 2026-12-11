#version 450
precision highp float;
precision highp int;

layout(location = 0) in vec2 in_pos_min;
layout(location = 1) in vec2 in_pos_max;
layout(location = 2) in vec2 in_uv_min;
layout(location = 3) in vec2 in_uv_max;
layout(location = 4) in mediump vec4 in_color;
layout(location = 5) in uint in_atlas_page;

layout(location = 0) out vec2 out_uv;
layout(location = 1) out mediump vec4 out_color;
layout(location = 2) flat out uint out_page_layer;

layout(push_constant) uniform PushConstants {
    vec2 viewport;
    uint atlas_format;
    uint pre_rotation;
} push_constants;

void main() {
    vec2 corner = vec2(
        float(gl_VertexIndex & 1),
        float((gl_VertexIndex >> 1) & 1)
    );

    vec2 pixel = mix(in_pos_min, in_pos_max, corner);
    vec2 ndc = pixel / push_constants.viewport * 2.0 - 1.0;
    vec2 rotated_ndc = ndc;
    if (push_constants.pre_rotation == 1u) {
        rotated_ndc = vec2(-ndc.y, ndc.x);
    } else if (push_constants.pre_rotation == 2u) {
        rotated_ndc = -ndc;
    } else if (push_constants.pre_rotation == 3u) {
        rotated_ndc = vec2(ndc.y, -ndc.x);
    }

    gl_Position = vec4(rotated_ndc, 0.0, 1.0);
    out_uv = mix(in_uv_min, in_uv_max, corner);
    out_color = in_color;
    out_page_layer = in_atlas_page;
}
