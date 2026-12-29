//! Place sessions on their waking date without inferring unobserved sleep.
use crate::records::Stage;
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};

#[derive(Serialize, Default, Debug, PartialEq)]
pub struct Session {
    pub start: i64,
    pub end: i64,
    pub recorded: i64,
    pub awake: i64,
    pub unspecified: i64,
    pub nap: bool,
    pub phases: Vec<Stage>,
}

/// Merge duplicate and overlapping pages. The most detailed record wins at each instant.
/// Use an event sweep so a long window does not require a per-second allocation.
pub fn sessions(rows: Vec<Stage>) -> Vec<Session> {
    let mut events: BTreeMap<i64, Vec<(bool, usize)>> = BTreeMap::new();
    for (i, s) in rows.iter().enumerate() {
        if s.1 <= s.0 {
            continue;
        }
        events.entry(s.0).or_default().push((true, i));
        events.entry(s.1).or_default().push((false, i));
    }
    let mut active = BTreeSet::new();
    let mut prev = 0;
    let mut out: Vec<Session> = vec![];
    for (time, changes) in events {
        if let Some(&(_, _, i)) = active.last() {
            let Stage(_, _, phase, source) = rows[i];
            let nap = phase == 5;
            // Keep separated fragments in the same night, but leave unobserved gaps blank.
            if out
                .last()
                .is_none_or(|s| prev - s.end > 90 * 60 || s.nap != nap)
            {
                out.push(Session {
                    start: prev,
                    nap,
                    ..Session::default()
                });
            }
            let s = out.last_mut().unwrap();
            s.end = time;
            let seconds = time - prev;
            if phase == 4 {
                s.awake += seconds;
            } else {
                s.recorded += seconds;
            }
            if phase == 0 {
                s.unspecified += seconds;
            }
            if let Some(last) = s
                .phases
                .last_mut()
                .filter(|p| p.1 == prev && p.2 == phase && p.3 == source)
            {
                last.1 = time;
            } else {
                s.phases.push(Stage(prev, time, phase, source));
            }
        }
        for (enter, i) in changes {
            let key = (rows[i].3, rows[i].0, i);
            if enter {
                active.insert(key);
            } else {
                active.remove(&key);
            }
        }
        prev = time;
    }
    out.retain(|s| s.recorded > 0);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn overlay_no_double_count() {
        let v = sessions(vec![
            Stage(1, 601, 0, 0),
            Stage(1, 301, 1, 1),
            Stage(241, 361, 4, 2),
            Stage(361, 421, 2, 2),
        ]);
        assert_eq!(
            (v[0].recorded, v[0].awake, v[0].unspecified),
            (480, 120, 180)
        );
        assert_eq!(v[0].phases.len(), 4);
    }
    #[test]
    fn gaps_and_naps() {
        let v = sessions(vec![
            Stage(1, 101, 1, 1),
            Stage(121, 161, 3, 1),
            Stage(170, 250, 5, 2),
            Stage(6000, 6300, 0, 0),
        ]);
        assert_eq!(v.len(), 3);
        assert_eq!(v[0].recorded, 140);
        assert!(v[1].nap);
        assert_eq!(v[2].unspecified, 300);
    }
}
