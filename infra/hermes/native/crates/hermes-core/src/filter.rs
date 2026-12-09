use crate::{Danmaku, DanmakuKind};

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DanmakuFilters {
    pub blocked_kinds: Vec<DanmakuKind>,
    pub blocked_keywords: Vec<String>,
    pub hide_colored: bool,
    pub merge_duplicates: bool,
}

impl DanmakuFilters {
    pub fn allows(&self, item: &Danmaku) -> bool {
        let fill = item.style.fill;
        !item.text.trim().is_empty()
            && !self.blocked_kinds.contains(&item.kind)
            && (!self.hide_colored || [fill.r, fill.g, fill.b] == [255; 3])
            && !self.blocked_keywords.iter().any(|keyword| {
                !keyword.is_empty() && item.text.contains(keyword.as_str())
            })
    }

    pub(crate) fn relaxed_from(&self, previous: &Self) -> bool {
        previous
            .blocked_kinds
            .iter()
            .any(|kind| !self.blocked_kinds.contains(kind))
            || previous
                .blocked_keywords
                .iter()
                .any(|keyword| !keyword.is_empty() && !self.blocked_keywords.contains(keyword))
            || (previous.hide_colored && !self.hide_colored)
            || (previous.merge_duplicates && !self.merge_duplicates)
    }
}
