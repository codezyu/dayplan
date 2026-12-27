//! Apply a concrete time proposed by the analysis to one future movable block.
//! The new interval can use free time and the original interval, nothing else.
use crate::model::*;

pub fn relocate(mut plan: Plan, id: &str, now: Minute, at: Minute) -> Option<Plan> {
    let index = plan.items.iter().position(|b| b.id == id)?;
    let mut item = plan.items[index].clone();
    if item.fixed
        || item.work
        || item.start < now
        || at < now
        || !matches!(item.kind, Kind::Move | Kind::Goal | Kind::Inbox)
    {
        return None;
    }
    let end = at.checked_add(item.end - item.start)?;
    let first = plan.items.first()?.start;
    let last = plan.items.last()?.end;
    if at < first
        || end > last
        || plan
            .items
            .iter()
            .any(|b| b.id != id && b.start < end && b.end > at && b.kind != Kind::Free)
    {
        return None;
    }
    // Only rebuild free intervals touched by this change. Preserve their original
    // boundaries in the elapsed part and never shorten another scheduled block.
    let original = (item.start, item.end);
    item.start = at;
    item.end = end;
    item.why = "按本次分析调整到可用时间，保留原时长。".into();
    let mut out = Vec::new();
    for (i, b) in plan.items.into_iter().enumerate() {
        if i != index && (b.kind != Kind::Free || b.end <= at || b.start >= end) {
            out.push(b);
            continue;
        }
        let (start, stop) = if i == index {
            original
        } else {
            (b.start, b.end)
        };
        for (from, to) in [(start, stop.min(at)), (start.max(end), stop)] {
            if from < to {
                out.push(
                    span(
                        format!("free-{from}"),
                        Kind::Free,
                        "自由时间",
                        from,
                        to,
                        "这段时间留给自己。",
                    )
                    .quiet(),
                )
            }
        }
    }
    out.push(item);
    out.sort_by_key(|b| b.start);
    plan.items = Vec::with_capacity(out.len());
    for block in out {
        if let Some(prev) = plan.items.last_mut() {
            if prev.end != block.start {
                return None;
            }
            if prev.kind == Kind::Free && block.kind == Kind::Free && block.start > now {
                prev.end = block.end;
                continue;
            }
        }
        plan.items.push(block)
    }
    plan.ai = true;
    Some(plan)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn plan() -> Plan {
        Plan {
            date: "2026-12-27".into(),
            day_label: String::new(),
            pace: Pace::Usual,
            ai: false,
            issues: vec![],
            notes: vec![],
            items: vec![
                span("office", Kind::Work, "工作", 900, 1080, "").fixed(true),
                span("free-1080", Kind::Free, "自由时间", 1080, 1110, "").quiet(),
                span("walk", Kind::Move, "轻松活动", 1110, 1140, ""),
                span("free-1140", Kind::Free, "自由时间", 1140, 1200, "").quiet(),
                span("call", Kind::Event, "会议", 1200, 1230, "").fixed(false),
            ],
        }
    }
    #[test]
    fn activity_can_use_the_adjacent_free_space() {
        let new = relocate(plan(), "walk", 1095, 1095).unwrap();
        assert_eq!(new.items[2].id, "walk");
        assert_eq!((new.items[2].start, new.items[2].end), (1095, 1125));
        assert_eq!(new.items[4], plan().items[4]);
        for pair in new.items.windows(2) {
            assert_eq!(pair[0].end, pair[1].start)
        }
    }
    #[test]
    fn refuse_to_steal_time() {
        for meal in [Kind::Breakfast, Kind::Lunch, Kind::Dinner] {
            let mut schedule = plan();
            schedule.items[2].kind = meal;
            assert!(relocate(schedule, "walk", 1095, 1095).is_none());
        }
        for (id, now, at) in [
            ("call", 1090, 1095),
            ("office", 900, 900),
            ("walk", 1120, 1150),
            ("walk", 1090, 1080),
            ("walk", 1080, 1180),
        ] {
            assert!(relocate(plan(), id, now, at).is_none())
        }
    }
}
