//! Produce the full set of distinct feasible options in a single native call.
use crate::{build, model::*, preserve_elapsed, Knowledge};
use serde::Serialize;
use std::collections::HashSet;

#[derive(Serialize)]
pub struct Options {
    pub local: Plan,
    pub choices: Vec<Plan>,
}

pub fn candidates(req: &Request, knowledge: &Knowledge) -> Options {
    let preferred = req.recommended();
    let mut seen = HashSet::new();
    let mut choices = Vec::new();
    let mut rejected = None;
    for pace in std::iter::once(preferred).chain(
        [Pace::Usual, Pace::Light, Pace::Long]
            .into_iter()
            .filter(|p| *p != preferred),
    ) {
        let mut plan = build(req, knowledge, pace);
        if let Some(old) = &req.previous {
            // Reassessing at the start of an advanced break must not erase that
            // very break. A new fixed event still takes precedence.
            let cut = old
                .items
                .iter()
                .find(|b| b.kind == Kind::Pause && b.start <= req.offset && req.offset < b.end)
                .filter(|pause| {
                    req.regulation.is_some()
                        && req.profile.short
                        && !req.changes.skipped.contains(&pause.id)
                        && plan
                            .items
                            .iter()
                            .filter(|b| b.end > req.offset && b.start < pause.end)
                            .all(|b| matches!(b.kind, Kind::Work | Kind::Pause))
                })
                .map_or(req.offset, |pause| pause.end);
            plan = preserve_elapsed(plan, old, cut);
            if let Some(net) = req.changes.net.or(req.profile.net) {
                let work: i32 = plan
                    .items
                    .iter()
                    .filter(|b| b.work)
                    .map(|b| b.end - b.start)
                    .sum();
                if net > work && req.office_day() && plan.issues.is_empty() {
                    plan.issues
                        .push(format!("净工作还差 {} 分钟。", net - work));
                }
            }
        }
        crate::body::regulate(req, &mut plan, knowledge);
        if !plan.issues.is_empty() {
            if rejected.is_none() {
                rejected = Some(plan)
            }
            continue;
        }
        let key = plan
            .items
            .iter()
            .filter(|i| matches!(i.kind, Kind::Pause | Kind::Move))
            .map(|i| (i.kind, i.start, i.end))
            .collect::<Vec<_>>();
        if seen.insert(key) {
            choices.push(plan)
        }
    }
    // If recovery calls for a lighter day and that option is feasible, a remote
    // choice cannot replace it with longer focus periods.
    if req
        .regulation
        .as_ref()
        .is_some_and(|b| b.hold_activity || b.light && req.changes.energy == "AUTO")
        && choices.iter().any(|p| p.pace == Pace::Light)
    {
        choices.retain(|p| p.pace == Pace::Light);
    }
    let local = choices
        .first()
        .cloned()
        .or(rejected)
        .expect("every pace is accepted or rejected");
    Options { local, choices }
}
