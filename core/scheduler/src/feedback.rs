//! Actions taken from the home screen and the Android notification share the same logic.
use crate::{build, model::*, preserve_elapsed, Knowledge};
use serde::{Deserialize, Serialize};

#[derive(Deserialize, Clone, Copy, PartialEq, Debug)]
#[serde(rename_all = "UPPERCASE")]
pub enum Response {
    Done,
    Skip,
    Later,
}

#[derive(Serialize)]
pub struct Feedback {
    plan: Plan,
    changes: Changes,
}

pub fn respond(
    mut req: Request,
    knowledge: &Knowledge,
    id: &str,
    response: Response,
) -> Result<Feedback, &'static str> {
    let mut old = req.previous.take().ok_or("日程已更新")?;
    let index = old
        .items
        .iter()
        .position(|b| b.id == id)
        .ok_or("日程已更新")?;
    let item = &old.items[index];
    let now = req.offset;
    if item.fixed || item.end <= now {
        return Err("当前时段不能改动");
    }
    if response == Response::Done {
        finish(&mut old, index, now);
        return Ok(Feedback {
            plan: old,
            changes: req.changes,
        });
    }
    if response == Response::Later {
        req.changes
            .deferred
            .insert(id.into(), item.start.max(now) + 10);
    } else {
        req.changes.skipped.insert(id.into());
    }
    let mut next = build(&req, knowledge, old.pace);
    crate::body::regulate(&req, &mut next, knowledge);
    if response == Response::Later && !next.items.iter().any(|b| b.id == id && b.start >= now + 10)
    {
        return Err("后面没有足够的空档，原安排已保留");
    }
    old.items[index].id = format!("past-{id}-{now}");
    next = preserve_elapsed(next, &old, now);
    next.ai = old.ai;
    Ok(Feedback {
        plan: next,
        changes: req.changes,
    })
}

fn finish(plan: &mut Plan, index: usize, now: Minute) {
    let item = &plan.items[index];
    if now < item.start {
        return;
    }
    let work_next = item.kind == Kind::Pause
        && plan
            .items
            .get(index + 1)
            .is_some_and(|b| b.kind == Kind::Work);
    let start = item.start;
    let end = item.end;
    let replacement = if work_next {
        let mut next = plan.items.remove(index + 1);
        next.start = now;
        next.notify = false;
        next
    } else {
        span(
            format!("free-{now}"),
            Kind::Free,
            "自由时间",
            now,
            end,
            "已完成，余下时间自由安排。",
        )
        .quiet()
    };
    if now > start {
        plan.items[index].end = now;
        plan.items.insert(index + 1, replacement);
    } else {
        plan.items[index] = replacement;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn finish_break_returns_remaining_minutes_to_work() {
        let mut plan = Plan {
            date: "2026-12-28".into(),
            day_label: String::new(),
            pace: Pace::Usual,
            ai: false,
            issues: vec![],
            notes: vec![],
            items: vec![
                span("break-am-0", Kind::Pause, "短休", 595, 600, ""),
                span("work-600", Kind::Work, "工作", 600, 720, "").fixed(true),
            ],
        };
        finish(&mut plan, 0, 597);
        assert_eq!(plan.items[0].end, 597);
        assert_eq!(plan.items[1].start, 597);
        assert!(!plan.items[1].notify)
    }
}
