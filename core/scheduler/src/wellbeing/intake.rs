//! Compare recorded amounts at the same local time. A missing log is not zero intake.
use serde::{Deserialize, Serialize};

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub struct Intake {
    pub local: Option<i32>,
    pub health: Option<i32>,
    pub history: Vec<i32>,
    pub last_minute: Option<i32>,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Amount {
    pub recorded: Option<i32>,
    pub typical: Option<i32>,
    pub samples: usize,
    pub below_usual: bool,
}
impl Intake {
    pub fn compare(&self) -> Amount {
        // Health Connect and the local log can describe the same meal or cup.
        let recorded = self.local.max(self.health);
        let mut prior: Vec<_> = self.history.iter().copied().take(7).collect();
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
    #[test]
    fn no_invented_deficit_or_duplicate_intake() {
        let mut data = Intake {
            history: vec![300, 900, 700, 600, 1600, 800, 1000],
            ..Default::default()
        };
        let missing = data.compare();
        assert_eq!(missing.recorded, None);
        assert_eq!(missing.typical, Some(800));
        assert!(!missing.below_usual);
        data.local = Some(250);
        data.health = Some(350);
        let actual = data.compare();
        assert_eq!(actual.recorded, Some(350));
        assert!(actual.below_usual);
        data.history.truncate(2);
        assert_eq!(data.compare().typical, None);
        assert!(!data.compare().below_usual);
    }
}
