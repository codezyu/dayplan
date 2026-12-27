//! Compare cumulative intake at the same local time. Missing logs stay unknown.
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

const DUPLICATE_MINUTES: i32 = 5;

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct Intake {
    pub days: Vec<Vec<Entry>>,
    pub last_minute: Option<i32>,
}

#[derive(Deserialize)]
pub struct Entry {
    pub minute: i32,
    pub amount: i32,
    pub manual: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Amount {
    pub recorded: Option<i32>,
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
    for entry in entries {
        let (manual, system) = amounts.entry(entry.amount).or_default();
        if entry.manual {
            manual.push(entry.minute)
        } else {
            system.push(entry.minute)
        }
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
        let recorded = self.days.first().and_then(|v| daily_total(v));
        let mut prior: Vec<_> = self
            .days
            .iter()
            .skip(1)
            .take(7)
            .filter_map(|day| daily_total(day))
            .collect();
        prior.sort_unstable();
        let samples = prior.len();
        let typical = (samples >= 3).then(|| {
            let mid = samples / 2;
            ((prior[(samples - 1) / 2] as i64 + prior[mid] as i64) / 2) as i32
        });
        let below_usual = samples >= 3 && recorded.is_some_and(|x| x < prior[samples / 4]);
        Amount {
            recorded,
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
