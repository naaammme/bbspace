struct VertexIn {
    @builtin(vertex_index) vertex_index: u32,
    @location(0) pos_min: vec2<f32>,
    @location(1) pos_max: vec2<f32>,
    @location(2) uv_min: vec2<f32>,
    @location(3) uv_max: vec2<f32>,
    @location(4) color: vec4<f32>,
    @location(5) atlas_page: u32,
};

struct VsOut {
    @builtin(position) position: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) color: vec4<f32>,
    @location(2) @interpolate(flat) page_layer: u32,
};

struct PushConstants {
    viewport: vec2<f32>,
    atlas_format: u32,
    pre_rotation: u32,
};

var<push_constant> push_constants: PushConstants;

@vertex
fn main(input: VertexIn) -> VsOut {
    let corner = vec2<f32>(
        f32(input.vertex_index & 1u),
        f32((input.vertex_index >> 1u) & 1u),
    );

    let pixel = input.pos_min + (input.pos_max - input.pos_min) * corner;
    let ndc = vec2<f32>(
        pixel.x / push_constants.viewport.x * 2.0 - 1.0,
        pixel.y / push_constants.viewport.y * 2.0 - 1.0,
    );
    var rotated_ndc = ndc;
    if (push_constants.pre_rotation == 1u) {
        rotated_ndc = vec2<f32>(-ndc.y, ndc.x);
    } else if (push_constants.pre_rotation == 2u) {
        rotated_ndc = -ndc;
    } else if (push_constants.pre_rotation == 3u) {
        rotated_ndc = vec2<f32>(ndc.y, -ndc.x);
    }

    var output: VsOut;
    output.position = vec4<f32>(rotated_ndc, 0.0, 1.0);
    output.uv = input.uv_min + (input.uv_max - input.uv_min) * corner;
    output.color = input.color;
    output.page_layer = input.atlas_page;
    return output;
}

