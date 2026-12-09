use crate::types::{AtlasPageSnapshot, AtlasPixelFormat, AtlasRegion, AtlasUploadRect};
use std::sync::Arc;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AtlasConfig {
    pub width_px: u32,
    pub height_px: u32,
    pub padding_px: u32,
    pub max_pages: usize,
}

impl Default for AtlasConfig {
    fn default() -> Self {
        Self {
            width_px: 2048,
            height_px: 1024,
            padding_px: 1,
            max_pages: 16,
        }
    }
}

impl AtlasConfig {
    pub fn normalize(&mut self) {
        self.width_px = self.width_px.clamp(1, 4_096);
        self.height_px = self.height_px.clamp(1, 4_096);
        self.padding_px = self.padding_px.min(self.width_px.min(self.height_px) / 2);
        self.max_pages = self.max_pages.min(128);
    }
}

/// 仅维护图集页的矩形排布元数据与待上传增量队列，不再常驻整页 CPU 影子像素缓冲。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AlphaAtlasPage {
    pub width_px: u32,
    pub height_px: u32,
    pub format: AtlasPixelFormat,
    pub layer: u32,
    pub stride: u32,
    revision: u64,
    generation: u64,
    last_used_epoch: u64,
    needs_clear: bool,
    pending_uploads: Vec<AtlasUploadRect>,
    cursor_x: u32,
    cursor_y: u32,
    row_height: u32,
}

impl AlphaAtlasPage {
    fn new(width_px: u32, height_px: u32, format: AtlasPixelFormat, layer: u32) -> Self {
        let stride = format.bytes_per_pixel();
        Self {
            width_px,
            height_px,
            format,
            layer,
            stride,
            revision: 0,
            generation: 1,
            last_used_epoch: 0,
            needs_clear: true,
            pending_uploads: Vec::new(),
            cursor_x: 0,
            cursor_y: 0,
            row_height: 0,
        }
    }

    pub fn generation(&self) -> u64 {
        self.generation
    }

    fn reset_as(&mut self, format: AtlasPixelFormat, layer: u32) {
        self.format = format;
        self.layer = layer;
        self.stride = format.bytes_per_pixel();
        self.revision = self.revision.saturating_add(1);
        self.generation = self.generation.saturating_add(1);
        self.needs_clear = true;
        self.pending_uploads.clear();
        self.cursor_x = 0;
        self.cursor_y = 0;
        self.row_height = 0;
    }

    fn next_placement(&self, padded_width: u32, padded_height: u32) -> Option<(u32, u32, u32)> {
        if padded_width > self.width_px || padded_height > self.height_px {
            return None;
        }
        let (x, y, row_height) = if self.cursor_x + padded_width > self.width_px {
            (0, self.cursor_y + self.row_height, 0)
        } else {
            (self.cursor_x, self.cursor_y, self.row_height)
        };
        (y + padded_height <= self.height_px).then_some((x, y, row_height))
    }

