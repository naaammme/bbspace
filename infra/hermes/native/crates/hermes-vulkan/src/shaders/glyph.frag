#version 450
precision highp float;
precision highp int;

layout(set = 0, binding = 0) uniform mediump sampler2DArray atlas_texture;

layout(push_constant) uniform PushConstants {
    vec2 viewport;
    uint atlas_format;
    uint pre_rotation;
} push_constants;

layout(location = 0) in vec2 in_uv;
layout(location = 1) in mediump vec4 in_color;
layout(location = 2) flat in uint in_page_layer;

layout(location = 0) out mediump vec4 out_color;

void main() {
    mediump vec4 sample_value = texture(atlas_texture, vec3(in_uv, float(in_page_layer)));
    if (push_constants.atlas_format == 1u) {
        out_color = vec4(
            in_color.rgb * (sample_value.r * in_color.a),
            sample_value.g * in_color.a
        );
        return;
    }
    out_color = vec4(
        sample_value.rgb * in_color.rgb * in_color.a,
        sample_value.a * in_color.a
    );
}
