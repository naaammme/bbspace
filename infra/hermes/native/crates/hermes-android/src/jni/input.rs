use crate::build_host_danmaku;
use jni::objects::{JByteArray, JFloatArray, JIntArray, JLongArray};
use jni::JNIEnv;

fn array_error(name: &str, expected: usize, actual: usize) -> String {
    format!("{name} length mismatch: expected {expected}, got {actual}")
}

#[allow(clippy::too_many_arguments)]
pub(super) fn decode_items(
    env: &JNIEnv<'_>,
    text_bytes: &JByteArray<'_>,
    text_lengths: &JIntArray<'_>,
    timelines_or_durations: &JLongArray<'_>,
    modes: &JIntArray<'_>,
    font_sizes_px: &JFloatArray<'_>,
    colors: &JIntArray<'_>,
    priorities: Option<&JIntArray<'_>>,
) -> Result<Vec<hermes_core::Danmaku>, String> {
    let count = env
        .get_array_length(text_lengths)
        .map_err(|err| format!("failed to read textLengths length: {err}"))? as usize;
    let (timeline_name, timeline_len) = if priorities.is_some() {
        (
            "timelines",
            count
                .checked_mul(2)
                .ok_or_else(|| "timeline array length overflow".to_string())?,
        )
    } else {
        ("durationsMs", count)
    };
    for (name, actual, expected) in [
        (
            timeline_name,
            env.get_array_length(timelines_or_durations)
                .map_err(|err| format!("failed to read {timeline_name} length: {err}"))?
                as usize,
            timeline_len,
        ),
        (
            "modes",
            env.get_array_length(modes)
                .map_err(|err| format!("failed to read modes length: {err}"))? as usize,
            count,
        ),
        (
            "fontSizesPx",
            env.get_array_length(font_sizes_px)
                .map_err(|err| format!("failed to read fontSizesPx length: {err}"))?
                as usize,
            count,
        ),
        (
            "colors",
            env.get_array_length(colors)
                .map_err(|err| format!("failed to read colors length: {err}"))? as usize,
            count,
        ),
    ] {
        if actual != expected {
            return Err(array_error(name, expected, actual));
        }
    }
    let priority_values = match priorities {
        Some(priorities) => {
            let actual = env
                .get_array_length(priorities)
                .map_err(|err| format!("failed to read priorities length: {err}"))?
                as usize;
            if actual != count {
                return Err(array_error("priorities", count, actual));
            }
            let mut values = vec![0; count];
            env.get_int_array_region(priorities, 0, &mut values)
                .map_err(|err| format!("failed to read priorities: {err}"))?;
            Some(values)
        }
        None => None,
    };

    let text_byte_values = env
        .convert_byte_array(text_bytes)
        .map_err(|err| format!("failed to read textBytes: {err}"))?;
    let mut text_length_values = vec![0; count];
    let mut timeline_values = vec![0; timeline_len];
    let mut mode_values = vec![0; count];
    let mut font_size_values = vec![0.0; count];
    let mut color_values = vec![0; count];
    env.get_int_array_region(text_lengths, 0, &mut text_length_values)
        .map_err(|err| format!("failed to read textLengths: {err}"))?;
    env.get_long_array_region(timelines_or_durations, 0, &mut timeline_values)
        .map_err(|err| format!("failed to read {timeline_name}: {err}"))?;
    env.get_int_array_region(modes, 0, &mut mode_values)
        .map_err(|err| format!("failed to read modes: {err}"))?;
    env.get_float_array_region(font_sizes_px, 0, &mut font_size_values)
        .map_err(|err| format!("failed to read fontSizesPx: {err}"))?;
    env.get_int_array_region(colors, 0, &mut color_values)
        .map_err(|err| format!("failed to read colors: {err}"))?;

    let mut items = Vec::with_capacity(count);
    let mut cursor = 0usize;
    for index in 0..count {
        let len = usize::try_from(text_length_values[index])
            .map_err(|_| format!("negative text length at index {index}"))?;
        if len == 0 {
            continue;
        }
        let end = cursor
            .checked_add(len)
            .filter(|&end| end <= text_byte_values.len())
            .ok_or_else(|| format!("text byte range out of bounds at index {index}"))?;
        let text = std::str::from_utf8(&text_byte_values[cursor..end])
            .map_err(|err| format!("invalid utf8 text at index {index}: {err}"))?;
        cursor = end;
        let (start_ms, duration_ms, priority) = match &priority_values {
            Some(priorities) => (
                timeline_values[index * 2].max(0) as u64,
                timeline_values[index * 2 + 1].max(1) as u64,
                priorities[index],
            ),
            None => (0, timeline_values[index].max(1) as u64, 0),
        };
        items.push(build_host_danmaku(
            text,
            start_ms,
            duration_ms,
            mode_values[index],
            font_size_values[index],
            color_values[index],
            priority,
        ));
    }
    Ok(items)
}
