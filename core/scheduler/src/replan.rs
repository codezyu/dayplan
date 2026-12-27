//! Preserve the elapsed part of a day, including partial activities. A past
//! interval is a record of the plan, not evidence that the user completed it.
use crate::model::*;
use std::collections::HashSet;

pub fn preserve_elapsed(mut plan: Plan, previous: &Plan, now: Minute) -> Plan {
    if plan.date != previous.date || now <= 0 || previous.items.is_empty() {
        return plan;
    }
    let mut past = previous
        .items
        .iter()
        .take_while(|b| b.start < now)
        .cloned()
        .collect::<Vec<_>>();
    if past.is_empty() {
        return plan;
    }
    let first = plan.items.partition_point(|b| b.end <= now);
    if first == plan.items.len() {
        return previous.clone();
    }
    plan.items.drain(0..first);
    let a = past.last_mut().unwrap();
    a.end = a.end.min(now);
    let b = &mut plan.items[0];
    b.start = b.start.max(now);
    if a.end == b.start && a.id == b.id && a.kind == b.kind {
        b.start = a.start;
        past.pop();
    } else if a.end < b.start {
        let end = a.end;
        past.push(
            span(
                format!("gap-{end}"),
                Kind::Free,
                "自由时间",
                end,
                b.start,
                format!("等到 {} 开始下一项。", clock(b.start)),
            )
            .quiet(),
        );
    }
    let seen = past.iter().map(|b| b.id.clone()).collect::<HashSet<_>>();
    let future = plan.items.into_iter().map(|mut item| {
        if !seen.contains(&item.id) {
            return item;
        }
        if item.kind == Kind::Pause {
            span(
                format!("work-{}", item.start),
                Kind::Work,
                "专注工作",
                item.start,
                item.end,
                "继续手头的工作。",
            )
            .fixed(true)
            .quiet()
        } else if item.fixed {
            item.id = format!("{}@{}", item.id, item.start);
            item
        } else {
            span(
                format!("free-{}", item.start),
                Kind::Free,
                "自由时间",
                item.start,
                item.end,
                "这段时间留给自己。",
            )
            .quiet()
        }
    });
    let mut merged: Vec<Block> = Vec::new();
    for item in past.into_iter().chain(future) {
        if let Some(last) = merged.last_mut() {
            if last.kind == item.kind
                && matches!(item.kind, Kind::Free | Kind::Work)
                && last.end == item.start
            {
                last.end = item.end;
                last.note = item.note;
                continue;
            }
        }
        merged.push(item);
    }
    plan.items = merged;
    plan
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn preserves_completed_part_and_merges_work() {
        let first = span("work-540", Kind::Work, "工作", 540, 595, "").fixed(true);
        let previous = Plan {
            date: "2026-12-28".into(),
            day_label: String::new(),
            pace: Pace::Usual,
            ai: false,
            issues: vec![],
            notes: vec![],
            items: vec![
                first.clone(),
                span("break-am-0", Kind::Pause, "休息", 595, 600, ""),
                span("work-600", Kind::Work, "工作", 600, 720, "").fixed(true),
            ],
        };
        let mut fresh = previous.clone();
        fresh.items = vec![Block {
            end: 720,
            ..first.clone()
        }];
        let result = preserve_elapsed(fresh.clone(), &previous, 640);
        assert_eq!(result.items[0], first);
        assert_eq!(result.items[1], previous.items[1]);
        assert_eq!(result.items[2].end, 720);
        assert_eq!(
            result
                .items
                .iter()
                .filter(|b| b.work)
                .map(|b| b.end - b.start)
                .sum::<i32>(),
            175
        );
        assert_eq!(preserve_elapsed(fresh, &previous, 721), previous);
    }
}
