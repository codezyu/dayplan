//! Daily state for the UI. Health observations, planned work and confirmed actions
//! retain their distinct meanings. No calorie deficit or medical score is inferred.
pub(crate) mod exposure;
mod hydration;
pub(crate) mod intake;

use crate::{
    model::{Plan, Profile},
    state::Status,
    Knowledge,
};
use exposure::{Exposure, Span};
pub use hydration::Hydration;
use intake::{Amount, Intake};
use serde::{Deserialize, Serialize};
fn is_meal(k: crate::model::Kind) -> bool {
    use crate::model::Kind;
    matches!(k, Kind::Breakfast | Kind::Lunch | Kind::Dinner)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Input {
    #[serde(default)]
    pub hold_activity: bool,
    #[serde(default)]
    pub physiology: crate::body::Observations,
    pub now_seconds: i32,
    pub plan: Plan,
    pub previous: Option<Plan>,
    pub phone: Option<Vec<Span>>,
    #[serde(default)]
    pub away_from_computer: Vec<(i32, i32)>,
    pub music_seconds: Option<i32>,
    pub playing_seconds: Option<i32>,
    pub status: Status,
    pub profile: Profile,
    pub no_exercise: bool,
    pub steps: Option<i32>,
    #[serde(default)]
    pub recent_motion: bool,
    pub active_kcal: Option<i32>,
    pub total_kcal: Option<i32>,
    #[serde(default)]
    pub water: Intake,
    #[serde(default)]
    pub energy: Intake,
    #[serde(default)]
    pub done: Vec<String>,
    #[serde(default)]
    pub meal_names: Vec<String>,
    #[serde(default)]
    pub food_groups: Vec<String>,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Board {
    pub knowledge_ids: Vec<String>,
    pub body: crate::body::Assessment,
    pub exposure: Exposure,
    pub water: Amount,
    pub hydration: Hydration,
    pub energy: Amount,
    pub meals_due: usize,
    pub meals_done: usize,
    pub steps: Option<i32>,
    pub active_kcal: Option<i32>,
    pub total_kcal: Option<i32>,
    pub advice: Vec<()>,
}
impl Input {
    pub fn assess(&self, knowledge: &Knowledge) -> Board {
        let at = self.now_seconds / 60;
        let exposure = exposure::estimate(self);
        let water = self.water.compare();
        let energy = self.energy.compare();
        let hydration = Hydration::estimate(self, &water);
        let body = crate::body::observe(self);
        let mut eligible = knowledge.eligible(&self.profile);
        if self.no_exercise || self.hold_activity {
            eligible.retain(|id| !id.starts_with('M'));
        }
        let meals: Vec<_> = self
            .plan
            .items
            .iter()
            .filter(|b| is_meal(b.kind) && b.start <= at)
            .collect();
        let advice = vec![];
        let mut knowledge_ids: Vec<String> = eligible.into_iter().collect();
        knowledge_ids.sort();
        Board {
            knowledge_ids,
            body,
            exposure,
            water,
            hydration,
            energy,
            meals_due: meals.len(),
            meals_done: self
                .plan
                .items
                .iter()
                .filter(|m| is_meal(m.kind) && self.done.contains(&m.id))
                .count(),
            active_kcal: self.active_kcal,
            total_kcal: self.total_kcal,
            steps: self.steps,
            advice,
        }
    }
}
