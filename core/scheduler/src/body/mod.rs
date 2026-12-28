//! The scheduler measures observations. Only an explicit planning intent can change the plan.
mod schedule;
use crate::wellbeing::{exposure::union, Input};
pub(crate) use schedule::regulate;
use serde::{Deserialize, Serialize};
#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Observations {
    pub pulse: Option<i32>,
    pub pulse_at: Option<i32>,
    pub workouts: Option<Vec<(i32, i32)>>,
}
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(default, rename_all = "camelCase")]
pub struct Regulation {
    pub light: bool,
    pub pause_by: Option<i32>,
    pub recover_until: Option<i32>,
    pub offscreen: bool,
    pub hold_activity: bool,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Assessment {
    pub regulation: Regulation,
    pub workout_minutes: Option<i32>,
    pub pulse_context: &'static str,
    pub recent_motion: bool,
}
pub fn observe(input: &Input) -> Assessment {
    let bio = &input.physiology;
    let intervals = union(bio.workouts.iter().flatten().copied(), input.now_seconds);
    let seconds = intervals.iter().map(|(s, e)| e - s).sum::<i32>();
    let during = bio
        .pulse_at
        .is_some_and(|t| intervals.iter().any(|(s, e)| *s <= t && t < *e));
    Assessment {
        regulation: Regulation::default(),
        workout_minutes: (!intervals.is_empty()).then_some(seconds / 60),
        pulse_context: if bio.pulse.is_none() {
            "没有心率样本"
        } else if during {
            "运动时采样"
        } else {
            "采样时活动情况未确认"
        },
        recent_motion: input.recent_motion,
    }
}
