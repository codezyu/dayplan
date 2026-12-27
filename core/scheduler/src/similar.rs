//! Compare independent prior days using only evidence available at decision time.
//! Responses and effects are counted after selecting the matching observations.
use serde::{Deserialize, Serialize};
use std::cmp::Reverse;
use std::collections::BTreeMap;

const HISTORY_DAYS: i32 = 28;
const MAX_TIME_GAP: u32 = 60;
const MAX_MATCHES: usize = 12;

#[derive(Deserialize)]
pub struct Input {
    pub current: Sample,
    pub history: Vec<Sample>,
}

#[derive(Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Sample {
    pub days_ago: i32,
    pub minute: i32,
    pub wake: i32,
    pub working: bool,
    pub task: String,
    pub sleep_delta: Option<i32>,
    pub screen120: Option<i32>,
    pub continuous: Option<i32>,
    pub since_rest: Option<i32>,
    pub active: Option<bool>,
    pub tired: Option<bool>,
    pub action: Option<String>,
    pub execution: Option<String>,
    pub effect: Option<String>,
}

#[derive(Debug, Default, Serialize)]
pub struct Estimate {
    pub days: Vec<i32>,
    pub tired: i32,
    pub clear: i32,
    pub unknown: i32,
    pub actions: Vec<ActionCounts>,
}

#[derive(Debug, Default, Serialize)]
pub struct ActionCounts {
    pub kind: String,
    pub offered: i32,
    pub done: i32,
    pub later: i32,
    pub skipped: i32,
    pub helped: i32,
    pub unchanged: i32,
    pub unsuitable: i32,
}

impl Sample {
    fn elapsed(&self) -> i32 {
        (self.minute - self.wake).rem_euclid(crate::model::DAY)
    }

    fn features(&self) -> [Option<i32>; 4] {
        [
            self.sleep_delta,
            self.screen120,
            self.continuous,
            self.since_rest,
        ]
    }
}

// A tied observation belongs at the midpoint of its empirical percentile range.
fn percentile(sorted: &[i32], x: i32) -> f64 {
    let lower = sorted.partition_point(|&v| v < x);
    let upper = sorted.partition_point(|&v| v <= x);
    (lower + upper) as f64 / (2 * sorted.len()) as f64
}

fn matches(input: &Input) -> Vec<&Sample> {
    let now = &input.current;
    let current = now.features();
    // Pick the nearest wake-relative observation per date before estimating the
    // reference distribution, so a busy day cannot outweigh a quiet one.
    let mut daily = BTreeMap::new();
    for row in &input.history {
        let gap = row.elapsed().abs_diff(now.elapsed());
        if !(1..=HISTORY_DAYS).contains(&row.days_ago)
            || gap > MAX_TIME_GAP
            || row.working != now.working
            || row.task != now.task
            || matches!((now.active, row.active), (Some(a), Some(b)) if a != b)
        {
            continue;
        }
        let fields = row.features();
        let shared =
            std::array::from_fn::<_, 4, _>(|i| current[i].is_some() && fields[i].is_some());
        let count = shared.iter().filter(|&&known| known).count();
        if count == 0 {
            continue;
        }
        let groups = shared[0] as usize + shared[1..].contains(&true) as usize;
        let coverage = (groups, count, now.active.is_some() && row.active.is_some());
        let key = (gap, Reverse(coverage), row.minute);
        let entry = daily.entry(row.days_ago).or_insert((key, row));
        if key < entry.0 {
            *entry = (key, row);
        }
    }
    let distributions: [Vec<i32>; 4] = std::array::from_fn(|i| {
        let mut values: Vec<_> = daily
            .values()
            .filter_map(|(_, row)| row.features()[i])
            .collect();
        values.sort_unstable();
        values
    });
    let mut ranked = Vec::new();
    for ((gap, coverage, _), row) in daily.into_values() {
        let fields = row.features();
        let distances: [Option<f64>; 4] = std::array::from_fn(|i| {
            let values = &distributions[i];
            Some((percentile(values, current[i]?) - percentile(values, fields[i]?)).abs())
        });
        // The three recent-work measurements share one vote. A missing group
        // lowers coverage, it never appears as a perfect match.
        let load = distances[1..].iter().flatten();
        let n = load.clone().count();
        let mean_load = (n > 0).then(|| load.sum::<f64>() / n as f64);
        let distance = match (distances[0], mean_load) {
            (Some(a), Some(b)) => (a + b) / 2.0,
            (Some(d), None) | (None, Some(d)) => d,
            (None, None) => continue,
        };
        ranked.push((coverage, distance, gap, row));
    }
    ranked.sort_by(|a, b| {
        a.0.cmp(&b.0)
            .then(a.1.total_cmp(&b.1))
            .then(a.2.cmp(&b.2))
            .then(a.3.days_ago.cmp(&b.3.days_ago))
    });
    ranked
        .into_iter()
        .take(MAX_MATCHES)
        .map(|(_, _, _, row)| row)
        .collect()
}

