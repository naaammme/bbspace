#[cfg(target_os = "android")]
mod ffi;

#[cfg(any(target_os = "android", test))]
use hermes_core::{AtlasPixelFormat, AtlasUploadRect};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GlesRenderOutcome {
    PresentQueued,
    SkippedIdle,
}

#[cfg(any(target_os = "android", test))]
fn target_array_layers(format: AtlasPixelFormat, required: u32, max_layers: u32) -> Option<u32> {
    if required == 0 || required > max_layers {
        return None;
    }
    let min_layers = if format == AtlasPixelFormat::MaskStrokeRg8 {
        4
    } else {
        1
    };
    let desired = required
        .max(min_layers)
        .checked_next_power_of_two()
        .unwrap_or(max_layers);
    Some(desired.min(max_layers).max(required))
}

#[cfg(any(target_os = "android", test))]
fn has_egl_extension(extensions: &str, target: &str) -> bool {
    extensions.split_whitespace().any(|ext| ext == target)
}

#[cfg(any(target_os = "android", test))]
fn is_valid_upload_rect(
    rect: &AtlasUploadRect,
    format: AtlasPixelFormat,
    atlas_width_px: u32,
    atlas_height_px: u32,
) -> bool {
    let in_bounds = rect
        .x_px
        .checked_add(rect.width_px)
        .is_some_and(|end_x| end_x <= atlas_width_px)
        && rect
            .y_px
            .checked_add(rect.height_px)
            .is_some_and(|end_y| end_y <= atlas_height_px);
    if !in_bounds {
        return false;
    }
    let required_bytes = (rect.width_px as usize)
        .checked_mul(rect.height_px as usize)
        .and_then(|px| px.checked_mul(format.bytes_per_pixel() as usize));
    required_bytes.is_some_and(|need| rect.pixels.len() >= need)
}

#[cfg(target_os = "android")]
mod android {
    use super::{
        ffi, has_egl_extension, is_valid_upload_rect, target_array_layers, GlesRenderOutcome,
    };
    use ffi::{
        EGLConfig, EGLContext, EGLDisplay, EGLSurface, EGLint, EglPresentationTimeAndroidFn,
        GLchar, GLenum, GLint, GLsizei, GLsizeiptr, GLuint,
    };
    use hermes_core::{AtlasPageSnapshot, AtlasPixelFormat, GlyphInstance, RenderPacket};
    use std::cmp::Reverse;
    use std::ffi::{c_void, CStr};
    use std::mem::{offset_of, size_of};
    use std::ptr;

