#![cfg(target_os = "android")]

use hermes_core::{
    can_use_mask_stroke, AtlasPixelFormat, RasterizedText, TextCacheKey, TextMeasurement,
    TextRasterizer, TextStyle,
};
use jni::objects::{GlobalRef, JMethodID, JObject, JValue};
use jni::signature::ReturnType;
use jni::sys::{self, jmethodID, jobject};
use jni::JNIEnv;
use std::ffi::c_void;
use std::ptr;
use std::sync::Arc;

pub(crate) struct AndroidTextRasterizer {
    jvm: jni::JavaVM,
    kotlin_rasterizer: GlobalRef,
    _class: GlobalRef,
    rasterize_method: jmethodID,
}

// SAFETY: `rasterize_method` remains valid while `_class` GlobalRef pins the defining class.
unsafe impl Send for AndroidTextRasterizer {}
unsafe impl Sync for AndroidTextRasterizer {}

impl AndroidTextRasterizer {
    pub(crate) fn from_jni(
        env: &mut JNIEnv<'_>,
        rasterizer: jobject,
    ) -> jni::errors::Result<Self> {
        let jvm = env.get_java_vm()?;
        let obj = unsafe { JObject::from_raw(rasterizer) };
        let class = env.get_object_class(&obj)?;
        let rasterize_method = env
            .get_method_id(
                &class,
                "rasterize",
                "(Ljava/lang/String;FIFI)Landroid/graphics/Bitmap;",
            )?
            .into_raw();
        let kotlin_rasterizer = env.new_global_ref(obj)?;
        let class_ref = env.new_global_ref(class)?;
        Ok(Self {
            jvm,
            kotlin_rasterizer,
            _class: class_ref,
            rasterize_method,
        })
    }
}

const FORCE_RGBA_FLAG: i32 = 0x0100_0000;
const CHROMA_TOLERANCE: u8 = 2;

impl AndroidTextRasterizer {
    fn invoke_rasterize(
        &self,
        env: &mut JNIEnv<'_>,
        text: &str,
        font_size_px: f32,
        color_rgb: i32,
        stroke_width_px: f32,
        stroke_color_argb: i32,
        fill_is_white: bool,
        key: TextCacheKey,
    ) -> jni::errors::Result<Option<RasterizedText>> {
        let mut retry_rgba = false;
        let first: jni::errors::Result<Option<RasterizedText>> = env.with_local_frame(16, |env| {
            let jtext = env.new_string(text)?;
            let args = [
                JValue::Object(&jtext).as_jni(),
                JValue::Float(font_size_px).as_jni(),
                JValue::Int(color_rgb).as_jni(),
                JValue::Float(stroke_width_px).as_jni(),
                JValue::Int(stroke_color_argb).as_jni(),
            ];
            let bitmap_obj = unsafe {
                env.call_method_unchecked(
                    &self.kotlin_rasterizer,
                    JMethodID::from_raw(self.rasterize_method),
                    ReturnType::Object,
                    &args,
                )
            }?
            .l()?;
            if bitmap_obj.is_null() {
                return Ok(None);
            }
            let locked = match lock_rgba8_bitmap(env, &bitmap_obj) {
                Some(locked) => locked,
                None => return Ok(None),
            };
            let width = locked.width;
            let height = locked.height;
            let stride = locked.stride;
            let pixel_count = width.saturating_mul(height);
            if pixel_count == 0 {
                return Ok(None);
            }
            let has_visible_stroke =
                stroke_width_px > 0.0 && ((stroke_color_argb as u32) >> 24) != 0;
            let try_mask = (color_rgb & FORCE_RGBA_FLAG) == 0
                && (!has_visible_stroke || stroke_color_argb == 0xFF00_0000u32 as i32);

            let (format, pixels): (AtlasPixelFormat, Arc<[u8]>) = if try_mask {
                if let Some(packed_rg) =
                    unsafe { try_compact_rgba_to_mask_rg8(locked.pixels, width, height, stride) }
                {
                    (AtlasPixelFormat::MaskStrokeRg8, packed_rg)
                } else if fill_is_white {
                    (
                        AtlasPixelFormat::Rgba8Premul,
                        unsafe { copy_rgba_from_bitmap(locked.pixels, width, height, stride) },
                    )
                } else {
                    retry_rgba = true;
                    return Ok(None);
                }
            } else {
                (
                    AtlasPixelFormat::Rgba8Premul,
                    unsafe { copy_rgba_from_bitmap(locked.pixels, width, height, stride) },
                )
            };
            drop(locked);
            Ok(Some(RasterizedText {
                key: key.clone(),
                measurement: TextMeasurement::new(width as f32, height as f32),
                format,
                width_px: width as u16,
                height_px: height as u16,
                pixels,
            }))
        });
        let first = first?;
        if retry_rgba {
            return self.invoke_rasterize(
                env,
                text,
                font_size_px,
                color_rgb | FORCE_RGBA_FLAG,
                stroke_width_px,
                stroke_color_argb,
                true,
                key,
            );
        }
        Ok(first)
    }
}

struct LockedBitmapPixels {
    env: *mut sys::JNIEnv,
    bitmap: jobject,
    pixels: *const u8,
    width: usize,
    height: usize,
    stride: usize,
}

impl Drop for LockedBitmapPixels {
    fn drop(&mut self) {
        unsafe {
            ndk_sys::AndroidBitmap_unlockPixels(self.env, self.bitmap);
        }
    }
}

