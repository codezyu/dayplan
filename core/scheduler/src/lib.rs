//! Standalone planning library. All times and observations are supplied by the
//! caller; this crate has no Android, database, clock, or network dependencies.
mod activities;
pub mod body;
mod calendar;
mod candidates;
mod feedback;
mod knowledge;
mod midday;
pub mod model;
mod pace;
mod relocate;
mod replan;
mod routine;
pub mod similar;
mod slots;
pub mod state;
pub mod wellbeing;
mod work;

pub use calendar::upcoming;
pub use candidates::{candidates, Options};
pub use feedback::{respond, Feedback, Response};
pub use knowledge::Knowledge;
pub use relocate::relocate;
pub use replan::preserve_elapsed;

use model::*;
use slots::Slots;

pub fn schedule(req: &Request, knowledge: &Knowledge) -> Plan {
    let pace = req.pace.unwrap_or_else(|| req.recommended());
    let mut plan = build(req, knowledge, pace);
    body::regulate(req, &mut plan, knowledge);
    plan
}

fn build(req: &Request, knowledge: &Knowledge, pace: Pace) -> Plan {
    let plan = Plan {
        date: req.date.clone(),
        day_label: req.day_label(),
        pace,
        ai: false,
        issues: vec![],
        notes: vec![],
        items: vec![],
    };
    let mut day = Slots {
        plan,
        req,
        eligible: knowledge.eligible(&req.profile),
    };
    if req.changes.no_exercise || req.regulation.as_ref().is_some_and(|p| p.hold_activity) {
        day.eligible.retain(|id| !id.starts_with('M'));
    }
    let working = req.office_day();
    let evening = work::schedule(&mut day, working);
    activities::extra_work(&mut day, evening);
    routine::schedule(&mut day, working);
    midday::reserve_rest(&mut day);
    activities::personal(&mut day, working, evening);
    activities::messages(&mut day, evening);
    activities::movement(&mut day, working, evening);
    routine::finish(&mut day);
    day.plan
}
