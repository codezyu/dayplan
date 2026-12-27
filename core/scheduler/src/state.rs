//! Personal trends for pacing, not a medical assessment. Each signal has its own
//! history. In particular, a missing value is never imputed from another metric.
use serde::{Deserialize, Serialize};

const MIN_SAMPLES: usize = 3;
const PERSONAL_SAMPLES: usize = 7;
const RECENT_DAYS: usize = 7;
const HISTORY_DAYS: usize = 28;
const SLEEP_MARGIN: i32 = 30;

#[derive(Debug, Default, Deserialize, Clone)]
#[serde(default, rename_all = "camelCase")]
pub struct Day {
    /// Day offset, not a sample index. Gaps in the Band timeline are common.
    pub days_ago: Option<usize>,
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
    pub sleep_window_days: usize,
    pub metrics: Vec<Comparison>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Comparison {
    pub key: &'static str,
    pub value: Option<i32>,
    pub median: Option<i32>,
    pub mad: Option<i32>,
    pub samples: usize,
    pub window_days: usize,
    pub delta: Option<i32>,
    /// Difference between the two non-overlapping historical medians. Excludes today.
    pub trend_delta: Option<i32>,
}

impl Comparison {
    fn outside(&self, lower: bool, cumulative: bool) -> Option<bool> {
        let floor = if cumulative {
            (self.median? / 10).max(1)
        } else {
            1
        };
        let spread = (2 * self.mad?).max(floor);
        let delta = self.delta?;
        Some(if lower { -delta } else { delta } > spread)
    }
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
    fn compare(&self, key: &'static str, metric: fn(&Day) -> Option<i32>) -> Comparison {
        let mut recent = Vec::new();
        let mut older = Vec::new();
        for (index, day) in self.history.iter().enumerate() {
            let age = day.days_ago.unwrap_or(index + 1);
            if let Some(value) = metric(day) {
                match age {
                    1..=RECENT_DAYS => recent.push(value),
                    age if age > RECENT_DAYS && age <= HISTORY_DAYS => older.push(value),
                    _ => (),
                }
            }
        }
        let (window_days, trend_delta) = if recent.len() + older.len() >= PERSONAL_SAMPLES {
            let trend = median(&recent)
                .zip(median(&older))
                .map(|(new, old)| new - old);
            recent.extend(older);
            (HISTORY_DAYS, trend)
        } else {
            (RECENT_DAYS, None)
        };
        let value = self.today.as_ref().and_then(metric);
        let center = median(&recent);
        let mad = center.and_then(|m| {
            let deviations: Vec<_> = recent.iter().map(|v| (v - m).abs()).collect();
            median(&deviations)
        });
        Comparison {
            key,
            value,
            median: center,
            mad,
            samples: recent.len(),
            window_days,
            delta: value.zip(center).map(|(v, m)| v - m),
            trend_delta,
        }
    }

    pub fn estimate(&self) -> Estimate {
        let sleep = self.compare("SLEEP", |d| d.sleep_minutes);
        let awake_minutes = self.compare("AWAKE", |d| d.awake_minutes);
        let resting_hr = self.compare("RESTHR", |d| d.resting_hr);
        let night_hr = self.compare("NIGHTHR", |d| d.night_hr);
        let hrv_ms = self.compare("HRV", |d| d.hrv);
        let stress_avg = self.compare("STRESS", |d| d.stress);
        let sleep_delta = sleep.delta;
        let short = sleep_delta.is_some_and(|d| d < -SLEEP_MARGIN);
        let mut signals = Vec::new();
        if short {
            signals.push(Signal::ShortSleep)
        }
        let awake = awake_minutes.outside(false, false);
        if awake == Some(true) {
            signals.push(Signal::Awake)
        }

        // Correlated cardiac measurements count once, not as three votes.
        let rest = resting_hr.outside(false, false);
        let overnight = night_hr.outside(false, false);
        let hrv = hrv_ms.outside(true, false);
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

        let stress = stress_avg.outside(false, false);
        if stress == Some(true) {
            signals.push(Signal::Stress)
        }

        // An unfinished day may already exceed a typical day. It can never
        // prove that activity is low. Do not convert steps into exercise minutes.
        // These daily totals are not displayed as time-of-day references.
        let above = |get| self.compare("", get).outside(false, true) == Some(true);
        let activity = if above(|d| d.steps) {
            Some(Signal::Steps)
        } else if above(|d| d.active_minutes) {
            Some(Signal::ActiveMinutes)
        } else if above(|d| d.energy_kcal) {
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
            sleep_median: sleep.median,
            sleep_count: sleep.samples,
            sleep_delta,
            sleep_window_days: sleep.window_days,
            metrics: [
                sleep,
                awake_minutes,
                resting_hr,
                night_hr,
                hrv_ms,
                stress_avg,
            ]
            .into_iter()
            .filter(|m| m.value.is_some())
            .collect(),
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
        assert_eq!(state.sleep_count, 7);
        assert_eq!(state.sleep_window_days, 28);
        assert_eq!(state.sleep_median, Some(450));
        assert_eq!(state.sleep_delta, Some(-70));
        assert_eq!(state.status, Status::Ease);
        assert_eq!(state.signals, vec![Signal::ShortSleep]);
    }

    #[test]
    fn baseline_uses_real_days_and_an_independent_window_per_metric() {
        let mut w = Window {
            today: Some(Day {
                sleep_minutes: Some(360),
                resting_hr: Some(63),
                night_hr: Some(80),
                ..Default::default()
            }),
            history: vec![],
        };
        for (age, sleep) in [
            (0, 900),
            (1, 390),
            (2, 405),
            (7, 415),
            (8, 420),
            (12, 430),
            (20, 440),
            (28, 455),
            (29, 900),
        ] {
            w.history.push(Day {
                days_ago: Some(age),
                sleep_minutes: Some(sleep),
                resting_hr: (age <= 12).then_some(if age > 7 { 90 } else { 60 }),
                night_hr: (age > 7).then_some(70),
                ..Default::default()
            })
        }
        let e = w.estimate();
        assert_eq!(e.metrics.len(), 3);
        let s = &e.metrics[0];
        assert_eq!((s.key, s.samples, s.window_days), ("SLEEP", 7, 28));
        assert_eq!((s.median, s.mad, s.delta), (Some(420), Some(15), Some(-60)));
        // Recent median 405, earlier median 435.
        assert_eq!(s.trend_delta, Some(-30));
        let h = &e.metrics[1];
        assert_eq!((h.key, h.samples, h.window_days), ("RESTHR", 3, 7));
        assert_eq!((h.median, h.mad, h.delta), (Some(60), Some(0), Some(3)));
        assert_eq!(h.trend_delta, None);
        let n = &e.metrics[2];
        assert_eq!(n.key, "NIGHTHR");
        assert_eq!((n.samples, n.median, n.mad, n.delta), (0, None, None, None));
    }

    #[test]
    fn long_history_keeps_the_signed_change_and_excludes_older_samples() {
        let mut w = window(Day {
            sleep_minutes: Some(490),
            steps: Some(0),
            ..Default::default()
        });
        w.history = vec![test_day(); 33];
        for day in w.history.iter_mut().take(7) {
            day.sleep_minutes = Some(465)
        }
        let e = w.estimate();
        assert_eq!(e.sleep_count, 28);
        assert_eq!(e.metrics.len(), 1);
        assert_eq!(e.metrics[0].trend_delta, Some(15));
        assert_eq!(e.metrics[0].delta, Some(40));
        assert!(e.signals.is_empty());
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
