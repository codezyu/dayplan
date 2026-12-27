//! Only explicit profile facts can match a card. Unknown values do not match false.
use crate::model::Profile;
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
#[derive(Deserialize)]
pub struct Knowledge {
    cards: Vec<Card>,
}
#[derive(Deserialize)]
struct Card {
    id: String,
    #[serde(rename = "when")]
    conditions: HashMap<String, Value>,
}
impl Knowledge {
    pub(crate) fn eligible(&self, profile: &Profile) -> HashSet<String> {
        let facts = json!({
            "age_band": if profile.age=="ADULT" {"18-60"} else {""},
            "adult": profile.age!="UNKNOWN",
            "age_18_64": matches!(profile.age.as_str(),"ADULT"|"MATURE"),
            "day_schedule":true, "screen_work":true, "usual_meals_known":true, "bedtime_known":true,
            "fluid_restriction": if profile.water {Some(false)} else {None},
            "movement_allowed":profile.movement, "exercise_allowed":profile.movement && profile.minutes>0,
            "outdoor_ok":profile.movement && profile.outdoor, "nap_preferred":profile.nap,
            "break_allowed":profile.short, "caffeine_used":profile.coffee
        });

        self.cards
            .iter()
            .filter(|card| {
                card.conditions
                    .iter()
                    .all(|(key, condition)| facts.get(key) == Some(condition))
            })
            .map(|card| card.id.clone())
            .collect()
    }
}
