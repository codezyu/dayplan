//! Historical drinking intervals for the model. Never a prescription or local alarm.
use super::{Amount, Input};
use crate::model::DAY;
use serde::Serialize;

// Product scheduling parameters, not clinical cut-offs.
const PERSONAL_DAYS: usize = 7;
const HISTORY_DAYS: usize = 28;
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Hydration {
    /// Time between model checks, and the unadjusted personal gap, both in minutes.
    pub interval: i32,
    pub typical: Option<i32>,
    pub q1: Option<i32>,
    pub q3: Option<i32>,
    pub samples: usize,
    /// Android populates this only for an actual, accepted notification.
    pub next: Option<i32>,
    pub reason: &'static str,
    pub within30: usize,
    pub remaining: usize,
}

fn median(sorted: &[i32]) -> i32 {
    (sorted[(sorted.len() - 1) / 2] + sorted[sorted.len() / 2]) / 2
}

impl Hydration {
    pub(super) fn estimate(input: &Input, _water: &Amount) -> Self {
        let log = &input.water;
        let profile = &input.profile;
        let now = input.now_seconds / 60;
        let mut gaps: Vec<_> = log
            .intervals
            .iter()
            .take(HISTORY_DAYS)
            .copied()
            .filter(|gap| (1..DAY).contains(gap))
            .collect();
        gaps.sort_unstable();
        let samples = gaps.len();
        let (typical, q1, q3) = if samples >= PERSONAL_DAYS {
            let half = samples / 2;
            (
                Some(median(&gaps)),
                Some(median(&gaps[..half])),
                Some(median(&gaps[samples - half..])),
            )
        } else {
            (None, None, None)
        };

        // An acknowledgement with no volume still starts a new interval.
        // A wake-time fallback is not evidence that the user has had a drink.
        let last = log
            .days
            .first()
            .into_iter()
            .flatten()
            .filter(|entry| entry.amount > 0 || entry.unquantified)
            .map(|entry| entry.minute)
            .chain(log.last_minute)
            .filter(|minute| (profile.wake..=now).contains(minute))
            .max();
        let (within30, remaining) = last.map_or((0, 0), |minute| {
            let elapsed = now - minute;
            let past = gaps.partition_point(|&gap| gap <= elapsed);
            let soon = gaps.partition_point(|&gap| gap <= elapsed + 30);
            (soon - past, samples - past)
        });

        Self {
            // This is a sampling interval, not a prescription to drink. Sparse
            // history uses an hourly review; sensor bursts must not reset it.
            interval: typical.unwrap_or(60).clamp(30, 120),
            typical,
            q1,
            q3,
            samples,
            next: None,
            reason: "",
            within30,
            remaining,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn context() -> Input {
        serde_json::from_value(json!({
            "profile":{"wake":480,"breakfast":510,"office":630,"lunch":780,"restStart":810,
                "resume":840,"leave":1260,"dinner":1110,"bed":1410,"days":[1,2,3,4,5],
                "commute":30,"short":true,"age":"ADULT","water":true,"movement":true,
                "nap":false,"outdoor":true,"coffee":false,"minutes":25,"personal":0,
                "goal":"个人计划","hasMessages":false},
            "nowSeconds":685*60, "status":"UNKNOWN", "noExercise":false,
            "plan":{"date":"2026-12-28","pace":"USUAL","ai":false,"issues":[],"notes":[],"items":[]},
            "water":{"lastMinute":590, "intervals":[150,70,75,85,100,110,120,60,130,90],
                "days":[[
                    {"minute":490,"amount":250,"manual":true},
                    {"minute":492,"amount":250,"manual":false},
                    {"minute":590,"amount":200,"manual":true}
                ]]}
        })).unwrap()
    }

    #[test]
    fn conditional_counts_use_open_lower_and_inclusive_upper_bounds() {
        let mut input = context();
        input.water.intervals = vec![60, 75, 90, 95, 100, 125, 140];
        let h = Hydration::estimate(&input, &input.water.compare());
        assert_eq!((h.q1, h.typical, h.q3), (Some(75), Some(95), Some(125)));
        assert_eq!(h.interval, 95);
        assert_eq!((h.within30, h.remaining), (2, 3));
        input.water.intervals.pop();
        let sparse = Hydration::estimate(&input, &input.water.compare());
        assert_eq!(sparse.typical, None);
        assert_eq!(sparse.next, None);
        assert_eq!(sparse.interval, 60);
        input.water.days.clear();
        input.water.last_minute = None;
        let no_drink = Hydration::estimate(&input, &input.water.compare());
        assert_eq!((no_drink.within30, no_drink.remaining), (0, 0));
        assert_eq!(no_drink.next, None);
    }
}
