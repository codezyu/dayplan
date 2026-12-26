//! Pure local scheduling. The Android layer owns dates, consent, persistence and delivery.
mod planner;

pub fn plan(input: &str) -> Result<String, serde_json::Error> {
    let request = serde_json::from_str(input)?;
    serde_json::to_string(&planner::schedule(request))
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
