package com.wangzan101.mika.testworkspace

import android.content.Context
import android.util.Log
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.verify.Verifier
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.replay.FileRouteStore
import com.wangzan101.mika.vision.BitmapImageOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File

/** Thin Android adapters keep test-specific learning and checks out of Mika's execution loop. */
object TestReplayRuntime {
    suspend fun fastPolicy(
        context: Context, goal: String, tools: ToolDispatcher, sink: RunSink, model: ChatModel, vision: ChatModel?,
    ): TestFastReplay {
        val identity = parseTestRunIdentity(goal)
        val repository = withContext(Dispatchers.IO) { TestCaseRepository.shared(context) }
        val snapshot = identity?.executionId?.let(repository::execution)
            ?.takeIf { it.caseId == identity.caseId && it.caseVersion == identity.caseVersion && it.mode == identity.mode }
        val contract = snapshot?.contract ?: identity?.takeIf { it.mode == null }?.let { test ->
            repository.case(test.caseId)?.revisions?.firstOrNull { it.version == test.caseVersion }?.contract
        }
        val requestedRoute = Regex("(?m)^Test route id: ([A-Za-z0-9_-]+)$").find(goal)?.groupValues?.get(1)
        val exact = contract != null && identity?.caseVersion != null && identity.executionId != null &&
            TestExecutionService { _, _ -> }.goal(contract, identity.caseId, identity.caseVersion,
                identity.executionId, requestedRoute, identity.mode).trimEnd() == goal.trimEnd()
        val bound = if (exact && requestedRoute != null) {
            withContext(Dispatchers.IO) {
                val currentBinding = TestRouteBindingStore(File(context.filesDir, "test-route-bindings.json"))
                    .routeId(identity.caseId, identity.caseVersion)
                FileRouteStore.shared(context).all().firstOrNull { it.id == requestedRoute && it.id == currentBinding && !it.disabled }
            }
        } else null
        val authored = contract?.takeIf { exact && snapshot?.mode == TestRunMode.Regression }?.let { spec ->
            buildExplicitRegression(spec, goal, tools.index) { pkg ->
                snapshot?.environment?.appVersion?.takeIf { it == installedVersion(context, pkg) }
            }
        }
        return TestFastReplay(goal, contract.takeIf { exact }, bound?.id, bound,
            trustedMode = snapshot?.mode,
            explorationStepLimit = if (snapshot?.mode == TestRunMode.Exploration) {
                snapshot.explorationStepLimit?.takeIf { exact && it in EXPLORATION_STEP_LIMIT_RANGE } ?: DEFAULT_EXPLORATION_STEP_LIMIT
            } else null,
            authored = authored,
            currentVersion = { pkg -> installedVersion(context, pkg) },
            verify = { end -> verify(context, goal, end, tools, sink, model, vision) as TaskState.Succeeded },
        )
    }

    fun authorizedTarget(context: Context, goal: String): String? {
        val identity = parseTestRunIdentity(goal) ?: return null
        if (identity.mode == null) return null
        val snapshot = identity.executionId?.let(TestCaseRepository.shared(context)::execution) ?: return null
        if (!identity.matches(snapshot)) return null
        return snapshot.contract.targetApp
    }

    fun learning(context: Context, tools: ToolIndex = knownTools()): TestRouteLearning {
        val runs = RunStore(context)
        return TestRouteLearning(
            repository = { TestCaseRepository.shared(context) },
            bindings = TestRouteBindingStore(File(context.filesDir, "test-route-bindings.json")),
            routes = FileRouteStore.shared(context),
            summary = runs::summary, events = runs::events, append = runs::append,
            appVersion = { p -> installedVersion(context, p) },
            tools = tools,
        )
    }

    /** Must run while the task still owns its screen, before TaskRun releases resources. */
    suspend fun verify(
        context: Context, goal: String, end: TaskState, tools: ToolDispatcher, sink: RunSink,
        model: ChatModel, vision: ChatModel?,
    ): TaskState {
        if (BuildConfig.BUILD_TYPE != "workspace" || end !is TaskState.Succeeded) return end
        val identity = parseTestRunIdentity(goal) ?: return end
        if (identity.mode == TestRunMode.Exploration && identity.caseId.startsWith("explore-")) return end
        return try {
            val contract = withContext(Dispatchers.IO) {
                val repository = TestCaseRepository.shared(context)
                val saved = identity.executionId?.let(repository::execution)
                    ?.takeIf { it.caseId == identity.caseId && it.caseVersion == identity.caseVersion }
                saved?.contract ?: repository.case(identity.caseId)
                    ?.revisions?.firstOrNull { it.version == identity.caseVersion }?.contract
            } ?: return end.copy(verified = false, reviewed = true, note = "用例版本不可用，无法验证断言", unconfirmed = end.unconfirmed + "用例版本不可用")
            if (contract.assertions.isEmpty()) return end
            val verifier = Verifier(model, vision, BitmapImageOps)
            val evidence = tools.evidence(withImage = true)
            val result = TestAssertionVerifier({ g, c, a, e -> verifier.verify(g, c, a, e) })
                .verify(contract, identity.caseId, identity.caseVersion ?: 1, goal, end.answer, evidence)
            val shotId = if (evidence.freshImage != null && !evidence.protected) VERIFICATION_SCREENSHOT else null
            shotId?.let { sink.media(it, requireNotNull(evidence.freshImage)) }
            val details = Json.parseToJsonElement(result.event.detailJson).jsonObject
            val event = if (shotId == null) result.event else result.event.copy(
                detailJson = JsonObject(details + ("screenshotId" to JsonPrimitive(shotId))).toString(),
            )
            sink.event(event)
            result.applyTo(end)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TestReplayRuntime", "assertion verification unavailable", e)
            // A read or verification failure never reruns a transaction or upgrades the run to PASS.
            sink.event(RunEvent.Verifier(System.currentTimeMillis(), "cannot_verify", """{"source":"mp-test-assertions-v1","reason":"断言核查不可用"}"""))
            end.copy(verified = false, reviewed = true, note = "断言核查不可用，结果待验证", unconfirmed = end.unconfirmed + "断言核查不可用")
        }
    }

    private fun installedVersion(context: Context, pkg: String): String? = TestRunEnvironment.read(context, pkg).appVersion

    private const val VERIFICATION_SCREENSHOT = 999999
}
