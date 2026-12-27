//! Compare cumulative intake at the same local time. Missing logs stay unknown.
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

const DUPLICATE_MINUTES: i32 = 5;

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct Intake {
    pub days: Vec<Vec<Entry>>,
    pub last_minute: Option<i32>,
    /// One comparable, complete inter-drink interval (minutes) per prior local day.
    pub intervals: Vec<i32>,
    pub thirst: bool,
    pub after_exercise: bool,
    pub unknown_amount: bool,
}

#[derive(Deserialize)]
pub struct Entry {
    pub minute: i32,
    pub amount: i32,
    pub manual: bool,
    #[serde(default, rename = "estimateHigh")]
    pub estimate_high: Option<i32>,
    #[serde(default)]
    pub unquantified: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Amount {
    pub recorded: Option<i32>,
    pub estimate_low: Option<i32>,
    pub estimate_high: Option<i32>,
    pub unquantified: bool,
    pub typical: Option<i32>,
    pub samples: usize,
    pub below_usual: bool,
}

// Pair one matching manual entry with one platform entry. Distinct drinks,
// even of the same size, must survive. Never coalesce two logs from one source.
fn daily_total(entries: &[Entry]) -> Option<i32> {
    if entries.is_empty() {
        return None;
    }
    let mut amounts: BTreeMap<i32, (Vec<i32>, Vec<i32>)> = BTreeMap::new();
    for entry in entries
        .iter()
        .filter(|r| r.estimate_high.is_none() && !r.unquantified)
    {
        let (manual, system) = amounts.entry(entry.amount).or_default();
        if entry.manual {
            manual.push(entry.minute)
        } else {
            system.push(entry.minute)
        }
    }
    if amounts.is_empty() {
        return None;
    }
    let mut total = 0;
    for (value, (mut manual, mut system)) in amounts {
        manual.sort_unstable();
        system.sort_unstable();
        let (mut a, mut b) = (0, 0);
        let mut count = manual.len() + system.len();
        while a < manual.len() && b < system.len() {
            let delta = manual[a] - system[b];
            if delta.abs() <= DUPLICATE_MINUTES {
                count -= 1;
                a += 1;
                b += 1;
            } else if delta < 0 {
                a += 1
            } else {
                b += 1
            }
        }
        total += value * count as i32;
    }
    Some(total)
}

impl Intake {
    pub fn compare(&self) -> Amount {
        let entries = self.days.first().map(Vec::as_slice).unwrap_or_default();
        let recorded = daily_total(entries);
        let unquantified = self.unknown_amount || entries.iter().any(|r| r.unquantified);
        // An overlapping measured entry can replace one estimate, never the whole day.
        let mut measured: Vec<_> = entries.iter().filter(|r| !r.manual).collect();
        let mut bounds = None;
        for entry in entries {
            let Some(upper) = entry.estimate_high else {
                continue;
            };
            if let Some(idx) = measured.iter().position(|record| {
                (record.minute - entry.minute).abs() <= DUPLICATE_MINUTES
                    && (entry.amount..=upper).contains(&record.amount)
            }) {
                measured.swap_remove(idx);
                continue;
            }
            let (min, max) = bounds.get_or_insert((recorded.unwrap_or(0), recorded.unwrap_or(0)));
            *min += entry.amount;
            *max += upper;
        }
        // Keep the most recent week as a provisional baseline while there are
        // fewer than seven comparable days. Empty dates are gaps, never zeros.
        let history: Vec<_> = self
            .days
            .iter()
            .skip(1)
            .take(28)
            .map(|day| {
                day.iter()
                    .all(|r| r.estimate_high.is_none() && !r.unquantified)
                    .then(|| daily_total(day))
                    .flatten()
            })
            .collect();
        let span = if history.iter().flatten().count() >= 7 {
            28
        } else {
            7
        };
        let mut prior: Vec<_> = history.into_iter().take(span).flatten().collect();
        prior.sort_unstable();
        let samples = prior.len();
        let typical = (samples >= 3).then(|| {
            let mid = samples / 2;
            ((prior[(samples - 1) / 2] as i64 + prior[mid] as i64) / 2) as i32
        });
        let below_usual = bounds.is_none()
            && !unquantified
            && samples >= 3
            && recorded.is_some_and(|x| x < prior[samples / 4]);
        Amount {
            recorded,
            unquantified,
            estimate_low: bounds.map(|r| r.0),
            estimate_high: bounds.map(|r| r.1),
            typical,
            samples,
            below_usual,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn cup(minute: i32, amount: i32, manual: bool) -> Entry {
        Entry {
            minute,
            amount,
            manual,
            estimate_high: None,
            unquantified: false,
        }
    }
    #[test]
    fn no_invented_deficit_or_duplicate_intake() {
        let mut data = Intake::default();
        data.days.push(vec![]);
        for amount in [300, 900, 700, 600, 1600, 800, 1000] {
            data.days.push(vec![cup(500, amount, false)])
        }
        let missing = data.compare();
        assert_eq!(missing.recorded, None);
        assert_eq!(missing.typical, Some(800));
        assert!(!missing.below_usual);
        data.days[0] = vec![cup(502, 350, true), cup(500, 350, false)];
        let actual = data.compare();
        assert_eq!(actual.recorded, Some(350));
        assert!(actual.below_usual);
        data.days.truncate(3);
        assert_eq!(data.compare().typical, None);
        assert!(!data.compare().below_usual)
    }

    #[test]
    fn use_a_longer_history_only_for_comparable_days() {
        let mut entries = Intake::default();
        entries.days.push(vec![cup(500, 100, true)]);
        entries
            .days
            .extend((0..3).map(|_| vec![cup(450, 200, true)]));
        entries.days.extend((0..4).map(|_| vec![]));
        entries
            .days
            .extend((0..3).map(|_| vec![cup(460, 400, true)]));
        assert_eq!(entries.compare().samples, 3);
        entries.days.push(vec![cup(450, 400, true)]);
        let personal = entries.compare();
        assert_eq!((personal.samples, personal.typical), (7, Some(400)));
        assert!(personal.below_usual);
        entries.unknown_amount = true;
        let partial = entries.compare();
        assert_eq!(partial.recorded, Some(100));
        assert!(partial.unquantified);
        assert!(!partial.below_usual);
    }
    #[test]
    fn mixed_estimates_are_qualified_and_excluded_from_personal_reference() {
        let estimated = || Entry {
            estimate_high: Some(440),
            ..cup(500, 350, true)
        };
        let mut intake = Intake {
            days: vec![
                vec![estimated(), cup(900, 100, true)],
                vec![estimated()],
                vec![cup(500, 800, true)],
                vec![cup(500, 700, true)],
                vec![cup(500, 900, true)],
            ],
            last_minute: Some(900),
            ..Default::default()
        };
        let summary = intake.compare();
        assert_eq!(summary.recorded, Some(100));
        assert_eq!(
            (summary.estimate_low, summary.estimate_high),
            (Some(450), Some(540))
        );
        assert_eq!((summary.samples, summary.typical), (3, Some(800)));
        assert!(!summary.below_usual);
        intake.days[0].push(cup(501, 400, false));
        let measured = intake.compare();
        assert_eq!(measured.recorded, Some(500));
        assert_eq!(measured.estimate_low, None);
        intake.days[0] = vec![Entry {
            unquantified: true,
            ..cup(490, 0, true)
        }];
        let unknown = intake.compare();
        assert!(unknown.unquantified);
        assert!(!unknown.below_usual);
        assert_eq!(unknown.recorded, None);
    }

    #[test]
    fn distinct_entries_and_multiple_cups() {
        assert_eq!(
            daily_total(&[cup(500, 250, false), cup(870, 250, true)]),
            Some(500)
        );
        assert_eq!(
            daily_total(&[
                cup(500, 250, false),
                cup(499, 250, true),
                cup(501, 250, true)
            ]),
            Some(500)
        );
        assert_eq!(
            daily_total(&[cup(450, 220, true), cup(448, 180, false)]),
            Some(400)
        );
        assert_eq!(daily_total(&[cup(600, 0, true)]), Some(0));
    }
}
