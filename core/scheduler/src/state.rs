//! Personal trends for pacing, not a medical assessment. Each signal has its own
//! history. In particular, a missing value is never imputed from another metric.
use serde::{Deserialize, Serialize};

const MIN_SAMPLES: usize = 3;
const SLEEP_MARGIN: i32 = 30;

#[derive(Debug, Default, Deserialize, Clone)]
#[serde(default, rename_all = "camelCase")]
pub struct Day {
    pub sleep_minutes: Option<i32>,
    pub awake_minutes: Option<i32>,
    pub resting_hr: Option<i32>,
    pub night_hr: Option<i32>,
    pub hrv: Option<i32>,
    pub stress: Option<i32>,
    pub steps: Option<i32>,
    pub active_minutes: Option<i32>,
    pub energy_kcal: Option<i32>,
}
#[derive(Debug, Deserialize)]
pub struct Window {
    pub today: Option<Day>,
    /// Previous local days, newest first. Excludes today's measurements.
    pub history: Vec<Day>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "UPPERCASE")]
pub enum Status {
    Unknown,
    Usual,
    Watch,
    Ease,
}

#[derive(Debug, Serialize, Deserialize, PartialEq, Eq, Clone, Copy)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Signal {
    ShortSleep,
    Awake,
    RestingHr,
    NightHr,
    Hrv,
    Stress,
    Steps,
    ActiveMinutes,
    EnergyKcal,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Estimate {
    pub status: Status,
    pub signals: Vec<Signal>,
    pub sleep_median: Option<i32>,
    pub sleep_count: usize,
    pub sleep_delta: Option<i32>,
}

// Resistant reference for a short personal window. The two-MAD envelope and
// rounding floor are conservative scheduling choices, not clinical cut-offs.
pub(crate) fn median(samples: &[i32]) -> Option<i32> {
    if samples.len() < MIN_SAMPLES {
        return None;
    }
    let mut sorted = samples.to_vec();
    sorted.sort_unstable();
    let mid = sorted.len() / 2;
    Some(((sorted[mid] as i64 + sorted[(sorted.len() - 1) / 2] as i64) / 2) as i32)
}

impl Window {
    fn samples(&self, metric: fn(&Day) -> Option<i32>) -> Vec<i32> {
        self.history.iter().take(7).filter_map(metric).collect()
    }
    fn outside(
        &self,
        metric: fn(&Day) -> Option<i32>,
        lower: bool,
        cumulative: bool,
    ) -> Option<bool> {
        let current = metric(self.today.as_ref()?)?;
        let prior = self.samples(metric);
        let center = median(&prior)?;
        let deviations: Vec<_> = prior.iter().map(|v| (v - center).abs()).collect();
        let floor = if cumulative { (center / 10).max(1) } else { 1 };
        let spread = (2 * median(&deviations)?).max(floor);
        let change = if lower {
            center - current
        } else {
            current - center
        };
        Some(change > spread)
    }