    fn try_insert(
        &mut self,
        bitmap_width: u32,
        bitmap_height: u32,
        padding_px: u32,
        pixels: Arc<[u8]>,
    ) -> Option<AtlasRegion> {
        let padded_width = bitmap_width + padding_px * 2;
        let padded_height = bitmap_height + padding_px * 2;
        let (x, y, row_height) = self.next_placement(padded_width, padded_height)?;

        let write_x = x + padding_px;
        let write_y = y + padding_px;
        self.revision = self.revision.saturating_add(1);
        self.pending_uploads.push(AtlasUploadRect {
            x_px: write_x,
            y_px: write_y,
            width_px: bitmap_width,
            height_px: bitmap_height,
            pixels,
        });

        self.cursor_x = x + padded_width;
        self.cursor_y = y;
        self.row_height = row_height.max(padded_height);

        Some(AtlasRegion {
            page_index: 0,
            layer: self.layer,
            format: self.format,
            x: write_x as u16,
            y: write_y as u16,
            width: bitmap_width as u16,
            height: bitmap_height as u16,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct AtlasInsert {
    pub region: AtlasRegion,
    pub evicted_page: Option<u16>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AlphaAtlas {
    config: AtlasConfig,
    pages: Vec<AlphaAtlasPage>,
    epoch: u64,
    frame_epoch: Option<u64>,
}

impl AlphaAtlas {
    pub fn new(mut config: AtlasConfig) -> Self {
        config.normalize();
        Self {
            pages: Vec::new(),
            config,
            epoch: 0,
            frame_epoch: None,
        }
    }

    pub fn page_extent(&self) -> (u32, u32) {
        (self.config.width_px, self.config.height_px)
    }

    pub fn pages(&self) -> &[AlphaAtlasPage] {
        &self.pages
    }

    pub fn touch_page(&mut self, page_index: u16) {
        let epoch = self.next_epoch();
        if let Some(page) = self.pages.get_mut(page_index as usize) {
            page.last_used_epoch = epoch;
        }
    }

    #[cfg(test)]
    pub fn page_generation(&self, page_index: u16) -> u64 {
        self.pages
            .get(page_index as usize)
            .map_or(0, AlphaAtlasPage::generation)
    }

    pub(crate) fn begin_frame(&mut self) {
        self.frame_epoch = Some(self.next_epoch());
    }

    pub(crate) fn end_frame(&mut self) {
        self.frame_epoch = None;
    }

    pub(crate) fn clear(&mut self) {
        self.pages.clear();
    }

    /// 阶段 1（peek）：借出全部脏页增量快照而不清空队列，GPU 真正提交成功后调用 `commit_page_upload`。
    pub fn peek_dirty_pages(&self, out: &mut Vec<AtlasPageSnapshot>) {
        out.clear();
        for page_index in 0..self.pages.len() {
            if let Some(snapshot) = self.peek_dirty_page(page_index as u16) {
                out.push(snapshot);
            }
        }
    }

    /// 阶段 1（peek）：借出单页待上传增量快照而不清空队列。
    pub fn peek_dirty_page(&self, page_index: u16) -> Option<AtlasPageSnapshot> {
        let page = self.pages.get(page_index as usize)?;
        if !page.needs_clear && page.pending_uploads.is_empty() {
            return None;
        }
        Some(AtlasPageSnapshot {
            page_index,
            layer: page.layer,
            width_px: page.width_px,
            height_px: page.height_px,
            format: page.format,
            stride: page.stride,
            revision: page.revision,
            clear_layer: page.needs_clear,
            uploads: page.pending_uploads.clone(),
        })
    }

    /// 阶段 2（commit）：仅在 GPU 提交成功后确认已上传的 revision，清除对应待上传队列。
    pub fn commit_page_upload(&mut self, page_index: u16, revision: u64) {
        if let Some(page) = self.pages.get_mut(page_index as usize) {
            if page.revision == revision {
                page.needs_clear = false;
                page.pending_uploads.clear();
            }
        }
    }

    #[cfg(test)]
    pub fn snapshot_dirty_page(&mut self, page_index: u16) -> Option<AtlasPageSnapshot> {
        let snapshot = self.peek_dirty_page(page_index)?;
        self.commit_page_upload(page_index, snapshot.revision);
        Some(snapshot)
    }

    fn allocate_layer(&self, format: AtlasPixelFormat, ignore_page: Option<usize>) -> u32 {
        let mut layer = 0u32;
        while self
            .pages
            .iter()
            .enumerate()
            .any(|(idx, page)| Some(idx) != ignore_page && page.format == format && page.layer == layer)
        {
            layer += 1;
        }
        layer
    }

    pub(crate) fn insert(
        &mut self,
        format: AtlasPixelFormat,
        bitmap_width: u32,
        bitmap_height: u32,
        pixels: Arc<[u8]>,
    ) -> Option<AtlasInsert> {
        let padded_width = bitmap_width.saturating_add(self.config.padding_px.saturating_mul(2));
        let padded_height = bitmap_height.saturating_add(self.config.padding_px.saturating_mul(2));
        if padded_width > self.config.width_px || padded_height > self.config.height_px {
            return None;
        }

        if let Some(page_index) = self.pages.iter().position(|page| {
            page.format == format && page.next_placement(padded_width, padded_height).is_some()
        }) {
            let mut region = self.pages[page_index].try_insert(
                bitmap_width,
                bitmap_height,
                self.config.padding_px,
                pixels,
            )?;
            region.page_index = page_index as u16;
            let epoch = self.next_epoch();
            self.pages[page_index].last_used_epoch = epoch;
            return Some(AtlasInsert {
                region,
                evicted_page: None,
            });
        }

        if self.pages.len() < self.config.max_pages {
            let layer = self.allocate_layer(format, None);
            let mut page = AlphaAtlasPage::new(self.config.width_px, self.config.height_px, format, layer);
            let mut region =
                page.try_insert(bitmap_width, bitmap_height, self.config.padding_px, pixels)?;
            region.page_index = self.pages.len() as u16;
            page.last_used_epoch = self.next_epoch();
            self.pages.push(page);
            return Some(AtlasInsert {
                region,
                evicted_page: None,
            });
        }

        let victim_index = self
            .pages
            .iter()
            .enumerate()
            .filter(|(_, page)| {
                self.frame_epoch
                    .is_none_or(|epoch| page.last_used_epoch < epoch)
            })
            .min_by_key(|(_, page)| page.last_used_epoch)
            .map(|(index, _)| index)?;
        let layer = if self.pages[victim_index].format == format {
            self.pages[victim_index].layer
        } else {
            self.allocate_layer(format, Some(victim_index))
        };
        self.pages[victim_index].reset_as(format, layer);
        let mut region = self.pages[victim_index].try_insert(
            bitmap_width,
            bitmap_height,
            self.config.padding_px,
            pixels,
        )?;
        region.page_index = victim_index as u16;
        self.pages[victim_index].last_used_epoch = self.next_epoch();
        Some(AtlasInsert {
            region,
            evicted_page: Some(victim_index as u16),
        })
    }

    fn next_epoch(&mut self) -> u64 {
        self.epoch = self.epoch.saturating_add(1);
        self.epoch
    }
}

#[cfg(test)]
mod tests {
    use super::{AlphaAtlas, AtlasConfig};
    use crate::AtlasPixelFormat;
    use std::sync::Arc;

    #[test]
    fn atlas_config_bounds_dimensions_and_page_count() {
        let atlas = AlphaAtlas::new(AtlasConfig {
            width_px: u32::MAX,
            height_px: u32::MAX,
            padding_px: u32::MAX,
            max_pages: usize::MAX,
        });

        assert_eq!(atlas.page_extent(), (4_096, 4_096));
        assert_eq!(atlas.config.padding_px, 2_048);
        assert_eq!(atlas.config.max_pages, 128);
    }

    #[test]
    fn wrapped_row_inserts_emit_separate_dirty_rects_and_support_two_phase_commit() {
        let mut atlas = AlphaAtlas::new(AtlasConfig {
            width_px: 64,
            height_px: 64,
            padding_px: 1,
            max_pages: 1,
        });
        let pixels: Arc<[u8]> = vec![255u8; 30 * 10 * 2].into();
        let small: Arc<[u8]> = vec![255u8; 10 * 10 * 2].into();
        assert!(atlas
            .insert(AtlasPixelFormat::MaskStrokeRg8, 30, 10, Arc::clone(&pixels))
            .is_some());
        assert!(atlas
            .insert(AtlasPixelFormat::MaskStrokeRg8, 30, 10, pixels)
            .is_some());
        assert!(atlas
            .insert(AtlasPixelFormat::MaskStrokeRg8, 10, 10, small)
            .is_some());

        let peeked = atlas.peek_dirty_page(0).expect("dirty snapshot");
        assert_eq!(peeked.uploads.len(), 3);
        assert_eq!(peeked.uploads[2].width_px, 10);
        assert_eq!(peeked.uploads[2].height_px, 10);
        // 未 commit 时重复 peek 仍保留未提交的上传队列。
        assert!(atlas.peek_dirty_page(0).is_some());

        atlas.commit_page_upload(0, peeked.revision);
        assert!(atlas.peek_dirty_page(0).is_none());
    }
}
