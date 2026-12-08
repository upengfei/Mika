package com.wangzan101.mika.testworkspace

import com.wangzan101.mika.core.automation.TestTaskContract
import com.wangzan101.mika.core.automation.TestUiAction
import com.wangzan101.mika.core.replay.Anchors
import com.wangzan101.mika.core.replay.MAX_ROUTE_STEPS
import com.wangzan101.mika.core.replay.Route
import com.wangzan101.mika.core.replay.RouteChoice
import com.wangzan101.mika.core.replay.RouteStep
import com.wangzan101.mika.core.replay.Selector
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Explicit steps belong to the case revision. The device build is checked for this run. */
internal fun buildExplicitRegression(
    contract: TestTaskContract,
    goal: String,
    tools: ToolIndex,
    installedVersion: (String) -> String?,
): RouteChoice? {
    val target = contract.targetApp ?: return null
    if (contract.steps.size !in 1..MAX_ROUTE_STEPS) return null
    val version = installedVersion(target) ?: return null
    val steps = contract.steps.map { step ->
        val action = step.uiAction ?: return null
        val tap = action == TestUiAction.Tap
        val tool = tools.nameOf(if (tap) Verb.Tap else Verb.LaunchApp, "phone") ?: return null
        val selector = if (tap) {
            val id = step.resourceId?.takeIf { it.startsWith("$target:id/") } ?: return null
            Selector("", "", id, emptyList(), 0, uniqueAtRecord = true)
        } else null
        val args = buildJsonObject {
            if (!tap) put("package", target)
            if (action == TestUiAction.Reopen) put("cold", true)
        }
        RouteStep(tool, args.toString(), selector,
            before = Anchors(target.takeIf { tap || step.beforeText != null }, listOfNotNull(step.beforeText)),
            after = Anchors(target, listOfNotNull(step.afterText)),
        )
    }
    return RouteChoice(
        Route("explicit-${contract.id}", goal, 0, listOf(target), mapOf(target to version), steps, lastUsedMs = 0),
        emptyList(), explicitSteps = true,
        checkpoints = contract.assertions.filter { it.afterStepId != null }.groupBy { assertion ->
            contract.steps.indexOfFirst { it.id == assertion.afterStepId }
        },
    )
}
