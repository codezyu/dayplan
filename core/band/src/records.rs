//! Huawei fitness records. Layouts adapted from Gadgetbridge 0.95.1
//! FitnessData.MessageData, HuaweiSampleProvider and HuaweiTruSleepParser.
//! SPDX-License-Identifier: AGPL-3.0-or-later
use crate::Result;
use serde::{Deserialize, Serialize};

/// Seconds since Unix epoch, metric, value. Minute deltas and daily totals have different keys.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Point(pub i64, pub String, pub i32);
/// [start, end), stage and source priority.
/// 0 unknown phase, 1 light, 2 REM, 3 deep, 4 awake, 5 explicit nap.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct Stage(pub i64, pub i64, pub u8, pub u8);

#[derive(Default, Deserialize)]
#[serde(default)]
pub struct Batch {
    pub points: Vec<Point>,
    pub stages: Vec<Stage>,
    pub minutes: Vec<(i64, String)>,
    pub legacy: Vec<(u8, String)>,
    pub status: Option<String>,
    pub sequences: Vec<(i64, String)>,
}

fn bytes(hex: &str) -> Result<Vec<u8>> {
    if !hex.is_ascii() || hex.len() % 2 != 0 {
        return Err("记录长度有误".into());
    }
    (0..hex.len())
        .step_by(2)
        .map(|i| Ok(u8::from_str_radix(&hex[i..i + 2], 16)?))
        .collect()
}

fn decode_minute(t: i64, data: &[u8], into: &mut Vec<Point>) -> Result<()> {
    let mut raw = data.iter().copied();
    let mut take = || raw.next().ok_or("不完整的活动记录");
    let flags = take()?;
    let extended = if flags & 128 != 0 { take()? } else { 0 };
    for bit in 0..7 {
        if flags & (1 << bit) == 0 {
            continue;
        }
        let value = if bit >= 5 {
            take()? as i32
        } else {
            u16::from_be_bytes([take()?, take()?]) as i32
        };
        let name = match bit {
            1 => "steps",
            2 => "energy", // calories (cal), not the integer kcal exposed by the daily summary
            3 => "distance",
            6 if (1..255).contains(&value) => "hr",
            _ => continue,
        };
        if value != 65535 {
            into.push(Point(t, name.into(), value));
        }
    }
    for bit in 0..8 {
        if extended & (1 << bit) == 0 {
            continue;
        }
        let value = take()? as i32;
        match bit {
            0 if (1..=100).contains(&value) => into.push(Point(t, "spo2".into(), value)),
            1 if (1..255).contains(&value) => into.push(Point(t, "rest".into(), value)),
            _ => (),
        }
    }
    Ok(())
}

impl Batch {
    pub fn expand(mut self) -> Result<(Vec<Point>, Vec<Stage>)> {
        for (t, text) in self.minutes {
            decode_minute(t, &bytes(&text)?, &mut self.points)?;
        }
        for (kind, text) in self.legacy {
            let stage = match kind {
                6 => 1,
                7 => 3,
                _ => continue,
            };
            let raw = bytes(&text)?;
            let start = u32::from_be_bytes(raw.get(..4).ok_or("睡眠时间缺失")?.try_into()?) as i64;
            let seconds =
                60 * u16::from_be_bytes(raw.get(4..6).ok_or("睡眠时长缺失")?.try_into()?) as i64;
            if seconds > 0 {
                self.stages.push(Stage(start, start + seconds, stage, 1));
            }
        }
        if let Some(status) = self.status {
            // A TruSleep interval reports no stages. Never mislabel it as light sleep.
            for row in bytes(&status)?.chunks_exact(16) {
                let start = u32::from_le_bytes(row[..4].try_into()?) as i64;
                let end = u32::from_le_bytes(row[4..8].try_into()?) as i64;
                if start > 0 && end > start {
                    self.stages.push(Stage(start, end, 0, 0));
                }
            }
        }
        for (mut t, text) in self.sequences {
            for row in bytes(&text)?.chunks_exact(8) {
                let duration = u32::from_le_bytes(row[0..4].try_into()?) as i64;
                if duration == 0 || duration > 86400 || duration % 60 != 0 {
                    continue;
                }
                if (1..=5).contains(&row[4]) {
                    self.stages.push(Stage(t, t + duration, row[4], 2));
                }
                t += duration;
            }
        }
        Ok((self.points, self.stages))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unsigned_heart_and_optional_fields() {
        let mut points = vec![];
        decode_minute(42, &[0xce, 3, 0, 48, 0, 7, 0, 32, 165, 99, 58], &mut points).unwrap();
        assert_eq!(
            points,
            vec![
                Point(42, "steps".into(), 48),
                Point(42, "energy".into(), 7),
                Point(42, "distance".into(), 32),
                Point(42, "hr".into(), 165),
                Point(42, "spo2".into(), 99),
                Point(42, "rest".into(), 58)
            ]
        );
        assert!(decode_minute(0, &[0x82], &mut points).is_err());
    }
    #[test]
    fn duration_over_nine_hours_and_no_invented_stages() {
        let b = Batch {
            legacy: vec![(6, "000000010258".into())],
            status: Some("10000000200000000000000000000000".into()),
            ..Batch::default()
        };
        assert_eq!(
            b.expand().unwrap().1,
            vec![Stage(1, 36001, 1, 1), Stage(16, 32, 0, 0)]
        );
    }
    #[test]
    fn extended_phases_do_not_shift_after_unknown_stage() {
        let b = Batch {
            sequences: vec![(
                100,
                "3c000000010000003c000000090000007800000002000000".into(),
            )],
            ..Batch::default()
        };
        assert_eq!(
            b.expand().unwrap().1,
            vec![Stage(100, 160, 1, 2), Stage(220, 340, 2, 2)]
        );
    }
}
