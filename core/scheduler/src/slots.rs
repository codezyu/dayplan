use crate::model::*;
use std::collections::HashSet;
pub(crate) struct Slots<'a> {
    pub(crate) plan: Plan,
    pub(crate) req: &'a Request,
    pub(crate) eligible: HashSet<String>,
}
impl Slots<'_> {
    pub(crate) fn place(&mut self, mut slot: Block) {
        slot.ids.retain(|id| self.eligible.contains(id.as_str()));
        let i = self.plan.items.partition_point(|b| b.start < slot.start);
        self.plan.items.insert(i, slot);
    }
    pub(crate) fn pin(&mut self, slot: Block) {
        if let Some(collision) = self
            .plan
            .items
            .iter()
            .find(|b| b.end > slot.start && b.start < slot.end)
        {
            let overlap = collision.end.min(slot.end) - collision.start.max(slot.start);
            self.plan.issues.push(format!(
                "「{}」与{}重叠 {} 分钟。",
                slot.title, collision.title, overlap
            ));
        } else {
            self.place(slot)
        }
    }
    pub(crate) fn spaces(&self, a: Minute, b: Minute) -> Vec<(Minute, Minute)> {
        let mut gaps = vec![];
        let mut edge = a;
        for item in &self.plan.items {
            if item.start >= b {
                break;
            }
            if item.end <= edge {
                continue;
            }
            if item.start > edge {
                gaps.push((edge, item.start));
            }
            edge = item.end;
        }
        if edge < b {
            gaps.push((edge, b));
        }
        gaps
    }
    // The block carries its preferred start and full length. When no complete gap
    // fits, optional items can shrink, but may not go below their own minimum.
    pub(crate) fn flex(&mut self, mut slot: Block, earliest: Minute, latest: Minute, min: Minute) {
        if !slot.fixed && self.req.changes.skipped.contains(&slot.id) {
            return;
        }
        let first = earliest
            .max(self.req.profile.wake)
            .max(*self.req.changes.deferred.get(&slot.id).unwrap_or(&0));
        let last = latest.min(self.req.profile.night());
        let length = slot.end - slot.start;
        let gaps = self.spaces(first, last);
        let best = gaps
            .iter()
            .copied()
            .filter(|(l, r)| r - l >= min)
            .min_by_key(|&(l, r)| {
                let duration = length.min(r - l);
                let distance = (slot.start.clamp(l, r - duration) - slot.start).abs();
                if matches!(slot.kind, Kind::Breakfast | Kind::Lunch | Kind::Dinner) {
                    (distance, length - duration)
                } else {
                    (length - duration, distance)
                }
            });
        if let Some((left, right)) = best {
            let duration = length.min(right - left);
            let preferred = slot.start;
            slot.start = slot.start.clamp(left, right - duration);
            if matches!(slot.kind, Kind::Breakfast | Kind::Lunch | Kind::Dinner) {
                slot.why = if slot.start == preferred {
                    format!("按固定作息在 {} 用餐，这段时间不计工时。", clock(preferred))
                } else if self.req.changes.deferred.contains_key(&slot.id) {
                    format!("按你的选择延后到 {}。", clock(slot.start))
                } else {
                    format!(
                        "原定 {}，为避开通勤或固定事项顺延到 {}。",
                        clock(preferred),
                        clock(slot.start)
                    )
                };
            }
            slot.end = slot.start + duration;
            self.place(slot);
        } else if slot.fixed {
            let available = gaps.iter().map(|(l, r)| r - l).max().unwrap_or(0);
            self.plan.issues.push(format!(
                "「{}」需要连续 {} 分钟，还差 {} 分钟。",
                slot.title,
                length,
                length - available
            ));
        } else if matches!(
            slot.kind,
            Kind::Breakfast | Kind::Lunch | Kind::Dinner | Kind::Wind
        ) {
            self.plan.notes.push(format!(
                "当前没有足够的{}时间，建议调整相邻安排。",
                slot.title
            ));
        }
    }
}
