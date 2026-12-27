//! Body-first state transitions. Observations describe the past. The regulation
//! is evaluated before any choice of future work blocks or optional activity.
mod activity;
mod attention;
mod heart;
mod recovery;
mod reminders;
mod schedule;
use crate::{
    state::{Signal, Status},
    wellbeing::{exposure::Exposure, intake::Amount, Input},
};
pub(crate) use schedule::regulate;
use serde::{Deserialize, Serialize};

// Product planning intervals, not clinical thresholds or calibrated fatigue scores.
const EYE_CHECK: i32 = 20;
const SCREEN_RELIEF: i32 = 50;
const QUIET_AFTER: i32 = 60;
const FRESH: i32 = 15 * 60;
const ACTIVE_RECOVERY: i32 = 15 * 60;

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Observations {
    pub sleep_minutes: Option<i32>,
    pub sleep_delta: Option<i32>,
    pub rest_hr: Option<i32>,
    pub sleep_hr: Option<i32>,
    pub rest_history: Vec<i32>,
    pub stress: Option<i32>,
    pub hrv: Option<i32>,
    pub pulse: Option<i32>,
    pub pulse_at: Option<i32>,
    pub pulse_source: String,
    pub last_step_at: Option<i32>,
    pub activity_at: Option<i32>,
    pub workouts: Option<Vec<(i32, i32)>>,
    pub band_activity: Option<i32>,
    pub signals: Vec<Signal>,
    pub energy: String,
    pub report: String,
    pub music_active: bool,
    pub music_covered: bool,
}

// Every option and the local fallback must respect this same output.
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct Regulation {
    pub light: bool,
    pub pause_by: Option<i32>,
    pub recover_until: Option<i32>,
    pub offscreen: bool,
    pub mental_rest: bool,
    pub quiet: bool,
    pub move_break: bool,
    pub water: bool,
    pub food: bool,
    pub protect_sleep: bool,
    pub hold_activity: bool,
}

#[derive(Serialize, Debug, PartialEq, Eq, PartialOrd, Ord, Clone, Copy)]
#[serde(rename_all = "UPPERCASE")]
pub enum Priority {
    Now,
    Next,
    Watch,
    Recorded,
    Unknown,
}

#[derive(Serialize)]
pub struct Domain {
    pub id: &'static str,
    pub name: &'static str,
    pub priority: Priority,
    pub state: &'static str,
    pub basis: String,
    pub action: &'static str,
    pub evidence: &'static str,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Assessment {
    pub domains: Vec<Domain>,
    pub regulation: Regulation,
    pub workout_minutes: Option<i32>,
    pub pulse_context: &'static str,
    pub recent_motion: bool,
    pub checks: Vec<reminders::Check>,
}

fn clock(sec: i32) -> String {
    format!("{:02}:{:02}", sec / 3600, sec / 60 % 60)
}
fn domain(
    id: &'static str,
    name: &'static str,
    priority: Priority,
    state: &'static str,
    basis: String,
    action: &'static str,
    evidence: &'static str,
) -> Domain {
    Domain {
        id,
        name,
        priority,
        state,
        basis,
        action,
        evidence,
    }
}
pub fn assess(
    input: &Input,
    x: &Exposure,
    water: &Amount,
    food: &Amount,
    hydration: &crate::wellbeing::Hydration,
) -> Assessment {
    let bio = &input.physiology;
    let cardiac_change = bio
        .signals
        .iter()
        .any(|s| matches!(s, Signal::RestingHr | Signal::NightHr | Signal::Hrv));
    let sleep_short = bio.signals.contains(&Signal::ShortSleep)
        || (input.profile.age == "ADULT" && bio.sleep_minutes.is_some_and(|m| m < 420));
    let recovery_low = input.status == Status::Ease
        || sleep_short
        || bio.energy == "TIRED"
        || matches!(bio.report.as_str(), "TIRED" | "SLEEPY" | "DISTRACTED");
    let mut regulation = Regulation {
        light: recovery_low,
        ..Regulation::default()
    };
    let (heart, pulse_context) = heart::interpret(bio, input.now_seconds, cardiac_change);
    let attention = attention::evaluate(input, x, recovery_low, &mut regulation);
    let activity = activity::evaluate(input, x, recovery_low, cardiac_change, &mut regulation);
    let recovery = recovery::evaluate(input, water, food, sleep_short, &mut regulation, hydration);
    if input.hold_activity {
        regulation.hold_activity = true;
        regulation.light = true;
        regulation.move_break = false;
    }
    let mut domains = vec![heart];
    domains.extend(attention);
    domains.extend(activity.domains);
    domains.extend(recovery);
    domains.sort_by_key(|d| d.priority);
    let checks = reminders::next(input, x, hydration, &regulation, activity.recent);
    Assessment {
        checks,
        domains,
        regulation,
        workout_minutes: activity.minutes,
        pulse_context,
        recent_motion: activity.recent,
    }
}
