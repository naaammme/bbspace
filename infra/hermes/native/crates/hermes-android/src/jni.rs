#![cfg(target_os = "android")]

use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JLongArray};
use jni::sys::{jboolean, jfloat, jint, jlong, jobject};
use jni::JNIEnv;

mod input;
use crate::rasterizer::AndroidTextRasterizer;
use crate::render_thread::{AndroidRenderThread, RenderCommand, RenderSettings};
use input::decode_items;
use std::sync::Arc;
use std::time::Instant;

unsafe fn render_thread(engine_handle: jlong) -> Option<&'static AndroidRenderThread> {
    (engine_handle as *const AndroidRenderThread).as_ref()
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeCreate(
    mut env: JNIEnv,
    _class: JClass,
    rasterizer: jobject,
    prefer_vulkan: jboolean,
) -> jlong {
    let text_rasterizer: Arc<dyn hermes_core::TextRasterizer> = if rasterizer.is_null() {
        Arc::new(hermes_core::FallbackRasterizer)
    } else {
        match AndroidTextRasterizer::from_jni(&mut env, rasterizer) {
            Ok(android_rasterizer) => Arc::new(android_rasterizer),
            Err(_) => {
                if env.exception_check().unwrap_or(false) {
                    let _ = env.exception_clear();
                }
                Arc::new(hermes_core::FallbackRasterizer)
            }
        }
    };
    let Ok(render_thread) =
        AndroidRenderThread::new(text_rasterizer, prefer_vulkan != jni::sys::JNI_FALSE)
    else {
        return 0;
    };
    Box::into_raw(Box::new(render_thread)) as jlong
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
) {
    if engine_handle == 0 {
        return;
    }

    drop(Box::from_raw(engine_handle as *mut AndroidRenderThread));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeBindSurface(
    env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    surface: jobject,
) {
    let Some(render_thread) = render_thread(engine_handle) else {
        return;
    };
    if surface.is_null() {
        return;
    }
    let window_ptr =
        ndk_sys::ANativeWindow_fromSurface(env.get_native_interface() as *mut _, surface);
    if !window_ptr.is_null() {
        render_thread.bind_surface(window_ptr.cast());
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeUnbindSurface(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
) {
    if let Some(render_thread) = render_thread(engine_handle) {
        render_thread.unbind_surface();
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeResize(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    width_px: jint,
    height_px: jint,
) {
    if let Some(thread) = render_thread(engine_handle) {
        thread.send(RenderCommand::Resize(
            width_px.max(1) as u32,
            height_px.max(1) as u32,
        ));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativePlayback(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    position_ms: jlong,
    playing: jboolean,
    speed: jfloat,
) {
    if let Some(thread) = render_thread(engine_handle) {
        let speed = if speed.is_finite() {
            speed.clamp(0.25, 3.0)
        } else {
            1.0
        };
        thread.send(RenderCommand::Playback(
            u64::try_from(position_ms)
                .ok()
                .map(|ms| ms.saturating_mul(1_000)),
            playing != jni::sys::JNI_FALSE,
            f64::from(speed),
            Instant::now(),
        ));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeReplaceWindow(
    env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    text_bytes: JByteArray,
    text_lengths: JIntArray,
    timelines: JLongArray,
    modes: JIntArray,
    font_sizes_px: JFloatArray,
    colors: JIntArray,
    priorities: JIntArray,
    preserve_active: jboolean,
) -> jboolean {
    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };
    let Ok(items) = decode_items(
        &env,
        &text_bytes,
        &text_lengths,
        &timelines,
        &modes,
        &font_sizes_px,
        &colors,
        Some(&priorities),
    ) else {
        return jni::sys::JNI_FALSE;
    };
    if render_thread.send(RenderCommand::ReplaceWindow {
        items,
        preserve_active: preserve_active != jni::sys::JNI_FALSE,
    }) {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeAppendLiveBatch(
    env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    text_bytes: JByteArray,
    text_lengths: JIntArray,
    durations_ms: JLongArray,
    modes: JIntArray,
    font_sizes_px: JFloatArray,
    colors: JIntArray,
) {
    let Some(render_thread) = render_thread(engine_handle) else {
        return;
    };
    let Ok(items) = decode_items(
        &env,
        &text_bytes,
        &text_lengths,
        &durations_ms,
        &modes,
        &font_sizes_px,
        &colors,
        None,
    ) else {
        return;
    };
    if !items.is_empty() {
        render_thread.send(RenderCommand::AppendLiveBatch(items));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeSeekToUs(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    timestamp_us: jlong,
) {
    if let Some(render_thread) = render_thread(engine_handle) {
        render_thread.send(RenderCommand::SeekUs(timestamp_us.max(0) as u64));
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeUpdateSettings(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    track_height_px: jfloat,
    bottom_padding_ratio: jfloat,
    horizontal_gap_px: jfloat,
    max_active_danmaku: jint,
    prevent_overlap: jboolean,
    opacity: jfloat,
    text_scale: jfloat,
    stroke_scale: jfloat,
    scroll_speed: jfloat,
) {
    let Some(render_thread) = render_thread(engine_handle) else {
        return;
    };
    render_thread.send(RenderCommand::UpdateSettings(RenderSettings {
        track_height_px,
        bottom_padding_ratio,
        horizontal_gap_px,
        max_active_danmaku: max_active_danmaku.max(0) as usize,
        prevent_overlap: prevent_overlap != jni::sys::JNI_FALSE,
        opacity,
        text_scale,
        stroke_scale,
        scroll_speed,
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeSetFilters(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    blocked_kind_bits: jint,
    merge_duplicates: jboolean,
) {
    let Some(render_thread) = render_thread(engine_handle) else {
        return;
    };
    render_thread.send(RenderCommand::SetFilters(
        hermes_core::DanmakuFilters::from_bits(
            blocked_kind_bits as u8,
            merge_duplicates != jni::sys::JNI_FALSE,
        ),
    ));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeClear(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
) {
    let Some(render_thread) = render_thread(engine_handle) else {
        return;
    };
    render_thread.send(RenderCommand::Clear);
}
