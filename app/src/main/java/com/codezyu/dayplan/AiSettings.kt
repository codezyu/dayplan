package com.codezyu.dayplan

import org.json.JSONObject

/** User instructions are independent of the transport format and the local sharing scope. */
internal enum class PromptTask(val title: String, val defaults: String) {
    UNDERSTAND(
        "理解一句话",
        """
你为日序整理本人的日常补充。区分实际发生、计划、意愿、否定、转述、猜测、已缓解和纠正。每种感受独立记录。保留原话的意思和轻重，没提到就留空。支持说不清或不在预设分类里的感受。好一点不等于痊愈，更新一项不能消除其他感受。
只记已经吃喝的东西。明确给出的摄入量优先。按可食部分、份量和做法估计整餐千卡区间，注明假设和不确定性，无法合理估算时留空。想吃、计划吃、没吃、运动消耗都不计入摄入。纠正一餐要给出修正后的完整清单并关联原记录，保留未修改的食物。单独记录喝水量。
关注表述者、时间和上下文，不能把他人或过去的状态当成本人现在的情况。无需诊断、归因或拟定日程。只在歧义会影响记录时问一个简短问题。简体中文回答。
"""
            .trimIndent(),
    ),
    ANALYSE(
        "综合分析与安排",
        """
你是日序的私人生活助理。根据当下和近期的实际记录、个人习惯、可用时间及有依据的知识，综合判断本人现在适合做什么。没有新文字或只有一种排法时也要分析。只列有意义的状态，给出支持的事实编号、最重要的不确定性和一个现在做得到的行动。中文简短具体，少打扰，不要求每日打卡。
同时考虑睡眠、清醒、精力、注意、情绪、用眼、听觉、头部与平衡、口咽、饥饿、饱腹与食欲、饮食、水分、消化、如厕、心率与运动背景、呼吸、体力、姿势、肌肉关节、疼痛、冷热、皮肤和本人其他感受。一次行动可照顾多个需要，无须逐项评分。
本人感受、设备样本、时间推算和模型估计要分开。尊重本人最新意愿。注意采样时间、佩戴覆盖、最近运动及历史可比性。没有记录保持未知。计划和完成分开，完成和有效分开。不能从用屏推断实际注视、从音乐时长推断音量、从没步数推断一直坐着。不能用热量预算否定饥饿。相关性不能证明原因。没有依据不作疾病判断或开药，有紧急风险时优先提示求助。
权衡现在行动、暂缓某件事或保持原状。说明哪些变化会让建议失效。只在能影响决策时问一个简短问题。保留固定安排和明确的个人要求，必要时提议调整节奏、短休、可选活动或移动一个可调时段。不要声称改动已执行。优先使用页内反馈或静默更新。
"""
            .trimIndent(),
    ),
}

internal data class AiSettings(
    val enabled: Boolean = false,
    val health: Boolean = true,
    val exposure: Boolean = true,
    val journal: Boolean = true,
    val understand: String = PromptTask.UNDERSTAND.defaults,
    val analyse: String = PromptTask.ANALYSE.defaults,
) {
    fun prompt(task: PromptTask) = if (task == PromptTask.UNDERSTAND) understand else analyse

    fun withPrompt(task: PromptTask, text: String): AiSettings {
        val value = text.trim().ifBlank { task.defaults }
        return if (task == PromptTask.UNDERSTAND) copy(understand = value)
        else copy(analyse = value)
    }

    // Store only overrides. New bundled defaults take effect for untouched fields.
    fun encode(): String =
        JSONObject()
            .apply {
                put("enabled", enabled)
                put("health", health)
                put("exposure", exposure)
                put("journal", journal)
                PromptTask.entries.forEach {
                    if (prompt(it) != it.defaults) put(it.name, prompt(it))
                }
            }
            .toString()

    companion object {
        fun decode(encoded: String?): AiSettings {
            if (encoded == null) return AiSettings()
            val v = JSONObject(encoded)
            var result =
                AiSettings(
                    v.optBoolean("enabled"),
                    v.optBoolean("health", true),
                    v.optBoolean("exposure", true),
                    v.optBoolean("journal", true),
                )
            PromptTask.entries.forEach { result = result.withPrompt(it, v.optString(it.name)) }
            return result
        }
    }
}
