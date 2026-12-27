use crate::model::*;
impl Pace {
    pub(crate) fn rhythm(self) -> (i32, i32) {
        match self {
            Self::Usual => (55, 5),
            Self::Light => (45, 8),
            Self::Long => (75, 5),
        }
    }
    pub(crate) fn label(self) -> &'static str {
        match self {
            Self::Usual => "常规",
            Self::Light => "舒缓",
            Self::Long => "长段专注",
        }
    }
}

impl Request {
    pub(crate) fn recommended(&self) -> Pace {
        if self
            .regulation
            .as_ref()
            .is_some_and(|body| body.hold_activity)
        {
            return Pace::Light;
        }
        match self.changes.energy.as_str() {
            "TIRED" => Pace::Light,
            "GOOD" => Pace::Long,
            "AUTO"
                if self.state == Some(crate::state::Status::Ease)
                    || self.regulation.as_ref().is_some_and(|body| body.light) =>
            {
                Pace::Light
            }
            _ if self.later >= 3 && self.later > self.done => Pace::Long,
            _ => Pace::Usual,
        }
    }
}
