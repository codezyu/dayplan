//! JNI and JSON boundary. The standalone scheduler never accesses Android or a file.
use dayplan_scheduler::{self as engine, model::Plan, state::Window, Knowledge};
use serde_json::{json, Value};
use std::sync::OnceLock;

fn knowledge() -> &'static Knowledge {
    static PACK: OnceLock<Knowledge> = OnceLock::new();
    PACK.get_or_init(|| {
        serde_json::from_str(include_str!("../../app/src/main/assets/knowledge.json"))
            .expect("bundled knowledge format")
    })
}

pub fn plan(input: &str) -> Result<String, serde_json::Error> {
    let mut body: Value = serde_json::from_str(input)?;
    let op = body["op"].take();
    match op.as_str() {
        Some("similar") => {
            let input: engine::similar::Input = serde_json::from_value(body)?;
            serde_json::to_string(&engine::similar::estimate(&input))
        }
        Some("wellbeing") => {
            let input: engine::wellbeing::Input = serde_json::from_value(body)?;
            serde_json::to_string(&input.assess(knowledge()))
        }
        Some("calendar") => {
            let req: engine::model::Request = serde_json::from_value(body)?;
            serde_json::to_string(
                &json!({"label":req.day_label(),"upcoming":engine::upcoming(&req.date)}),
            )
        }
        Some("estimate") => {
            serde_json::to_string(&serde_json::from_value::<Window>(body)?.estimate())
        }
        Some("choices") => serde_json::to_string(&engine::candidates(
            &serde_json::from_value(body)?,
            knowledge(),
        )),
        Some("relocate") => {
            let original: Plan = serde_json::from_value(body["plan"].take())?;
            let now = serde_json::from_value(body["offset"].take())?;
            let at = serde_json::from_value(body["at"].take())?;
            let item = body["itemId"].as_str().unwrap_or_default();
            serde_json::to_string(&engine::relocate(original, item, now, at))
        }
        Some("merge") => {
            let new: Plan = serde_json::from_value(body["plan"].take())?;
            let old: Plan = serde_json::from_value(body["previous"].take())?;
            let now = serde_json::from_value(body["offset"].take())?;
            serde_json::to_string(&engine::preserve_elapsed(new, &old, now))
        }
        Some("respond") => {
            let response = serde_json::from_value(body["response"].take())?;
            let id: String = serde_json::from_value(body["itemId"].take())?;
            match engine::respond(serde_json::from_value(body)?, knowledge(), &id, response) {
                Ok(result) => serde_json::to_string(&result),
                Err(message) => serde_json::to_string(&json!({"error":message})),
            }
        }
        _ => serde_json::to_string(&engine::schedule(
            &serde_json::from_value(body)?,
            knowledge(),
        )),
    }
}

#[cfg(target_os = "android")]
mod bridge {
    use jni::{
        objects::{JObject, JString},
        sys::jstring,
        JNIEnv,
    };

    #[no_mangle]
    pub extern "system" fn Java_com_codezyu_dayplan_NativePlan_generate(
        mut env: JNIEnv,
        _this: JObject,
        input: JString,
    ) -> jstring {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
            || -> Result<jstring, Box<dyn std::error::Error>> {
                let request: String = env.get_string(&input)?.into();
                let response = super::plan(&request)?;
                Ok(env.new_string(response)?.into_raw())
            },
        ));
        match result {
            Ok(Ok(output)) => output,
            _ => {
                let _ = env.throw_new("java/lang/IllegalArgumentException", "无法解析排程输入");
                std::ptr::null_mut()
            }
        }
    }
}
