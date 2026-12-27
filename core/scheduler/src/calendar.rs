//! Official mainland China days off and make-up workdays, by local civil date.
//! https://www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm
//! https://www.gov.cn/zhengce/zhengceku/202611/content_7085102.htm
use crate::model::Request;

struct Holiday {
    name: &'static str,
    first: &'static str,
    last: &'static str,
    makeup: &'static [&'static str],
}

const fn holiday(
    name: &'static str,
    first: &'static str,
    last: &'static str,
    makeup: &'static [&'static str],
) -> Holiday {
    Holiday {
        name,
        first,
        last,
        makeup,
    }
}

const HOLIDAYS: &[Holiday] = &[
    holiday("元旦", "2026-01-01", "2026-01-03", &["2026-01-04"]),
    holiday(
        "春节",
        "2026-02-15",
        "2026-02-23",
        &["2026-02-14", "2026-02-28"],
    ),
    holiday("清明节", "2026-04-04", "2026-04-06", &[]),
    holiday("劳动节", "2026-05-01", "2026-05-05", &["2026-05-09"]),
    holiday("端午节", "2026-06-19", "2026-06-21", &[]),
    holiday("中秋节", "2026-09-25", "2026-09-27", &[]),
    holiday(
        "国庆节",
        "2026-10-01",
        "2026-10-07",
        &["2026-09-20", "2026-10-10"],
    ),
    holiday("元旦", "2027-01-01", "2027-01-03", &[]),
    holiday(
        "春节",
        "2027-02-05",
        "2027-02-13",
        &["2027-01-31", "2027-02-14"],
    ),
    holiday("清明节", "2027-04-03", "2027-04-05", &[]),
    holiday("劳动节", "2027-05-01", "2027-05-05", &["2027-05-08"]),
    holiday("端午节", "2027-06-09", "2027-06-09", &[]),
    holiday("中秋节", "2027-09-15", "2027-09-15", &[]),
    holiday(
        "国庆节",
        "2027-10-01",
        "2027-10-07",
        &["2027-09-26", "2027-10-09"],
    ),
];

fn official(date: &str) -> Option<(&'static str, bool)> {
    HOLIDAYS.iter().find_map(|h| {
        if h.first <= date && date <= h.last {
            Some((h.name, false))
        } else if h.makeup.contains(&date) {
            Some((h.name, true))
        } else {
            None
        }
    })
}

#[derive(serde::Serialize)]
pub struct CalendarRange {
    name: &'static str,
    first: &'static str,
    last: &'static str,
    working: bool,
}

pub fn upcoming(date: &str) -> Vec<CalendarRange> {
    let mut entries = Vec::new();
    for h in HOLIDAYS {
        if h.last >= date {
            entries.push(CalendarRange {
                name: h.name,
                first: h.first,
                last: h.last,
                working: false,
            });
        }
        for &day in h.makeup {
            if day >= date {
                entries.push(CalendarRange {
                    name: h.name,
                    first: day,
                    last: day,
                    working: true,
                });
            }
        }
    }
    entries.sort_by_key(|e| e.first);
    entries
}

impl Request {
    /// A custom shift occupies only its chosen window, never a whole office day.
    pub(crate) fn office_day(&self) -> bool {
        self.changes.shift.is_none()
            && self
                .changes
                .workday
                .or_else(|| official(&self.date).map(|(_, work)| work))
                .unwrap_or_else(|| self.profile.days.contains(&self.weekday))
    }
    pub fn day_label(&self) -> String {
        let holiday = official(&self.date);
        let label = if self.changes.shift.is_some() {
            "加班"
        } else if let Some(work) = self.changes.workday {
            if work {
                "照常上班"
            } else {
                "个人休假"
            }
        } else if let Some((_, work)) = holiday {
            if work {
                "调休上班"
            } else {
                "放假"
            }
        } else if self.office_day() {
            "工作日"
        } else {
            "休息日"
        };
        match holiday {
            Some((name, _)) => format!("{name} · {label}"),
            None => label.to_string(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn switches_between_holidays_makeup_and_unlisted_dates() {
        assert_eq!(official("2026-10-07"), Some(("国庆节", false)));
        assert_eq!(official("2026-10-08"), None);
        assert_eq!(official("2026-10-10"), Some(("国庆节", true)));
        assert_eq!(official("2027-02-13"), Some(("春节", false)));
        assert_eq!(official("2027-02-14"), Some(("春节", true)));
        assert_eq!(official("2027-06-09"), Some(("端午节", false)));
        assert_eq!(official("2027-06-10"), None);
        assert_eq!(official("2028-02-05"), None);
        let next = upcoming("2026-12-27");
        assert_eq!(next[0].first, "2027-01-01");
        assert!(next[1].working);
        assert_eq!(next[1].first, "2027-01-31");
    }
}
