package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.core.automation.TestAssertionKind
import com.wangzan101.mika.core.automation.TestAssertionSpec
import com.wangzan101.mika.core.automation.TestStepSpec
import com.wangzan101.mika.core.automation.TestPopupExpectation
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.util.UUID

@Composable
internal fun CaseAssertionEditor(
    steps: List<TestStepSpec>,
    assertions: List<TestAssertionSpec>,
    onChange: (List<TestAssertionSpec>) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var popupMenuOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TestAssertionSpec?>(null) }
    val actions = steps.filter { it.uiAction != null }
    fun placement(id: String?): String = if (id == null) "用例结束时" else
        actions.firstOrNull { it.id == id }?.let { "在「${it.instruction}」之后" } ?: "关联动作已取消选择"

    Text("断言（选填）", Modifier.padding(top = 12.dp), style = MikaType.Body)
    assertions.forEach { assertion ->
        val missingAction = assertion.afterStepId != null && actions.none { it.id == assertion.afterStepId }
        Text("${placement(assertion.afterStepId)} · ${assertion.description}", style = MikaType.Caption,
            color = if (missingAction) MikaTheme.colors.bad else MikaTheme.colors.ink2)
        Row {
            if (assertion.kind == TestAssertionKind.HARD) {
                TextButton(onClick = { editing = assertion }) { Text("编辑断言") }
            }
            TextButton(onClick = {
                onChange(assertions.filterNot { it.id == assertion.id })
                if (editing?.id == assertion.id) editing = null
            }) { Text("移除") }
        }
    }
    if (editing == null) TextButton(onClick = {
        editing = TestAssertionSpec("assert-${UUID.randomUUID()}", TestAssertionKind.HARD, "")
    }) { Text("添加断言") }

    editing?.let { assertion ->
        Box {
            TextButton(onClick = { popupMenuOpen = true }) { Text(assertion.popup.label()) }
            DropdownMenu(expanded = popupMenuOpen, onDismissRequest = { popupMenuOpen = false }) {
                (listOf<TestPopupExpectation?>(null) + TestPopupExpectation.entries).forEach { mode ->
                    DropdownMenuItem(text = { Text(mode.label()) }, onClick = {
                        editing = assertion.copy(popup = mode,
                            afterStepId = if (mode == null) assertion.afterStepId else assertion.afterStepId ?: actions.firstOrNull()?.id,
                            popupPackage = assertion.popupPackage.takeIf { mode != null },
                            popupButton = assertion.popupButton.takeIf { mode != null })
                        popupMenuOpen = false
                    })
                }
            }
        }
        Box {
            TextButton(onClick = { menuOpen = true }) { Text(placement(assertion.afterStepId)) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                (listOf<String?>(null).filter { assertion.popup == null } + actions.map { it.id }).forEach { id ->
                    DropdownMenuItem(text = { Text(placement(id)) }, onClick = {
                        editing = assertion.copy(afterStepId = id)
                        menuOpen = false
                    })
                }
            }
        }
        val popup = assertion.popup
        OutlinedTextField(assertion.expectedText.orEmpty(), { editing = assertion.copy(expectedText = it) },
            label = { Text(if (popup == null) "目标页面应出现的文字" else "弹窗标题或正文") }, singleLine = true)
        if (popup != null) {
            OutlinedTextField(assertion.popupButton.orEmpty(), { editing = assertion.copy(popupButton = it) },
                label = { Text("弹窗按钮文字（选填）") }, singleLine = true)
            OutlinedTextField(assertion.popupPackage.orEmpty(), { editing = assertion.copy(popupPackage = it) },
                label = { Text("弹窗来源包名（默认被测应用）") }, singleLine = true)
            if (assertion.afterStepId == null) Text("请先给用例添加一个固定操作。", style = MikaType.Caption)
        }
        val expected = assertion.expectedText?.trim()?.takeIf(String::isNotEmpty)
        val button = assertion.popupButton?.trim()?.takeIf(String::isNotEmpty)
        val ready = if (popup == null) expected != null
            else (expected != null || button != null) && actions.any { it.id == assertion.afterStepId }
        Row {
            TextButton(enabled = ready, onClick = {
                val title = if (popup == null) "确认出现「$expected」"
                    else listOfNotNull(popup.label(), expected, button?.let { "按钮「$it」" }).joinToString(" · ")
                val updated = assertion.copy(description = title, expectedText = expected,
                    popupPackage = assertion.popupPackage?.trim()?.takeIf(String::isNotEmpty), popupButton = button)
                onChange(if (assertions.any { it.id == updated.id }) assertions.map {
                    if (it.id == updated.id) updated else it
                } else assertions + updated)
                editing = null
            }) { Text("应用断言") }
            TextButton(onClick = { editing = null }) { Text("取消编辑") }
        }
    }
}

private fun TestPopupExpectation?.label(): String = when (this) {
    null -> "页面文字"
    TestPopupExpectation.Required -> "弹窗必须出现"
    TestPopupExpectation.Forbidden -> "弹窗不得出现"
    TestPopupExpectation.Allowed -> "允许弹窗出现"
}
