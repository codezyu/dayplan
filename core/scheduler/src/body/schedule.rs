//! Move an existing break or use spare capacity inside a work block.
//! Never move a fixed event or debit work below the user's requested net time.
use crate::model::*;
use crate::Knowledge;

pub(crate) fn regulate(req: &Request, plan: &mut Plan, knowledge: &Knowledge) {
    let Some(need) = req.regulation.as_ref() else {
        return;
    };
    let Some(deadline) = need.pause_by else {
        return;
    };
    let now = req.offset;
    if !req.profile.short || now < req.profile.wake || now >= req.profile.night() {
        return;
    }
    if req.previous.as_ref().is_some_and(|p| {
        p.items
            .iter()
            .any(|b| b.kind == Kind::Pause && b.start <= now && now < b.end)
    }) {
        return;
    }
    // Only project the ongoing work period. An intervening break, appointment,
    // commute or meal invalidates the prediction and will be reassessed.
    let Some(i) = plan
        .items
        .iter()
        .position(|b| b.kind == Kind::Work && b.start <= now && now < b.end)
    else {
        return;
    };
    let work = plan.items[i].clone();
    let mut at = deadline.max(now + 1);
    if at >= work.end {
        return;
    }
    let mut why = "把连续用屏和精神负荷合并考虑，提前留出一段不看屏幕的时间。".to_string();
    if let Some(rest) = plan.items.get(i + 1).filter(|b| b.kind == Kind::Pause) {
        if req.changes.deferred.contains_key(&rest.id)
            || plan.items.get(i + 2).is_none_or(|b| b.kind != Kind::Work)
        {
            return;
        }
        // Shift the same reminder ID. Keep all later anchors and the net work unchanged.
        let length = rest.end - rest.start;
        plan.items[i].end = at;
        plan.items[i + 1].start = at;
        plan.items[i + 1].end = at + length;
        plan.items[i + 1].why = why;
        plan.items[i + 2].start = at + length;
        return;
    }
    // Without an existing break only insert for a present need, not a speculative one.
    if !need.offscreen
        || req
            .changes
            .skipped
            .iter()
            .any(|id| id.starts_with("break-"))
        || req
            .changes
            .deferred
            .iter()
            .any(|(id, t)| id.starts_with("break-") && !id.starts_with("break-body-") && *t >= now)
    {
        return;
    }
    let id = format!("break-body-{deadline}");
    if let Some(t) = req.changes.deferred.get(&id) {
        at = at.max(*t)
    }
    let length = plan.pace.rhythm().1;
    if at + length + 5 > work.end {
        return;
    }
    if req.office_day() {
        if let Some(net) = req.changes.net.or(req.profile.net) {
            let work_time: i32 = plan
                .items
                .iter()
                .filter(|b| b.work)
                .map(|b| b.end - b.start)
                .sum();
            if work_time - length < net {
                return;
            }
        }
    }
    let mut rest = span(
        id,
        Kind::Pause,
        "离屏休息",
        at,
        at + length,
        format!("先放下屏幕，{} 继续工作。", clock(at + length)),
    );
    why.push_str("这一段使用了工作窗口内可留出的时间。");
    rest.why = why;
    let eligible = knowledge.eligible(&req.profile);
    rest.ids = ["W01", "W02", "B01"]
        .into_iter()
        .filter(|s| eligible.contains(*s))
        .map(String::from)
        .collect();
    let mut resume = work;
    resume.id = format!("work-{}", at + length);
    resume.start = at + length;
    resume.notify = false;
    plan.items[i].end = at;
    plan.items.splice(i + 1..i + 1, [rest, resume]);
}
