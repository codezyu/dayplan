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
            plan = preserve_elapsed(plan, old, req.offset);
            if let Some(net) = req.changes.net.or(req.profile.net) {
                let work: i32 = plan
                    .items
                    .iter()
                    .filter(|b| b.work)
                    .map(|b| b.end - b.start)
                    .sum();
                if net > work
                    && req
                        .changes
                        .workday
                        .unwrap_or_else(|| req.profile.days.contains(&req.weekday))
                    && plan.issues.is_empty()
                {
                    plan.issues
                        .push(format!("净工作还差 {} 分钟。", net - work));
                }
            }
        }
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
    let local = choices
        .first()
        .cloned()
        .or(rejected)
        .expect("every pace is accepted or rejected");
    Options { local, choices }
}
