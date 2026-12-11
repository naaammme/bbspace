#![cfg(target_os = "android")]

use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JLongArray, JObjectArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jobject};
use jni::JNIEnv;

mod input;
use crate::build_host_danmaku;
use crate::rasterizer::AndroidTextRasterizer;
use crate::render_thread::{AndroidRenderThread, RenderCommand};
use input::decode_window_items;
use std::borrow::Cow;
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
    viewport_width_px: jfloat,
    viewport_height_px: jfloat,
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
        AndroidRenderThread::new(viewport_width_px, viewport_height_px, text_rasterizer)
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
) -> jboolean {
    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };

    if surface.is_null() {
        return jni::sys::JNI_FALSE;
    }

    let window_ptr =
        ndk_sys::ANativeWindow_fromSurface(env.get_native_interface() as *mut _, surface);
    if window_ptr.is_null() {
        return jni::sys::JNI_FALSE;
    }
    if render_thread.bind_surface(window_ptr.cast()) {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeUnbindSurface(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
) -> jboolean {
    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };
    if render_thread.unbind_surface() {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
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
    let Ok(items) = decode_window_items(
        &env,
        &text_bytes,
        &text_lengths,
        &timelines,
        &modes,
        &font_sizes_px,
        &colors,
        &priorities,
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
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeAppendLive(
    mut env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    text: JString,
    start_time_ms: jlong,
    duration_ms: jlong,
    mode: jint,
    font_size_px: jfloat,
    color: jint,
    priority: jint,
) -> jboolean {
    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };
    let Ok(text) = env.get_string(&text) else {
        return jni::sys::JNI_FALSE;
    };
    let text: Cow<'_, str> = (&text).into();
    let Some(item) = build_host_danmaku(
        &text,
        start_time_ms.max(0) as u64,
        duration_ms.max(1) as u64,
        mode,
        font_size_px,
        color,
        priority,
    ) else {
        return jni::sys::JNI_FALSE;
    };
    if render_thread.send(RenderCommand::AppendLive(item, start_time_ms < 0)) {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeSeekToUs(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    timestamp_us: jlong,
) -> jint {
    let Some(render_thread) = render_thread(engine_handle) else {
        return 0;
    };
    if render_thread.send(RenderCommand::SeekUs(timestamp_us.max(0) as u64)) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeUpdateSettings(
    _env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    track_height_px: jfloat,
    top_padding_px: jfloat,
    bottom_padding_px: jfloat,
    horizontal_gap_px: jfloat,
    max_active_danmaku: jint,
    prevent_overlap: jboolean,
    opacity: jfloat,
    text_scale: jfloat,
    stroke_scale: jfloat,
    scroll_speed: jfloat,
) -> jboolean {
    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };
    let command = RenderCommand::UpdateConfig(Box::new(move |config| {
        config.track_height_px = track_height_px;
        config.top_padding_px = top_padding_px;
        config.bottom_padding_px = bottom_padding_px;
        config.horizontal_gap_px = horizontal_gap_px;
        config.max_active_danmaku = max_active_danmaku.max(0) as usize;
        config.prevent_overlap = prevent_overlap != jni::sys::JNI_FALSE;
        config.opacity = opacity;
        config.text_scale = text_scale;
        config.stroke_scale = stroke_scale;
        config.scroll_speed = scroll_speed;
    }));
    if render_thread.send(command) {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_naaammme_bbspace_infra_hermes_HermesDanmakuBridge_nativeSetFilters(
    mut env: JNIEnv,
    _class: JClass,
    engine_handle: jlong,
    blocked_kind_bits: jint,
    keywords: JObjectArray,
    hide_colored: jboolean,
    merge_duplicates: jboolean,
) -> jboolean {
    use hermes_core::{DanmakuFilters, DanmakuKind};

    let Some(render_thread) = render_thread(engine_handle) else {
        return jni::sys::JNI_FALSE;
    };
    let Ok(count) = env.get_array_length(&keywords) else {
        return jni::sys::JNI_FALSE;
    };
    let mut blocked_keywords = Vec::with_capacity(count as usize);
    for index in 0..count {
        let Ok(object) = env.get_object_array_element(&keywords, index) else {
            return jni::sys::JNI_FALSE;
        };
        if object.is_null() {
            return jni::sys::JNI_FALSE;
        }
        let keyword = JString::from(object);
        let decoded = env.get_string(&keyword).map(String::from);
        if env.delete_local_ref(keyword).is_err() {
            return jni::sys::JNI_FALSE;
        }
        let Ok(decoded) = decoded else {
            return jni::sys::JNI_FALSE;
        };
        if !decoded.is_empty() {
            blocked_keywords.push(decoded);
        }
    }
    let blocked_kinds = [
        DanmakuKind::ScrollRl,
        DanmakuKind::ScrollLr,
        DanmakuKind::Top,
        DanmakuKind::Bottom,
    ]
    .into_iter()
    .enumerate()
    .filter_map(|(index, kind)| (blocked_kind_bits & (1 << index) != 0).then_some(kind))
    .collect();
    render_thread.send(RenderCommand::SetFilters(DanmakuFilters {
        blocked_kinds,
        blocked_keywords,
        hide_colored: hide_colored != 0,
        merge_duplicates: merge_duplicates != 0,
    })) as jboolean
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
