@group(0) @binding(0)
var atlas_texture: texture_2d_array<f32>;

@group(0) @binding(1)
var atlas_sampler: sampler;

struct PushConstants {
    viewport: vec2<f32>,
    atlas_format: u32,
    pre_rotation: u32,
};

var<push_constant> push_constants: PushConstants;

struct FsIn {
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) @interpolate(flat) page_layer: u32,
};

@fragment
fn main(input: FsIn) -> @location(0) vec4<f32> {
    let sample_value = textureSample(atlas_texture, atlas_sampler, input.uv, i32(input.page_layer));
    if (push_constants.atlas_format == 1u) {
        return vec4<f32>(
            input.color.rgb * (sample_value.r * input.color.a),
            sample_value.g * input.color.a,
        );
    }
    let alpha = sample_value.a * input.color.a;
    return vec4<f32>(sample_value.rgb * input.color.rgb * input.color.a, alpha);
}