pub fn estimate(input: &Input) -> Estimate {
    let mut out = Estimate::default();
    let mut actions = BTreeMap::new();
    for row in matches(input) {
        out.days.push(row.days_ago);
        match row.tired {
            Some(true) => out.tired += 1,
            Some(false) => out.clear += 1,
            None => out.unknown += 1,
        }
        let Some(kind) = row.action.as_deref().filter(|s| !s.is_empty()) else {
            continue;
        };
        let counts = actions.entry(kind).or_insert_with(|| ActionCounts {
            kind: kind.to_owned(),
            ..ActionCounts::default()
        });
        counts.offered += 1;
        match row.execution.as_deref() {
            Some("DONE") => counts.done += 1,
            Some("LATER") => counts.later += 1,
            Some("SKIP") => counts.skipped += 1,
            _ => {}
        }
        match row.effect.as_deref() {
            Some("HELPED") => counts.helped += 1,
            Some("UNCHANGED") => counts.unchanged += 1,
            Some("UNSUITABLE") => counts.unsuitable += 1,
            _ => {}
        }
    }
    out.actions = actions.into_values().collect();
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn work(day: i32) -> Sample {
        Sample {
            days_ago: day,
            wake: 480,
            minute: 690,
            working: true,
            task: "WORK".into(),
            sleep_delta: Some(-60),
            screen120: Some(55),
            continuous: Some(30),
            since_rest: Some(45),
            active: Some(false),
            ..Sample::default()
        }
    }

    #[test]
    fn one_per_comparable_day_no_lookahead() {
        let input = Input {
            current: work(0),
            history: vec![
                work(0),
                work(-1),
                work(29),
                Sample {
                    working: false,
                    ..work(1)
                },
                Sample {
                    task: "FREE".into(),
                    ..work(2)
                },
                Sample {
                    active: Some(true),
                    ..work(3)
                },
                Sample {
                    minute: 751,
                    ..work(4)
                },
                Sample {
                    minute: 700,
                    tired: Some(false),
                    ..work(5)
                },
                Sample {
                    minute: 820,
                    wake: 610,
                    tired: Some(true),
                    ..work(5)
                },
                Sample {
                    minute: 630,
                    ..work(28)
                },
            ],
        };
        let out = estimate(&input);
        assert_eq!(out.days, vec![5, 28]);
        assert_eq!((out.tired, out.clear, out.unknown), (1, 0, 1));
    }

    #[test]
    fn percentile_ranking_accounts_for_ties_and_missing_groups() {
        assert_eq!(percentile(&[1, 3, 3, 9], 3), 0.5);
        let mut input = Input {
            current: work(0),
            history: vec![
                Sample {
                    sleep_delta: None,
                    ..work(1)
                },
                Sample {
                    sleep_delta: Some(30),
                    screen120: Some(90),
                    ..work(2)
                },
                Sample {
                    sleep_delta: Some(-59),
                    ..work(3)
                },
                work(4),
            ],
        };
        assert_eq!(estimate(&input).days, vec![4, 3, 2, 1]);
        input.current = Sample {
            sleep_delta: None,
            screen120: None,
            continuous: None,
            since_rest: None,
            ..work(0)
        };
        assert!(estimate(&input).days.is_empty());
    }

    #[test]
    fn reports_and_action_effects_do_not_influence_matching() {
        let mut input = Input {
            current: work(0),
            history: (1..=28).rev().map(work).collect(),
        };
        let original = estimate(&input);
        assert_eq!(original.unknown, 12);
        for row in &mut input.history {
            let day = row.days_ago;
            row.tired = match day {
                1..=6 => Some(true),
                7..=8 => Some(false),
                _ => None,
            };
            row.action = if day <= 10 {
                Some("SCREEN".into())
            } else {
                None
            };
            row.execution = match day {
                1..=6 => Some("DONE".into()),
                7..=8 => Some("SKIP".into()),
                _ => None,
            };
            row.effect = match day {
                1..=3 => Some("HELPED".into()),
                4 => Some("UNCHANGED".into()),
                _ => None,
            };
        }
        let out = estimate(&input);
        assert_eq!(out.days, original.days);
        assert_eq!((out.tired, out.clear, out.unknown), (6, 2, 4));
        let a = &out.actions[0];
        assert_eq!((a.offered, a.done, a.skipped, a.later), (10, 6, 2, 0));
        assert_eq!((a.helped, a.unchanged, a.unsuitable), (3, 1, 0));
    }

    #[test]
    fn wire_format_keeps_execution_and_effect_independent() {
        let input:Input=serde_json::from_value(serde_json::json!({
            "current":{"daysAgo":0,"minute":20,"wake":480,"working":false,"task":"FREE","screen120":40},
            "history":[{"daysAgo":2,"minute":1430,"wake":480,"working":false,"task":"FREE",
                "screen120":40,"action":"REST","effect":"UNSUITABLE"}]
        })).unwrap();
        let result = serde_json::to_value(estimate(&input)).unwrap();
        assert_eq!(
            result,
            serde_json::json!({"days":[2],"tired":0,"clear":0,"unknown":1,"actions":[
                {"kind":"REST","offered":1,"done":0,"later":0,"skipped":0,"helped":0,"unchanged":0,"unsuitable":1}
            ]})
        );
    }
}
