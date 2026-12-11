use super::{VulkanBackend, VulkanBackendConfig, VulkanInitError};
use hermes_core::{GlyphInstance, RenderPacket};

#[test]
fn mixed_atlas_upload_offsets_respect_hardware_alignment_and_bpp() {
    use super::upload::{layout_staging_uploads, PendingAtlasUpload, PendingRectUpload};
    use hermes_core::{AtlasPixelFormat::*, AtlasUploadRect};

    let rects = [
        AtlasUploadRect {
            x_px: 0,
            y_px: 0,
            width_px: 1,
            height_px: 1,
            pixels: vec![0; 2].into(),
        },
        AtlasUploadRect {
            x_px: 2,
            y_px: 0,
            width_px: 1,
            height_px: 1,
            pixels: vec![0; 4].into(),
        },
        AtlasUploadRect {
            x_px: 0,
            y_px: 2,
            width_px: 1,
            height_px: 1,
            pixels: vec![0; 2].into(),
        },
    ];
    let mut uploads = [
        PendingAtlasUpload {
            format: MaskStrokeRg8,
            layer: 0,
            clear_layer: false,
            rects: vec![PendingRectUpload {
                rect: &rects[0],
                staging_offset: 0,
            }],
        },
        PendingAtlasUpload {
            format: Rgba8Premul,
            layer: 0,
            clear_layer: true,
            rects: vec![PendingRectUpload {
                rect: &rects[1],
                staging_offset: 0,
            }],
        },
        PendingAtlasUpload {
            format: MaskStrokeRg8,
            layer: 0,
            clear_layer: false,
            rects: vec![PendingRectUpload {
                rect: &rects[2],
                staging_offset: 0,
            }],
        },
    ];
    assert_eq!(layout_staging_uploads(&mut uploads, 16), 34);
    assert_eq!(uploads[0].rects[0].staging_offset, 0);
    assert_eq!(uploads[1].rects[0].staging_offset, 16);
    assert_eq!(uploads[2].rects[0].staging_offset, 32);

    // 即使硬件 optimalBufferCopyOffsetAlignment 为 1，也需保底 4 字节对齐以满足 Vulkan 1.0 规范。
    assert_eq!(layout_staging_uploads(&mut uploads, 1), 10);
    assert_eq!(uploads[0].rects[0].staging_offset, 0);
    assert_eq!(uploads[1].rects[0].staging_offset, 4);
    assert_eq!(uploads[2].rects[0].staging_offset, 8);
}

#[test]
fn glyph_instance_is_directly_uploadable_as_40_byte_gpu_bytes() {
    assert_eq!(std::mem::size_of::<GlyphInstance>(), 40);
    let instances = [GlyphInstance {
        pos_min: [0.0, 10.0],
        pos_max: [20.0, 30.0],
        uv_min: [0.0; 2],
        uv_max: [1.0; 2],
        color_rgba8: [255, 128, 64, 255],
        atlas_layer: 2,
    }];
    assert_eq!(GlyphInstance::as_byte_slice(&instances).len(), 40);
}

#[test]
fn empty_frame_without_surface_is_an_error() {
    let packet = RenderPacket::default();
    let mut backend = VulkanBackend::new(VulkanBackendConfig::default());

    assert!(matches!(
        backend.render_frame_with_present_time(&packet, true, 0),
        Err(VulkanInitError::InvalidState(_))
    ));
}