    const VERT_SRC: &str = r#"#version 300 es
precision highp float;
precision highp int;

layout(location = 0) in vec2 in_pos_min;
layout(location = 1) in vec2 in_pos_max;
layout(location = 2) in vec2 in_uv_min;
layout(location = 3) in vec2 in_uv_max;
layout(location = 4) in mediump vec4 in_color;
layout(location = 5) in uint in_atlas_layer;

uniform vec2 u_viewport;

out vec2 v_uv;
out mediump vec4 v_color;
flat out uint v_page_layer;

void main() {
    vec2 corner = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vec2 pixel = mix(in_pos_min, in_pos_max, corner);
    vec2 ndc = vec2(pixel.x / u_viewport.x * 2.0 - 1.0, 1.0 - pixel.y / u_viewport.y * 2.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
    v_uv = mix(in_uv_min, in_uv_max, corner);
    v_color = in_color;
    v_page_layer = in_atlas_layer;
}
"#;

    const FRAG_SRC: &str = r#"#version 300 es
precision highp float;
precision highp int;

uniform mediump sampler2DArray u_atlas_texture;
uniform int u_atlas_format;

in vec2 v_uv;
in mediump vec4 v_color;
flat in uint v_page_layer;

out mediump vec4 frag_color;

void main() {
    mediump vec4 s = texture(u_atlas_texture, vec3(v_uv, float(v_page_layer)));
    if (u_atlas_format == 1) {
        frag_color = vec4(v_color.rgb * (s.r * v_color.a), s.g * v_color.a);
        return;
    }
    frag_color = vec4(s.rgb * v_color.rgb * v_color.a, s.a * v_color.a);
}
"#;

    enum GlesError {
        SurfaceLost,
        Fatal,
    }

    struct EglRuntime {
        display: EGLDisplay,
        config: EGLConfig,
        native_visual_id: EGLint,
        context: EGLContext,
        presentation_time_fn: Option<EglPresentationTimeAndroidFn>,
    }

    struct AtlasArray {
        texture: GLuint,
        width_px: u32,
        height_px: u32,
        layer_count: u32,
    }

    struct GlState {
        program: GLuint,
        viewport_loc: GLint,
        atlas_format_loc: GLint,
        vao: GLuint,
        instance_vbo: GLuint,
        last_base_instance: Option<u32>,
        read_fbo: GLuint,
        draw_fbo: GLuint,
        arrays: [Option<AtlasArray>; 2],
        max_texture_size: u32,
        max_array_layers: u32,
    }

    impl GlState {
        fn create() -> Result<Self, GlesError> {
            unsafe {
                // MaskStrokeRg8 为 2 字节/像素，奇数宽度行非 4 字节对齐，必须使用 1 字节解包对齐。
                ffi::glPixelStorei(ffi::GL_UNPACK_ALIGNMENT, 1);
                ffi::glDisable(ffi::GL_DEPTH_TEST);
                ffi::glDisable(ffi::GL_CULL_FACE);
                ffi::glDisable(ffi::GL_SCISSOR_TEST);
                ffi::glColorMask(ffi::GL_TRUE, ffi::GL_TRUE, ffi::GL_TRUE, ffi::GL_TRUE);
                ffi::glEnable(ffi::GL_BLEND);
                ffi::glBlendFunc(ffi::GL_ONE, ffi::GL_ONE_MINUS_SRC_ALPHA);
            }
            let (program, viewport_loc, atlas_format_loc) = build_program()?;
            let (mut vao, mut instance_vbo) = (0, 0);
            let mut fbos = [0 as GLuint; 2];
            let (mut max_tex, mut max_layers) = (2048 as GLint, 256 as GLint);
            unsafe {
                ffi::glGenVertexArrays(1, &mut vao);
                ffi::glGenBuffers(1, &mut instance_vbo);
                ffi::glGenFramebuffers(2, fbos.as_mut_ptr());
                ffi::glGetIntegerv(ffi::GL_MAX_TEXTURE_SIZE, &mut max_tex);
                ffi::glGetIntegerv(ffi::GL_MAX_ARRAY_TEXTURE_LAYERS, &mut max_layers);
                ffi::glBindVertexArray(vao);
                ffi::glBindBuffer(ffi::GL_ARRAY_BUFFER, instance_vbo);
                for loc in 0..6 {
                    ffi::glEnableVertexAttribArray(loc);
                    ffi::glVertexAttribDivisor(loc, 1);
                }
                bind_instance_attribs(0);
            }
            Ok(Self {
                program,
                viewport_loc,
                atlas_format_loc,
                vao,
                instance_vbo,
                last_base_instance: Some(0),
                read_fbo: fbos[0],
                draw_fbo: fbos[1],
                arrays: [None, None],
                max_texture_size: max_tex.max(256) as u32,
                max_array_layers: max_layers.max(1) as u32,
            })
        }

        fn upload_pages(&mut self, pages: &[AtlasPageSnapshot]) -> Result<(), GlesError> {
            if pages.is_empty() {
                return Ok(());
            }
            let mut needed_layers = [0u32; 2];
            let mut needed_extent = [(0u32, 0u32); 2];
            for page in pages {
                let idx = format_idx(page.format);
                if page.width_px == 0 || page.height_px == 0 {
                    return Err(GlesError::Fatal);
                }
                if needed_extent[idx] != (0, 0)
                    && needed_extent[idx] != (page.width_px, page.height_px)
                {
                    return Err(GlesError::Fatal);
                }
                needed_layers[idx] = needed_layers[idx].max(page.layer.saturating_add(1));
                needed_extent[idx] = (page.width_px, page.height_px);
            }
            for (idx, format) in [
                AtlasPixelFormat::Rgba8Premul,
                AtlasPixelFormat::MaskStrokeRg8,
            ]
            .into_iter()
            .enumerate()
            {
                let req = needed_layers[idx];
                if req == 0 {
                    continue;
                }
                let (w, h) = needed_extent[idx];
                if w > self.max_texture_size || h > self.max_texture_size {
                    return Err(GlesError::Fatal);
                }
                if let Some(existing) = &self.arrays[idx] {
                    if existing.width_px != w || existing.height_px != h {
                        // 图集单页尺寸变更时回退走上下文重置，触发上层全量重传图集。
                        return Err(GlesError::Fatal);
                    }
                    if existing.layer_count >= req {
                        continue;
                    }
                }
                let layers = target_array_layers(format, req, self.max_array_layers)
                    .ok_or(GlesError::Fatal)?;
                let next = create_atlas_array(format, w, h, layers)?;
                if let Some(old) = self.arrays[idx].take() {
                    self.blit_layers(old.texture, next.texture, w, h, old.layer_count.min(req))?;
                    unsafe { ffi::glDeleteTextures(1, &old.texture) };
                }
                self.arrays[idx] = Some(next);
            }
            for page in pages {
                let Some(array) = &self.arrays[format_idx(page.format)] else {
                    continue;
                };
                if page.layer >= array.layer_count {
                    return Err(GlesError::Fatal);
                }
                if page.clear_layer {
                    self.clear_layer(array.texture, page.layer)?;
                }
                if !page.uploads.is_empty() {
                    let gl_fmt = match page.format {
                        AtlasPixelFormat::Rgba8Premul => ffi::GL_RGBA,
                        AtlasPixelFormat::MaskStrokeRg8 => ffi::GL_RG,
                    };
                    unsafe {
                        ffi::glActiveTexture(ffi::GL_TEXTURE0);
                        ffi::glBindTexture(ffi::GL_TEXTURE_2D_ARRAY, array.texture);
                    }
                    for r in &page.uploads {
                        if r.width_px == 0 || r.height_px == 0 {
                            continue;
                        }
                        if !is_valid_upload_rect(r, page.format, array.width_px, array.height_px) {
                            return Err(GlesError::Fatal);
                        }
                        unsafe {
                            ffi::glTexSubImage3D(
                                ffi::GL_TEXTURE_2D_ARRAY,
                                0,
                                r.x_px as GLint,
                                r.y_px as GLint,
                                page.layer as GLint,
                                r.width_px as GLsizei,
                                r.height_px as GLsizei,
                                1,
                                gl_fmt,
                                ffi::GL_UNSIGNED_BYTE,
                                r.pixels.as_ptr().cast(),
                            );
                        }
                    }
                }
            }
            Ok(())
        }

        fn clear_layer(&self, texture: GLuint, layer: u32) -> Result<(), GlesError> {
            let ok = unsafe {
                ffi::glBindFramebuffer(ffi::GL_DRAW_FRAMEBUFFER, self.draw_fbo);
                ffi::glFramebufferTextureLayer(
                    ffi::GL_DRAW_FRAMEBUFFER,
                    ffi::GL_COLOR_ATTACHMENT0,
                    texture,
                    0,
                    layer as GLint,
                );
                let complete =
                    ffi::glCheckFramebufferStatus(ffi::GL_DRAW_FRAMEBUFFER) == ffi::GL_FRAMEBUFFER_COMPLETE;
                if complete {
                    ffi::glClearColor(0.0, 0.0, 0.0, 0.0);
                    ffi::glClear(ffi::GL_COLOR_BUFFER_BIT);
                }
                ffi::glFramebufferTextureLayer(ffi::GL_DRAW_FRAMEBUFFER, ffi::GL_COLOR_ATTACHMENT0, 0, 0, 0);
                ffi::glBindFramebuffer(ffi::GL_FRAMEBUFFER, 0);
                complete
            };
            if ok { Ok(()) } else { Err(GlesError::Fatal) }
        }

        fn blit_layers(
            &self,
            src: GLuint,
            dst: GLuint,
            w: u32,
            h: u32,
            layers: u32,
        ) -> Result<(), GlesError> {
            let mut ok = true;
            unsafe {
                ffi::glBindFramebuffer(ffi::GL_READ_FRAMEBUFFER, self.read_fbo);
                ffi::glBindFramebuffer(ffi::GL_DRAW_FRAMEBUFFER, self.draw_fbo);
                for layer in 0..layers {
                    ffi::glFramebufferTextureLayer(
                        ffi::GL_READ_FRAMEBUFFER,
                        ffi::GL_COLOR_ATTACHMENT0,
                        src,
                        0,
                        layer as GLint,
                    );
                    ffi::glFramebufferTextureLayer(
                        ffi::GL_DRAW_FRAMEBUFFER,
                        ffi::GL_COLOR_ATTACHMENT0,
                        dst,
                        0,
                        layer as GLint,
                    );
                    if ffi::glCheckFramebufferStatus(ffi::GL_READ_FRAMEBUFFER)
                        != ffi::GL_FRAMEBUFFER_COMPLETE
                        || ffi::glCheckFramebufferStatus(ffi::GL_DRAW_FRAMEBUFFER)
                            != ffi::GL_FRAMEBUFFER_COMPLETE
                    {
                        ok = false;
                        break;
                    }
                    ffi::glBlitFramebuffer(
                        0,
                        0,
                        w as GLint,
                        h as GLint,
                        0,
                        0,
                        w as GLint,
                        h as GLint,
                        ffi::GL_COLOR_BUFFER_BIT,
                        ffi::GL_NEAREST,
                    );
                }
                ffi::glFramebufferTextureLayer(ffi::GL_READ_FRAMEBUFFER, ffi::GL_COLOR_ATTACHMENT0, 0, 0, 0);
                ffi::glFramebufferTextureLayer(ffi::GL_DRAW_FRAMEBUFFER, ffi::GL_COLOR_ATTACHMENT0, 0, 0, 0);
                ffi::glBindFramebuffer(ffi::GL_FRAMEBUFFER, 0);
            }
            if ok { Ok(()) } else { Err(GlesError::Fatal) }
        }

        fn draw(&mut self, packet: &RenderPacket, w: u32, h: u32) -> Result<(), GlesError> {
            self.upload_pages(&packet.atlas_pages)?;
            unsafe {
                ffi::glViewport(0, 0, w as GLsizei, h as GLsizei);
                ffi::glClearColor(0.0, 0.0, 0.0, 0.0);
                ffi::glClear(ffi::GL_COLOR_BUFFER_BIT);
            }
            if packet.batches.is_empty() || packet.instances.is_empty() {
                return Ok(());
            }
            let bytes = GlyphInstance::as_byte_slice(&packet.instances);
            unsafe {
                ffi::glUseProgram(self.program);
                ffi::glUniform2f(self.viewport_loc, w as f32, h as f32);
                ffi::glBindVertexArray(self.vao);
                ffi::glBindBuffer(ffi::GL_ARRAY_BUFFER, self.instance_vbo);
                ffi::glBufferData(
                    ffi::GL_ARRAY_BUFFER,
                    bytes.len() as GLsizeiptr,
                    bytes.as_ptr().cast(),
                    ffi::GL_STREAM_DRAW,
                );
                ffi::glActiveTexture(ffi::GL_TEXTURE0);
            }
            for batch in &packet.batches {
                if batch.instance_count == 0 {
                    continue;
                }
                let fmt = format_idx(batch.atlas_format);
                let Some(array) = &self.arrays[fmt] else {
                    continue;
                };
                unsafe {
                    if self.last_base_instance != Some(batch.start_instance) {
                        bind_instance_attribs(batch.start_instance);
                        self.last_base_instance = Some(batch.start_instance);
                    }
                    ffi::glBindTexture(ffi::GL_TEXTURE_2D_ARRAY, array.texture);
                    ffi::glUniform1i(self.atlas_format_loc, fmt as GLint);
                    ffi::glDrawArraysInstanced(
                        ffi::GL_TRIANGLE_STRIP,
                        0,
                        4,
                        batch.instance_count as GLsizei,
                    );
                }
            }
            Ok(())
        }

        fn destroy(&mut self) {
            for slot in &mut self.arrays {
                if let Some(a) = slot.take() {
                    unsafe { ffi::glDeleteTextures(1, &a.texture) };
                }
            }
            unsafe {
                let fbos = [self.read_fbo, self.draw_fbo];
                ffi::glDeleteFramebuffers(2, fbos.as_ptr());
                ffi::glDeleteBuffers(1, &self.instance_vbo);
                ffi::glDeleteVertexArrays(1, &self.vao);
                ffi::glDeleteProgram(self.program);
            }
        }
    }

    pub struct GlesBackend {
        bound_surface: Option<*mut c_void>,
        runtime: Option<EglRuntime>,
        egl_surface: EGLSurface,
        gl: Option<GlState>,
        desired_extent: Option<(u32, u32)>,
        surface_extent: Option<(u32, u32)>,
        atlas_reset_required: bool,
        surface_has_content: bool,
        has_presented_since_rebuild: bool,
    }

    impl GlesBackend {
        pub fn new() -> Self {
            Self {
                bound_surface: None,
                runtime: None,
                egl_surface: ffi::EGL_NO_SURFACE,
                gl: None,
                desired_extent: None,
                surface_extent: None,
                atlas_reset_required: false,
                surface_has_content: false,
                has_presented_since_rebuild: false,
            }
        }

        /// # Safety
        /// `window` 必须是指向有效 `ANativeWindow` 的非空指针，且在调用 `unbind_android_surface`
        /// 或 `GlesBackend` 销毁前保持存活；仅允许在渲染线程调用。
        pub unsafe fn bind_android_surface(&mut self, window: *mut c_void) {
            if self.bound_surface == Some(window) {
                return;
            }
            self.unbind_android_surface();
            self.bound_surface = Some(window);
        }

        pub fn unbind_android_surface(&mut self) {
            self.destroy_egl_surface();
            self.bound_surface = None;
            self.desired_extent = None;
            self.surface_extent = None;
            self.surface_has_content = false;
            self.has_presented_since_rebuild = false;
        }

        pub fn has_bound_surface(&self) -> bool {
            self.bound_surface.is_some()
        }

        pub fn has_surface(&self) -> bool {
            self.runtime.is_some()
                && !self.egl_surface.is_null()
                && self.gl.is_some()
                && self.surface_extent.is_some()
        }

        pub fn surface_extent(&self) -> Option<(u32, u32)> {
            self.surface_extent
        }

        pub fn has_surface_content(&self) -> bool {
            self.surface_has_content
        }

        pub fn has_presented_since_rebuild(&self) -> bool {
            self.has_presented_since_rebuild
        }

        pub fn take_atlas_reset_required(&mut self) -> bool {
            std::mem::take(&mut self.atlas_reset_required)
        }

        pub fn ensure_runtime(&mut self) -> Result<(), ()> {
            self.ensure_runtime_inner().map_err(|_| ())
        }

        fn ensure_runtime_inner(&mut self) -> Result<(), GlesError> {
            let Some(window) = self.bound_surface else {
                return Ok(());
            };
            if self.runtime.is_none() {
                self.runtime = Some(create_egl_runtime()?);
            }
            if self.egl_surface.is_null() {
                let runtime = self.runtime.as_ref().expect("EGL runtime initialized");
                let surface = create_egl_surface(runtime, window)?;
                if unsafe { ffi::eglMakeCurrent(runtime.display, surface, surface, runtime.context) }
                    == ffi::EGL_FALSE
                {
                    let err = unsafe { ffi::eglGetError() };
                    unsafe { ffi::eglDestroySurface(runtime.display, surface) };
                    if err == ffi::EGL_CONTEXT_LOST {
                        self.reset_context();
                    }
                    return Err(GlesError::Fatal);
                }
                // 渲染节奏已由 AChoreographer + FramePacer 控制，设 0 避免 eglSwapBuffers 阻塞命令循环与 VSync 节拍。
                unsafe { ffi::eglSwapInterval(runtime.display, 0) };
                self.egl_surface = surface;
            }
            if self.gl.is_none() {
                self.gl = Some(GlState::create()?);
            }
            Ok(())
        }

        pub fn ensure_surface(&mut self, width_px: u32, height_px: u32) -> Result<(), ()> {
            let extent = (width_px.max(1), height_px.max(1));
            self.desired_extent = Some(extent);
            self.ensure_runtime_inner().map_err(|_| ())?;
            if self.egl_surface.is_null() {
                return Err(());
            }
            self.surface_extent = Some(extent);
            self.surface_has_content = false;
            self.has_presented_since_rebuild = false;
            Ok(())
        }

        pub fn render_frame_with_present_time(
            &mut self,
            packet: &RenderPacket,
            content_changed: bool,
            desired_present_time_ns: u64,
        ) -> Result<GlesRenderOutcome, ()> {
            match self.try_render(packet, content_changed, desired_present_time_ns) {
                Ok(outcome) => Ok(outcome),
                Err(GlesError::SurfaceLost) if self.runtime.is_some() => {
                    self.destroy_egl_surface();
                    self.surface_has_content = false;
                    self.has_presented_since_rebuild = false;
                    Err(())
                }
                Err(_) => {
                    self.reset_context();
                    Err(())
                }
            }
        }

        fn try_render(
            &mut self,
            packet: &RenderPacket,
            content_changed: bool,
            desired_present_time_ns: u64,
        ) -> Result<GlesRenderOutcome, GlesError> {
            if !self.has_surface() && self.bound_surface.is_some() {
                let (w, h) = self.desired_extent.unwrap_or((
                    packet.viewport_width_px.max(1.0) as u32,
                    packet.viewport_height_px.max(1.0) as u32,
                ));
                self.ensure_surface(w, h).map_err(|()| GlesError::Fatal)?;
            }
            let is_empty = packet.instances.is_empty();
            if self.has_surface()
                && self.has_presented_since_rebuild
                && packet.atlas_pages.is_empty()
                && ((is_empty && !self.surface_has_content)
                    || (!is_empty && self.surface_has_content && !content_changed))
            {
                return Ok(GlesRenderOutcome::SkippedIdle);
            }
            let runtime = self.runtime.as_ref().ok_or(GlesError::Fatal)?;
            if self.egl_surface.is_null() {
                return Err(GlesError::SurfaceLost);
            }
            let (w, h) = query_surface_extent(runtime.display, self.egl_surface)
                .or(self.desired_extent)
                .unwrap_or((
                    packet.viewport_width_px.max(1.0) as u32,
                    packet.viewport_height_px.max(1.0) as u32,
                ));
            self.surface_extent = Some((w, h));
            self.gl.as_mut().ok_or(GlesError::Fatal)?.draw(packet, w, h)?;

            if desired_present_time_ns > 0 {
                if let Some(set_time) = runtime.presentation_time_fn {
                    unsafe {
                        set_time(runtime.display, self.egl_surface, desired_present_time_ns as i64);
                    }
                }
            }
            if unsafe { ffi::eglSwapBuffers(runtime.display, self.egl_surface) } == ffi::EGL_FALSE {
                return Err(match unsafe { ffi::eglGetError() } {
                    ffi::EGL_BAD_SURFACE | ffi::EGL_BAD_NATIVE_WINDOW | ffi::EGL_BAD_ALLOC => {
                        GlesError::SurfaceLost
                    }
                    _ => GlesError::Fatal,
                });
            }
            self.has_presented_since_rebuild = true;
            self.surface_has_content = !packet.instances.is_empty();
            Ok(GlesRenderOutcome::PresentQueued)
        }

        fn reset_context(&mut self) {
            let (surface, extent) = (self.bound_surface, self.desired_extent);
            self.destroy_all_egl();
            self.bound_surface = surface;
            self.desired_extent = extent;
            self.surface_extent = None;
            self.surface_has_content = false;
            self.has_presented_since_rebuild = false;
            self.atlas_reset_required = true;
        }

        fn destroy_egl_surface(&mut self) {
            if let Some(runtime) = self.runtime.as_ref() {
                if !self.egl_surface.is_null() {
                    unsafe {
                        ffi::eglMakeCurrent(
                            runtime.display,
                            ffi::EGL_NO_SURFACE,
                            ffi::EGL_NO_SURFACE,
                            ffi::EGL_NO_CONTEXT,
                        );
                        ffi::eglDestroySurface(runtime.display, self.egl_surface);
                    }
                    self.egl_surface = ffi::EGL_NO_SURFACE;
                }
            }
        }

        fn destroy_all_egl(&mut self) {
            let Some(runtime) = self.runtime.take() else {
                self.gl = None;
                self.egl_surface = ffi::EGL_NO_SURFACE;
                return;
            };
            if !self.egl_surface.is_null() {
                if let Some(mut gl) = self.gl.take() {
                    gl.destroy();
                }
                unsafe {
                    ffi::eglMakeCurrent(
                        runtime.display,
                        ffi::EGL_NO_SURFACE,
                        ffi::EGL_NO_SURFACE,
                        ffi::EGL_NO_CONTEXT,
                    );
                    ffi::eglDestroySurface(runtime.display, self.egl_surface);
                }
                self.egl_surface = ffi::EGL_NO_SURFACE;
            } else {
                // EGLSurface 已先销毁时，销毁非共享 EGLContext 会自动回收所属 GL 对象。
                self.gl = None;
                unsafe {
                    ffi::eglMakeCurrent(
                        runtime.display,
                        ffi::EGL_NO_SURFACE,
                        ffi::EGL_NO_SURFACE,
                        ffi::EGL_NO_CONTEXT,
                    );
                }
            }
            unsafe {
                ffi::eglDestroyContext(runtime.display, runtime.context);
                ffi::eglTerminate(runtime.display);
                ffi::eglReleaseThread();
            }
        }
    }

    impl Default for GlesBackend {
        fn default() -> Self {
            Self::new()
        }
    }

    impl Drop for GlesBackend {
        fn drop(&mut self) {
            self.destroy_all_egl();
            self.bound_surface = None;
        }
    }

    const fn format_idx(format: AtlasPixelFormat) -> usize {
        match format {
            AtlasPixelFormat::Rgba8Premul => 0,
            AtlasPixelFormat::MaskStrokeRg8 => 1,
        }
    }

    unsafe fn bind_instance_attribs(base_instance: u32) {
        let stride = size_of::<GlyphInstance>() as GLsizei;
        let base = (base_instance as usize) * size_of::<GlyphInstance>();
        ffi::glVertexAttribPointer(0, 2, ffi::GL_FLOAT, ffi::GL_FALSE, stride, (base + offset_of!(GlyphInstance, pos_min)) as *const _);
        ffi::glVertexAttribPointer(1, 2, ffi::GL_FLOAT, ffi::GL_FALSE, stride, (base + offset_of!(GlyphInstance, pos_max)) as *const _);
        ffi::glVertexAttribPointer(2, 2, ffi::GL_FLOAT, ffi::GL_FALSE, stride, (base + offset_of!(GlyphInstance, uv_min)) as *const _);
        ffi::glVertexAttribPointer(3, 2, ffi::GL_FLOAT, ffi::GL_FALSE, stride, (base + offset_of!(GlyphInstance, uv_max)) as *const _);
        ffi::glVertexAttribPointer(4, 4, ffi::GL_UNSIGNED_BYTE, ffi::GL_TRUE, stride, (base + offset_of!(GlyphInstance, color_rgba8)) as *const _);
        ffi::glVertexAttribIPointer(5, 1, ffi::GL_UNSIGNED_INT, stride, (base + offset_of!(GlyphInstance, atlas_layer)) as *const _);
    }

    fn build_program() -> Result<(GLuint, GLint, GLint), GlesError> {
        let vert = compile_shader(ffi::GL_VERTEX_SHADER, VERT_SRC)?;
        let frag = compile_shader(ffi::GL_FRAGMENT_SHADER, FRAG_SRC).inspect_err(|_| unsafe {
            ffi::glDeleteShader(vert);
        })?;
        let program = unsafe { ffi::glCreateProgram() };
        let mut linked = 0 as GLint;
        unsafe {
            ffi::glAttachShader(program, vert);
            ffi::glAttachShader(program, frag);
            ffi::glLinkProgram(program);
            ffi::glDeleteShader(vert);
            ffi::glDeleteShader(frag);
            ffi::glGetProgramiv(program, ffi::GL_LINK_STATUS, &mut linked);
        }
        if program == 0 || linked == 0 {
            if program != 0 {
                unsafe { ffi::glDeleteProgram(program) };
            }
            return Err(GlesError::Fatal);
        }
        let vp = unsafe { ffi::glGetUniformLocation(program, c"u_viewport".as_ptr()) };
        let fmt = unsafe { ffi::glGetUniformLocation(program, c"u_atlas_format".as_ptr()) };
        let tex = unsafe { ffi::glGetUniformLocation(program, c"u_atlas_texture".as_ptr()) };
        if vp < 0 || fmt < 0 || tex < 0 {
            unsafe { ffi::glDeleteProgram(program) };
            return Err(GlesError::Fatal);
        }
        unsafe {
            ffi::glUseProgram(program);
            ffi::glUniform1i(tex, 0);
        }
        Ok((program, vp, fmt))
    }

    fn compile_shader(ty: GLenum, src: &str) -> Result<GLuint, GlesError> {
        let shader = unsafe { ffi::glCreateShader(ty) };
        if shader == 0 {
            return Err(GlesError::Fatal);
        }
        let (ptr, len) = (src.as_ptr().cast::<GLchar>(), src.len() as GLint);
        let mut ok = 0 as GLint;
        unsafe {
            ffi::glShaderSource(shader, 1, &ptr, &len);
            ffi::glCompileShader(shader);
            ffi::glGetShaderiv(shader, ffi::GL_COMPILE_STATUS, &mut ok);
        }
        if ok == 0 {
            unsafe { ffi::glDeleteShader(shader) };
            return Err(GlesError::Fatal);
        }
        Ok(shader)
    }

    fn create_atlas_array(
        format: AtlasPixelFormat,
        w: u32,
        h: u32,
        layers: u32,
    ) -> Result<AtlasArray, GlesError> {
        let internal = match format {
            AtlasPixelFormat::Rgba8Premul => ffi::GL_RGBA8,
            AtlasPixelFormat::MaskStrokeRg8 => ffi::GL_RG8,
        };
        let mut texture = 0 as GLuint;
        let err = unsafe {
            let _ = ffi::glGetError();
            ffi::glGenTextures(1, &mut texture);
            ffi::glActiveTexture(ffi::GL_TEXTURE0);
            ffi::glBindTexture(ffi::GL_TEXTURE_2D_ARRAY, texture);
            ffi::glTexParameteri(ffi::GL_TEXTURE_2D_ARRAY, ffi::GL_TEXTURE_MIN_FILTER, ffi::GL_LINEAR);
            ffi::glTexParameteri(ffi::GL_TEXTURE_2D_ARRAY, ffi::GL_TEXTURE_MAG_FILTER, ffi::GL_LINEAR);
            ffi::glTexParameteri(ffi::GL_TEXTURE_2D_ARRAY, ffi::GL_TEXTURE_WRAP_S, ffi::GL_CLAMP_TO_EDGE);
            ffi::glTexParameteri(ffi::GL_TEXTURE_2D_ARRAY, ffi::GL_TEXTURE_WRAP_T, ffi::GL_CLAMP_TO_EDGE);
            ffi::glTexParameteri(ffi::GL_TEXTURE_2D_ARRAY, ffi::GL_TEXTURE_MAX_LEVEL, 0);
            ffi::glTexStorage3D(ffi::GL_TEXTURE_2D_ARRAY, 1, internal, w as GLsizei, h as GLsizei, layers as GLsizei);
            ffi::glGetError()
        };
        if err != ffi::GL_NO_ERROR {
            unsafe { ffi::glDeleteTextures(1, &texture) };
            return Err(GlesError::Fatal);
        }
        Ok(AtlasArray {
            texture,
            width_px: w,
            height_px: h,
            layer_count: layers,
        })
    }

    fn create_egl_runtime() -> Result<EglRuntime, GlesError> {
        let display = unsafe { ffi::eglGetDisplay(ffi::EGL_DEFAULT_DISPLAY) };
        if display.is_null() {
            return Err(GlesError::Fatal);
        }
        let (mut major, mut minor) = (0, 0);
        if unsafe { ffi::eglInitialize(display, &mut major, &mut minor) } == ffi::EGL_FALSE {
            return Err(GlesError::Fatal);
        }
        if unsafe { ffi::eglBindAPI(ffi::EGL_OPENGL_ES_API) } == ffi::EGL_FALSE {
            unsafe { ffi::eglTerminate(display) };
            return Err(GlesError::Fatal);
        }
        let Some((config, visual_id)) = choose_rgba8888_config(display) else {
            unsafe { ffi::eglTerminate(display) };
            return Err(GlesError::Fatal);
        };
        let ctx_attribs = [ffi::EGL_CONTEXT_CLIENT_VERSION, 3, ffi::EGL_NONE];
        let context = unsafe {
            ffi::eglCreateContext(display, config, ffi::EGL_NO_CONTEXT, ctx_attribs.as_ptr())
        };
        if context.is_null() {
            unsafe { ffi::eglTerminate(display) };
            return Err(GlesError::Fatal);
        }
        Ok(EglRuntime {
            display,
            config,
            native_visual_id: visual_id,
            context,
            presentation_time_fn: resolve_presentation_time_fn(display),
        })
    }

    fn choose_rgba8888_config(display: EGLDisplay) -> Option<(EGLConfig, EGLint)> {
        let attribs = [
            ffi::EGL_SURFACE_TYPE, ffi::EGL_WINDOW_BIT,
            ffi::EGL_RENDERABLE_TYPE, ffi::EGL_OPENGL_ES3_BIT,
            ffi::EGL_RED_SIZE, 8,
            ffi::EGL_GREEN_SIZE, 8,
            ffi::EGL_BLUE_SIZE, 8,
            ffi::EGL_ALPHA_SIZE, 8,
            ffi::EGL_DEPTH_SIZE, 0,
            ffi::EGL_STENCIL_SIZE, 0,
            ffi::EGL_SAMPLE_BUFFERS, 0,
            ffi::EGL_SAMPLES, 0,
            ffi::EGL_NONE,
        ];
        let mut total = 0 as EGLint;
        if unsafe {
            ffi::eglChooseConfig(display, attribs.as_ptr(), ptr::null_mut(), 0, &mut total)
        } == ffi::EGL_FALSE
            || total <= 0
        {
            return None;
        }
        let mut configs = vec![ptr::null_mut(); total as usize];
        let mut count = 0 as EGLint;
        if unsafe {
            ffi::eglChooseConfig(
                display,
                attribs.as_ptr(),
                configs.as_mut_ptr(),
                total,
                &mut count,
            )
        } == ffi::EGL_FALSE
            || count <= 0
        {
            return None;
        }
        let attr = |cfg, name| {
            let mut val = 0 as EGLint;
            unsafe { ffi::eglGetConfigAttrib(display, cfg, name, &mut val) };
            val
        };
        configs
            .into_iter()
            .take(count as usize)
            .enumerate()
            .filter(|&(_, c)| {
                attr(c, ffi::EGL_RED_SIZE) == 8
                    && attr(c, ffi::EGL_GREEN_SIZE) == 8
                    && attr(c, ffi::EGL_BLUE_SIZE) == 8
                    && attr(c, ffi::EGL_ALPHA_SIZE) == 8
            })
            .max_by_key(|&(idx, c)| {
                let mut score = 0i32;
                // 2D 弹幕叠加层禁用 MSAA；平局时按 Reverse(idx) 保留 eglChooseConfig 默认最靠前的配置。
                if attr(c, ffi::EGL_SAMPLE_BUFFERS) == 0 && attr(c, ffi::EGL_SAMPLES) == 0 {
                    score += 200;
                }
                if attr(c, ffi::EGL_CONFIG_CAVEAT) == ffi::EGL_NONE {
                    score += 100;
                }
                if attr(c, ffi::EGL_NATIVE_VISUAL_ID) == ffi::WINDOW_FORMAT_RGBA_8888 {
                    score += 50;
                }
                if attr(c, ffi::EGL_DEPTH_SIZE) == 0 && attr(c, ffi::EGL_STENCIL_SIZE) == 0 {
                    score += 10;
                }
                (score, Reverse(idx))
            })
            .map(|(_, c)| (c, attr(c, ffi::EGL_NATIVE_VISUAL_ID)))
    }

    fn create_egl_surface(runtime: &EglRuntime, window: *mut c_void) -> Result<EGLSurface, GlesError> {
        if window.is_null() {
            return Err(GlesError::SurfaceLost);
        }
        if runtime.native_visual_id != 0 {
            unsafe {
                ffi::ANativeWindow_setBuffersGeometry(window, 0, 0, runtime.native_visual_id);
            }
        }
        let surface =
            unsafe { ffi::eglCreateWindowSurface(runtime.display, runtime.config, window, ptr::null()) };
        if surface.is_null() {
            Err(GlesError::SurfaceLost)
        } else {
            Ok(surface)
        }
    }

    fn query_surface_extent(display: EGLDisplay, surface: EGLSurface) -> Option<(u32, u32)> {
        let (mut w, mut h) = (0, 0);
        let ok_w = unsafe { ffi::eglQuerySurface(display, surface, ffi::EGL_WIDTH, &mut w) };
        let ok_h = unsafe { ffi::eglQuerySurface(display, surface, ffi::EGL_HEIGHT, &mut h) };
        if ok_w != ffi::EGL_FALSE && ok_h != ffi::EGL_FALSE && w > 0 && h > 0 {
            Some((w as u32, h as u32))
        } else {
            None
        }
    }

    fn resolve_presentation_time_fn(display: EGLDisplay) -> Option<EglPresentationTimeAndroidFn> {
        let ptr = unsafe { ffi::eglQueryString(display, ffi::EGL_EXTENSIONS) };
        if ptr.is_null() {
            return None;
        }
        let exts = unsafe { CStr::from_ptr(ptr) }.to_string_lossy();
        if !has_egl_extension(&exts, "EGL_ANDROID_presentation_time") {
            return None;
        }
        let proc = unsafe { ffi::eglGetProcAddress(c"eglPresentationTimeANDROID".as_ptr()) };
        (!proc.is_null()).then(|| unsafe {
            std::mem::transmute::<*const c_void, EglPresentationTimeAndroidFn>(proc)
        })
    }
}

#[cfg(target_os = "android")]
pub use android::GlesBackend;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_exact_egl_extension_tokens() {
        assert!(has_egl_extension(
            "EGL_KHR_image EGL_ANDROID_presentation_time",
            "EGL_ANDROID_presentation_time"
        ));
        assert!(!has_egl_extension(
            "EGL_ANDROID_presentation_time_ext",
            "EGL_ANDROID_presentation_time"
        ));
    }

