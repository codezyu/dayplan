use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
pub const DAY: i32 = 1440;
pub type Minute = i32;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Profile {
    pub wake: Minute,
    pub breakfast: Minute,
    pub dinner: Minute,
    pub office: Minute,
    pub lunch: Minute,
    pub rest_start: Minute,
    pub resume: Minute,
    pub leave: Minute,
    pub bed: Minute,
    pub days: Vec<i32>,
    pub commute: Minute,
    pub short: bool,
    pub net: Option<Minute>,
    pub age: String,
    pub water: bool,
    pub movement: bool,
    pub nap: bool,
    pub outdoor: bool,
    pub coffee: bool,
    pub minutes: Minute,
    pub personal: Minute,
    pub goal: String,
    pub has_messages: bool,
}

impl Profile {
    pub fn night(&self) -> Minute {
        if self.bed < self.wake {
            self.bed + DAY
        } else {
            self.bed
        }
    }
}
#[derive(Deserialize, Serialize, Clone, Copy)]
pub struct Shift {
    pub start: Minute,
    pub end: Minute,
}

#[derive(Deserialize, Serialize, Clone, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct Changes {
    pub workday: Option<bool>,
    pub shift: Option<Shift>,
    pub overtime: Option<Minute>,
    pub extra: Minute,
    pub net: Option<Minute>,
    pub no_exercise: bool,
    pub events: Vec<Event>,
    pub skipped: HashSet<String>,
    pub deferred: HashMap<String, Minute>,
    pub energy: String,
}
#[derive(Deserialize, Serialize, Clone)]
pub struct Event {
    pub start: Minute,
    pub end: Minute,
    pub name: String,
    pub working: bool,
}

#[derive(Deserialize, Clone, Copy, Serialize, PartialEq, Eq, Debug)]
#[serde(rename_all = "UPPERCASE")]
pub enum Pace {
    Usual,
    Light,
    Long,
}

#[derive(Deserialize)]
pub struct Request {
    pub profile: Profile,
    pub date: String,
    pub weekday: i32,
    pub changes: Changes,
    pub pace: Option<Pace>,
    pub state: Option<crate::state::Status>,
    pub regulation: Option<crate::body::Regulation>,
    pub previous: Option<Plan>,
    #[serde(default)]
    pub offset: Minute,
    pub later: i32,
    pub done: i32,
}
#[derive(Serialize, Deserialize, Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[serde(rename_all = "UPPERCASE")]
pub enum Kind {
    Start,
    Breakfast,
    Go,
    Work,
    Pause,
    Lunch,
    Inbox,
    Nap,
    Home,
    Dinner,
    Move,
    Goal,
    Free,
    Wind,
    Sleep,
    Event,
    Extra,
    Quiet,
}
#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
pub struct Block {
    pub id: String,
    pub kind: Kind,
    pub start: Minute,
    pub end: Minute,
    pub title: String,
    pub note: String,
    pub why: String,
    pub ids: Vec<String>,
    pub fixed: bool,
    pub work: bool,
    pub notify: bool,
}
pub(crate) fn span(
    id: impl Into<String>,
    kind: Kind,
    title: impl Into<String>,
    start: Minute,
    end: Minute,
    note: impl Into<String>,
) -> Block {
    Block {
        id: id.into(),
        kind,
        start,
        end,
        title: title.into(),
        note: note.into(),
        why: "结合你的作息和可用时间安排。".into(),
        ids: vec![],
        fixed: false,
        work: false,
        notify: true,
    }
}
impl Block {
    pub(crate) fn fixed(mut self, working: bool) -> Self {
        self.fixed = true;
        self.work = working;
        self.why = "你指定的时段或时长，调整计划时优先保留。".into();
        self
    }
    pub(crate) fn quiet(mut self) -> Self {
        self.notify = false;
        self
    }
    pub(crate) fn evidence(mut self, ids: &[&'static str]) -> Self {
        self.ids = ids.iter().copied().map(str::to_owned).collect();
        self
    }
}

#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
pub struct Plan {
    pub date: String,
    #[serde(default, rename = "dayLabel")]
    pub day_label: String,
    pub pace: Pace,
    pub ai: bool,
    pub issues: Vec<String>,
    pub notes: Vec<String>,
    pub items: Vec<Block>,
}

pub(crate) fn clock(m: Minute) -> String {
    format!("{:02}:{:02}", m.rem_euclid(DAY) / 60, m.rem_euclid(60))
}
