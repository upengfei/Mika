package com.wangzan101.mika.testworkspace

import com.wangzan101.mika.core.automation.TestModelPolicy
import com.wangzan101.mika.core.automation.TestStepSpec
import com.wangzan101.mika.core.automation.TestTaskContract
import com.wangzan101.mika.core.automation.TestUiAction
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.replay.RouteRecorder
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import com.wangzan101.mika.core.record.RunEvent

/** Builds a replayable case from successful UI actions without copying screen contents or typed values. */
object TestCaseDraft {
    fun fromExploration(contract: TestTaskContract, events: List<RunEvent>, id: String): TestTaskContract? {
        val draft = fromRun(contract.command, events.filterIsInstance<RunEvent.Activity>(), id)?.copy(targetApp = contract.targetApp)
            ?: return null
        val target = contract.targetApp ?: return draft
        val tools = knownTools()
        val route = RouteRecorder.record(contract.command, events, System.currentTimeMillis(), tools) ?: return draft
        if (route.slots != 0) return draft
        val steps = route.steps.mapIndexed { index, step ->
            val args = runCatching { Json.parseToJsonElement(step.argsJson) as JsonObject }.getOrNull() ?: return draft
            val before = step.before.texts.firstOrNull()
            when (tools.verb(step.tool)) {
                Verb.LaunchApp -> {
                    if ((args["package"] as? JsonPrimitive)?.contentOrNull != target) return draft
                    val restart = (args["cold"] as? JsonPrimitive)?.booleanOrNull == true
                    TestStepSpec("step-${index + 1}", if (restart) "重新打开应用" else "打开应用",
                        if (restart) TestUiAction.Reopen else TestUiAction.Open)
                }
                Verb.Tap -> {
                    val selector = step.target?.takeIf { it.uniqueAtRecord } ?: return draft
                    val resourceId = selector.resourceId?.takeIf { it.startsWith("$target:id/") } ?: return draft
                    TestStepSpec("step-${index + 1}", "点击 ${selector.name.ifBlank { resourceId }}",
                        TestUiAction.Tap, resourceId, before)
                }
                else -> return draft
            }
        }
        return if (steps.firstOrNull()?.uiAction in setOf(TestUiAction.Open, TestUiAction.Reopen)) draft.copy(steps = steps) else draft
    }

    fun fromRun(goal: String, activities: List<RunEvent.Activity>, id: String): TestTaskContract? {
        val actions = activities.filter { it.kind == "act" && !it.failed }
        if (goal.isBlank() || actions.isEmpty()) return null
        val safeId = id.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(48)
            .ifBlank { "captured-run" }
        return TestTaskContract(
            id = safeId,
            name = goal.trim().take(80),
            command = goal.trim(),
            steps = actions.mapIndexed { index, action ->
                val target = action.target?.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty()
                TestStepSpec("step-${index + 1}", "${action.label}$target")
            },
            modelPolicy = TestModelPolicy("mika-current", "captured-run-v1"),
        )
    }
}