    #[test]
    fn computes_bounded_power_of_two_array_layers() {
        assert_eq!(target_array_layers(AtlasPixelFormat::MaskStrokeRg8, 1, 256), Some(4));
        assert_eq!(target_array_layers(AtlasPixelFormat::Rgba8Premul, 1, 256), Some(1));
        assert_eq!(target_array_layers(AtlasPixelFormat::MaskStrokeRg8, 5, 6), Some(6));
        assert_eq!(target_array_layers(AtlasPixelFormat::MaskStrokeRg8, 7, 6), None);
    }

    #[test]
    fn validates_upload_rect_bounds_and_pixel_len() {
        let ok = AtlasUploadRect {
            x_px: 10,
            y_px: 20,
            width_px: 8,
            height_px: 4,
            pixels: vec![0u8; 8 * 4 * 2].into(),
        };
        assert!(is_valid_upload_rect(&ok, AtlasPixelFormat::MaskStrokeRg8, 64, 64));
        assert!(!is_valid_upload_rect(&ok, AtlasPixelFormat::Rgba8Premul, 64, 64));
        assert!(!is_valid_upload_rect(&ok, AtlasPixelFormat::MaskStrokeRg8, 17, 64));

        let overflow = AtlasUploadRect {
            x_px: u32::MAX,
            y_px: 0,
            width_px: 2,
            height_px: 1,
            pixels: vec![0u8; 8].into(),
        };
        assert!(!is_valid_upload_rect(&overflow, AtlasPixelFormat::Rgba8Premul, 64, 64));
    }
}
