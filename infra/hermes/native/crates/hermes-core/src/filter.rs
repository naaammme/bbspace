use crate::{Danmaku, DanmakuKind};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct DanmakuFilters {
    pub(crate) blocked_kinds: u8,
    pub merge_duplicates: bool,
}

impl DanmakuFilters {
    pub const fn from_bits(blocked_kind_bits: u8, merge_duplicates: bool) -> Self {
        Self {
            blocked_kinds: blocked_kind_bits & 0x0F,
            merge_duplicates,
        }
    }

    pub const fn block_kind(mut self, kind: DanmakuKind) -> Self {
        self.blocked_kinds |= kind_bit(kind);
        self
    }

    pub fn allows(&self, item: &Danmaku) -> bool {
        self.blocked_kinds & kind_bit(item.kind) == 0
    }

    pub(crate) fn relaxed_from(&self, previous: &Self) -> bool {
        (previous.blocked_kinds & !self.blocked_kinds) != 0
            || (previous.merge_duplicates && !self.merge_duplicates)
    }
}

const fn kind_bit(kind: DanmakuKind) -> u8 {
    match kind {
        DanmakuKind::ScrollRl => 1 << 0,
        DanmakuKind::ScrollLr => 1 << 1,
        DanmakuKind::Top => 1 << 2,
        DanmakuKind::Bottom => 1 << 3,
    }
}
