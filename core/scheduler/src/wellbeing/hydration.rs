//! Estimate when to review a drinking opportunity. Timing describes recorded
//! behaviour only. It cannot measure a physiological water deficit.
use super::{Amount, Input};
use crate::model::DAY;
use serde::Serialize;

// Product scheduling parameters, not clinical cut-offs.
const PERSONAL_DAYS: usize = 7;
const HISTORY_DAYS: usize = 28;
const DEFAULT_GAP: i32 = 120;
const EARLIER_GAP: i32 = 90;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Hydration {
    /// Planned spacing and the unadjusted personal gap, both in minutes.
    pub interval: i32,
    pub typical: Option<i32>,
    pub q1: Option<i32>,
    pub q3: Option<i32>,
    pub samples: usize,
    /// First reassessment, before Android merges or defers actual notifications.
    pub next: Option<i32>,
    pub reason: &'static str,
    pub within30: usize,
    pub remaining: usize,
}

fn median(sorted: &[i32]) -> i32 {
    (sorted[(sorted.len() - 1) / 2] + sorted[sorted.len() / 2]) / 2
}

impl Hydration {
    pub(super) fn estimate(input: &Input, water: &Amount) -> Self {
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

        let (mut interval, mut reason) = match (last, typical) {
            (Some(_), Some(gap)) => (gap, "按相似时段的个人饮水间隔复查。记录间隔不代表缺水。"),
            (_, _) if water.below_usual => (EARLIER_GAP, "已记饮水少于平常同一时段，稍早复查。"),
            (Some(_), _) => (
                DEFAULT_GAP,
                "个人间隔样本不足，从最近一次饮水记录或确认计时。",
            ),
            _ => (
                DEFAULT_GAP,
                "起床后尚无可用饮水时间，按基础节奏复查。未记录不代表没喝。",
            ),
        };
        let anchor = last.unwrap_or(profile.wake);
        if log.after_exercise && last != Some(now) {
            let earlier = q1.unwrap_or(EARLIER_GAP).min(interval);
            if earlier < interval {
                interval = earlier;
                reason = "刚结束运动，提前复查补水机会。运动量不能换算为缺水量。";
            }
        }
        let mut at = (anchor + interval).max(now);
        if log.thirst && last != Some(now) && now >= profile.wake {
            at = now;
            reason = "你刚提到口渴，优先留出喝水机会。";
        }
        let next = if !profile.water || profile.age == "UNKNOWN" {
            reason = "未开启适用的饮水提醒，仅保留记录。";
            None
        } else if input.hold_activity {
            reason = "先照顾当前不适，暂缓普通饮水提示。";
            None
        } else if at >= profile.night() {
            reason = "本次复查已到就寝时段，不另行提醒。";
            None
        } else {
            Some(at)
        };
        Self {
            interval,
            typical,
            q1,
            q3,
            samples,
            next,
            reason,
            within30,
            remaining,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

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

    fn board(input: &Input) -> Value {
        let knowledge = serde_json::from_value(
            json!({"cards":[{"id":"N02","when":{"adult":true,"fluid_restriction":false}}]}),
        )
        .unwrap();
        serde_json::to_value(input.assess(&knowledge)).unwrap()
    }

    #[test]
    fn one_estimate_drives_the_domain_and_check_without_inventing_volume() {
        let mut input = context();
        let initial = board(&input);
        let h = &initial["hydration"];
        assert_eq!(initial["water"]["recorded"], 450);
        assert_eq!(h["samples"], 10);
        assert_eq!(h["typical"], 95);
        assert_eq!(h["q1"], 75);
        assert_eq!(h["q3"], 120);
        assert_eq!(h["next"], 685);
        assert_eq!(h["within30"], 3);
        assert_eq!(h["remaining"], 5);
        assert_eq!(initial["body"]["regulation"]["water"], true);
        let check = initial["body"]["checks"]
            .as_array()
            .unwrap()
            .iter()
            .find(|c| c["kind"] == "WATER")
            .unwrap();
        assert_eq!(h["next"], check["at"]);
        assert_eq!(h["reason"], check["reason"]);

        input.water.last_minute = Some(675);
        input.water.unknown_amount = true;
        let revised = board(&input);
        assert_eq!(revised["hydration"]["next"], 770);
        assert_eq!(revised["body"]["regulation"]["water"], false);
        assert_eq!(revised["water"]["recorded"], 450);
        assert_eq!(revised["water"]["unquantified"], true);
        assert_eq!(revised["water"]["belowUsual"], false);
        assert!(!revised.to_string().contains("未估算食物"));
    }

    #[test]
    fn direct_signals_do_not_override_a_fresh_drink_or_permissions() {
        let mut input = context();
        input.now_seconds = 650 * 60;
        assert_eq!(board(&input)["hydration"]["next"], 685);
        input.water.after_exercise = true;
        assert_eq!(board(&input)["hydration"]["next"], 665);
        input.water.thirst = true;
        assert_eq!(board(&input)["hydration"]["next"], 650);
        input.water.last_minute = Some(650);
        assert_eq!(board(&input)["hydration"]["next"], 745);
        input.profile.water = false;
        assert!(board(&input)["hydration"]["next"].is_null());
        input.profile.water = true;
        input.hold_activity = true;
        assert!(board(&input)["hydration"]["next"].is_null());
    }

    #[test]
    fn conditional_counts_use_open_lower_and_inclusive_upper_bounds() {
        let mut input = context();
        input.water.intervals = vec![60, 75, 90, 95, 100, 125, 140];
        let h = Hydration::estimate(&input, &input.water.compare());
        assert_eq!((h.q1, h.typical, h.q3), (Some(75), Some(95), Some(125)));
        assert_eq!((h.within30, h.remaining), (2, 3));
        input.water.intervals.pop();
        let sparse = Hydration::estimate(&input, &input.water.compare());
        assert_eq!(sparse.typical, None);
        assert_eq!(sparse.interval, 120);
        input.water.days.clear();
        input.water.last_minute = None;
        let no_drink = Hydration::estimate(&input, &input.water.compare());
        assert_eq!((no_drink.within30, no_drink.remaining), (0, 0));
    }
}