    pub fn estimate(&self) -> Estimate {
        let sleeps = self.samples(|d| d.sleep_minutes);
        let sleep_count = sleeps.len();
        let sleep_median = median(&sleeps);
        let sleep_delta = self
            .today
            .as_ref()
            .and_then(|day| day.sleep_minutes)
            .zip(sleep_median)
            .map(|(x, m)| x - m);
        let short = sleep_delta.is_some_and(|d| d < -SLEEP_MARGIN);
        let mut signals = Vec::new();
        if short {
            signals.push(Signal::ShortSleep)
        }
        let awake = self.outside(|d| d.awake_minutes, false, false);
        if awake == Some(true) {
            signals.push(Signal::Awake)
        }

        // Correlated cardiac measurements count once, not as three votes.
        let rest = self.outside(|d| d.resting_hr, false, false);
        let overnight = self.outside(|d| d.night_hr, false, false);
        let hrv = self.outside(|d| d.hrv, true, false);
        if rest == Some(true) {
            signals.push(Signal::RestingHr)
        }
        if overnight == Some(true) {
            signals.push(Signal::NightHr)
        }
        if hrv == Some(true) {
            signals.push(Signal::Hrv)
        }
        let cardiac = [rest, overnight, hrv].contains(&Some(true));

        let stress = self.outside(|d| d.stress, false, false);
        if stress == Some(true) {
            signals.push(Signal::Stress)
        }

        // An unfinished day may already exceed a typical day. It can never
        // prove that activity is low. Do not convert steps into exercise minutes.
        let activity = if self.outside(|d| d.steps, false, true) == Some(true) {
            Some(Signal::Steps)
        } else if self.outside(|d| d.active_minutes, false, true) == Some(true) {
            Some(Signal::ActiveMinutes)
        } else if self.outside(|d| d.energy_kcal, false, true) == Some(true) {
            Some(Signal::EnergyKcal)
        } else {
            None
        };
        let groups = [
            short || awake == Some(true),
            cardiac,
            stress == Some(true),
            activity.is_some(),
        ]
        .iter()
        .filter(|&&flag| flag)
        .count();
        if let Some(signal) = activity {
            signals.push(signal)
        }
        let status = if short || groups >= 2 {
            Status::Ease
        } else if groups > 0 {
            Status::Watch
        } else if sleep_delta.is_some()
            || [rest, overnight, hrv, stress, awake]
                .iter()
                .any(Option::is_some)
        {
            Status::Usual
        } else {
            Status::Unknown
        };
        Estimate {
            status,
            signals,
            sleep_median,
            sleep_count,
            sleep_delta,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn test_day() -> Day {
        Day {
            sleep_minutes: Some(450),
            resting_hr: Some(65),
            night_hr: Some(61),
            hrv: Some(45),
            stress: Some(35),
            steps: Some(6000),
            ..Default::default()
        }
    }
    fn window(d: Day) -> Window {
        Window {
            today: Some(d),
            history: vec![test_day(); 7],
        }
    }
    #[test]
    fn missing_data_is_not_a_normal_day() {
        let mut w = window(Day::default());
        assert_eq!(w.estimate().status, Status::Unknown);
        w.today = Some(test_day());
        w.history.truncate(2);
        assert_eq!(w.estimate().status, Status::Unknown);
        assert_eq!(w.estimate().sleep_count, 2);
        w.today = None;
        assert_eq!(w.estimate().sleep_delta, None);
    }
    #[test]
    fn compares_sleep_to_prior_nights_only() {
        let mut w = window(Day {
            sleep_minutes: Some(380),
            ..Default::default()
        });
        w.history[0].sleep_minutes = None;
        w.history.push(Day {
            sleep_minutes: Some(100),
            ..Default::default()
        });
        let state = w.estimate();
        assert_eq!(state.sleep_count, 6);
        assert_eq!(state.sleep_median, Some(450));
        assert_eq!(state.sleep_delta, Some(-70));
        assert_eq!(state.status, Status::Ease);
        assert_eq!(state.signals, vec![Signal::ShortSleep]);
    }
    #[test]
    fn one_atypical_night_and_rounding_do_not_control_recovery() {
        let mut w = window(Day {
            resting_hr: Some(66),
            stress: Some(36),
            steps: Some(6010),
            ..test_day()
        });
        w.history[1].sleep_minutes = Some(730);
        w.history[3].resting_hr = Some(95);
        let ordinary = w.estimate();
        assert_eq!(ordinary.sleep_median, Some(450));
        assert_eq!(ordinary.status, Status::Usual);
        w.today.as_mut().unwrap().resting_hr = Some(70);
        assert_eq!(w.estimate().status, Status::Watch);
    }

    #[test]
    fn a_single_domain_does_not_imply_fatigue() {
        let mut w = window(Day {
            resting_hr: Some(71),
            night_hr: Some(68),
            hrv: Some(39),
            ..test_day()
        });
        assert_eq!(w.estimate().status, Status::Watch);
        w.today.as_mut().unwrap().stress = Some(50);
        assert_eq!(w.estimate().status, Status::Ease);
    }
    #[test]
    fn partial_days_and_missing_metrics() {
        let mut w = window(Day {
            steps: Some(0),
            ..test_day()
        });
        assert_eq!(w.estimate().status, Status::Usual);
        w.today.as_mut().unwrap().steps = Some(7000);
        assert_eq!(w.estimate().status, Status::Watch);
        w.today.as_mut().unwrap().awake_minutes = Some(5);
        assert_eq!(w.estimate().status, Status::Watch);
        for d in &mut w.history {
            d.awake_minutes = Some(0)
        }
        assert_eq!(w.estimate().status, Status::Ease);
    }
}
