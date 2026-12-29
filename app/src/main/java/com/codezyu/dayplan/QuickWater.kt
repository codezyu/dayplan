package com.codezyu.dayplan

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import java.time.LocalDate

internal data class DrinkPrompt(val day: LocalDate? = null, val reminder: String? = null)

internal fun drinkButton(ml: Int?) = ml?.let { "已喝 $it ml" } ?: "已喝水"

internal fun drinkMillilitres(input: String) = input.trim().toIntOrNull()?.takeIf { it > 0 }

@Composable
internal fun WaterAmountField(
    text: String,
    initial: Boolean,
    modifier: Modifier = Modifier,
    change: (String) -> Unit,
) {
    val invalid = text.isNotBlank() && drinkMillilitres(text) == null
    OutlinedTextField(
        value = text,
        onValueChange = change,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        label = { Text(if (initial) "这次喝了多少" else "快捷饮水默认量") },
        suffix = { Text("毫升") },
        isError = invalid,
        supportingText = {
            Text(
                when {
                    invalid -> "请用大于 0 的整数填写毫升数。"
                    initial -> "本次按填写的量记录。下次点一下就记同样的量。"
                    else -> "用于首页、状态和通知的「已喝水」。留空后下次再问。"
                }
            )
        },
    )
}

@Composable
internal fun FirstDrinkDialog(vm: Assistant, prompt: DrinkPrompt) {
    var text by rememberSaveable(prompt) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val ml = drinkMillilitres(text)
    fun dismiss() {
        if (!vm.busy) vm.drinkPrompt = null
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("设置一次饮水量") },
        text = {
            WaterAmountField(text, true, Modifier.focusRequester(focus)) { text = it }
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(
                enabled = ml != null && !vm.busy,
                onClick = { if (ml != null) vm.quickWater(ml, prompt) },
            ) {
                Text("记录并设为默认")
            }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } },
    )
}