fn lock_rgba8_bitmap(env: &JNIEnv<'_>, bitmap_obj: &JObject<'_>) -> Option<LockedBitmapPixels> {
    let raw_env = env.get_native_interface();
    let raw_bitmap = bitmap_obj.as_raw();
    let mut info = ndk_sys::AndroidBitmapInfo {
        width: 0,
        height: 0,
        stride: 0,
        format: 0,
        flags: 0,
    };
    let info_rc = unsafe { ndk_sys::AndroidBitmap_getInfo(raw_env, raw_bitmap, &mut info) };
    if info_rc != 0
        || info.format != ndk_sys::AndroidBitmapFormat::ANDROID_BITMAP_FORMAT_RGBA_8888.0 as i32
    {
        return None;
    }
    if !(1..=u32::from(u16::MAX)).contains(&info.width)
        || !(1..=u32::from(u16::MAX)).contains(&info.height)
    {
        return None;
    }
    let width = info.width as usize;
    let height = info.height as usize;
    let stride = info.stride as usize;
    let row_bytes = width.checked_mul(4)?;
    if stride < row_bytes {
        return None;
    }
    let _total_stride_bytes = stride.checked_mul(height)?;
    let mut pixels_ptr: *mut c_void = ptr::null_mut();
    let lock_rc = unsafe { ndk_sys::AndroidBitmap_lockPixels(raw_env, raw_bitmap, &mut pixels_ptr) };
    if lock_rc != 0 || pixels_ptr.is_null() {
        if lock_rc == 0 {
            unsafe { ndk_sys::AndroidBitmap_unlockPixels(raw_env, raw_bitmap) };
        }
        return None;
    }
    Some(LockedBitmapPixels {
        env: raw_env,
        bitmap: raw_bitmap,
        pixels: pixels_ptr.cast::<u8>(),
        width,
        height,
        stride,
    })
}

unsafe fn copy_rgba_from_bitmap(
    pixels_ptr: *const u8,
    width: usize,
    height: usize,
    stride: usize,
) -> Arc<[u8]> {
    let row_bytes = width * 4;
    let total_bytes = row_bytes * height;
    if stride == row_bytes {
        return Arc::from(std::slice::from_raw_parts(pixels_ptr, total_bytes));
    }
    let mut uninit = Arc::<[u8]>::new_uninit_slice(total_bytes);
    let dst = Arc::get_mut(&mut uninit).expect("freshly allocated Arc is unique");
    let dst_ptr = dst.as_mut_ptr().cast::<u8>();
    for row in 0..height {
        ptr::copy_nonoverlapping(
            pixels_ptr.add(row * stride),
            dst_ptr.add(row * row_bytes),
            row_bytes,
        );
    }
    uninit.assume_init()
}

unsafe fn try_compact_rgba_to_mask_rg8(
    pixels_ptr: *const u8,
    width: usize,
    height: usize,
    stride: usize,
) -> Option<Arc<[u8]>> {
    let row_bytes = width * 4;
    // 先做纯只读色度检测，若字体渲染出彩色字形则零分配早退；确认纯灰度后直接写入 Arc<[u8]>，避免中间拷贝。
    for row in 0..height {
        let row_slice = std::slice::from_raw_parts(pixels_ptr.add(row * stride), row_bytes);
        if row_slice.chunks_exact(4).any(|px| {
            px[0].abs_diff(px[1]) > CHROMA_TOLERANCE || px[1].abs_diff(px[2]) > CHROMA_TOLERANCE
        }) {
            return None;
        }
    }
    let mut uninit = Arc::<[u8]>::new_uninit_slice(width * height * 2);
    let dst = Arc::get_mut(&mut uninit).expect("freshly allocated Arc is unique");
    for row in 0..height {
        let row_slice = std::slice::from_raw_parts(pixels_ptr.add(row * stride), row_bytes);
        let dst_row = &mut dst[row * width * 2..(row + 1) * width * 2];
        for (px, out) in row_slice.chunks_exact(4).zip(dst_row.chunks_exact_mut(2)) {
            out[0].write(px[0]);
            out[1].write(px[3]);
        }
    }
    // SAFETY: 每行已完整初始化全部 `width * height * 2` 字节。
    Some(uninit.assume_init())
}

impl TextRasterizer for AndroidTextRasterizer {
    fn rasterize(
        &self,
        text: &str,
        style: &TextStyle,
        key: TextCacheKey,
    ) -> Option<RasterizedText> {
        let mut env = self.jvm.attach_current_thread_permanently().ok()?;
        let base_rgb = (i32::from(style.fill.r) << 16)
            | (i32::from(style.fill.g) << 8)
            | i32::from(style.fill.b);
        // 由 Rust 侧单一事实来源决定是否允许走 MaskStrokeRg8，避免双端 Unicode 码点表漂移。
        let color_rgb = if can_use_mask_stroke(text, style) {
            base_rgb
        } else {
            base_rgb | FORCE_RGBA_FLAG
        };
        let fill_is_white = style.fill.r == 255 && style.fill.g == 255 && style.fill.b == 255;
        let (stroke_width_px, stroke_color_argb) =
            style.stroke.map_or((0.0, 0xFF00_0000u32 as i32), |stroke| {
                let color = stroke.color;
                (
                    stroke.width_px,
                    ((u32::from(color.a) << 24)
                        | (u32::from(color.r) << 16)
                        | (u32::from(color.g) << 8)
                        | u32::from(color.b)) as i32,
                )
            });
        let result = self.invoke_rasterize(
            &mut env,
            text,
            style.font_size_px,
            color_rgb,
            stroke_width_px,
            stroke_color_argb,
            fill_is_white,
            key,
        );

        match result {
            Ok(value) => value,
            Err(_) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_clear();
                }
                None
            }
        }
    }
}
