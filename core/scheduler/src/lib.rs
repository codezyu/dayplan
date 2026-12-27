//! Standalone planning library. All times and observations are supplied by the
//! caller; this crate has no Android, database, clock, or network dependencies.
mod activities;
mod candidates;
mod feedback;
mod knowledge;
mod midday;
pub mod model;
mod pace;
mod replan;
mod routine;
mod slots;
pub mod state;
mod work;

pub use candidates::{candidates, Options};
pub use feedback::{respond, Feedback, Response};
pub use knowledge::Knowledge;
pub use replan::preserve_elapsed;

use model::*;
use slots::Slots;

pub fn schedule(req: &Request, knowledge: &Knowledge) -> Plan {
    let pace = req.pace.unwrap_or_else(|| req.recommended());
    build(req, knowledge, pace)
}

fn build(req: &Request, knowledge: &Knowledge, pace: Pace) -> Plan {
    let plan = Plan {
        date: req.date.clone(),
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
    let working = req
        .changes
        .workday
        .unwrap_or_else(|| req.profile.days.contains(&req.weekday));
    let evening = work::schedule(&mut day, working);
    activities::extra_work(&mut day, evening);
    routine::schedule(&mut day, working, evening);
    midday::reserve_rest(&mut day);
    activities::personal(&mut day, working, evening);
    activities::messages(&mut day, evening);
    activities::movement(&mut day, working, evening);
    routine::finish(&mut day);
    day.plan
}
