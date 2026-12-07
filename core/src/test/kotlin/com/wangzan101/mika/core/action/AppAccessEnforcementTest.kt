package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.access.*
import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.guard.OperationGuards
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.testing.answerReply
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.uistate.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppAccessEnforcementTest {
    @Test fun sentTestTapIsRecordedWhenTheNewWindowCannotBeVerified() = runTest {
        assertUnverifiedAction(Part.ToolCall("login", "phone_tap", """{"x":100,"y":100}"""))
    }

    @Test fun swipeIsRecordedSeparatelyFromItsWindowCheck() = runTest {
        assertUnverifiedAction(Part.ToolCall("swipe", "phone_swipe",
            """{"startX":100,"startY":180,"endX":100,"endY":50,"durationMs":200}"""), tool = "phone_swipe")
    }

    @Test fun backIsNotRepeatedWhenTheWindowCannotBeVerified() = runTest {
        assertUnverifiedAction(Part.ToolCall("back", "phone_back", "{}"), tool = "phone_back")
    }

    @Test fun batchStopsAfterAnUnverifiedTapAndRecordsItsParentResult() = runTest {
        val args = """{"steps":[{"tool":"phone_tap","args":{"x":100,"y":100}},{"tool":"phone_tap","args":{"x":100,"y":100}}]}"""
        val results = assertUnverifiedAction(Part.ToolCall("batch", "do_steps", args))
        val parent = results.single { it.callId == "batch" }
        assertEquals("model", parent.source)
        assertTrue(parent.resultJson.contains("app_access_test_action_unverified"))
    }

    private suspend fun TestScope.assertUnverifiedAction(call: Part.ToolCall, tool: String = "phone_tap"): List<RunEvent.ToolResult> {
        val target = "com.example.target"
        val fixture = FakeScreen()
        val before = byteArrayOf(1, 2, 3)
        var taps = 0
        var calls = 0
        val native = object : ScreenPort by fixture {
            override suspend fun snapshot() = fixture.snapshot().copy(packageName = target)
            override suspend fun peek() = snapshot()
            override suspend fun screenshotPng(): ByteArray {
                check(taps == 0) { "cannot capture an unverified window" }
                return before
            }
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                taps++
                return ActionResult.Ok(changed = true)
            }
            override suspend fun back(): ActionResult {
                taps++
                return ActionResult.Ok(changed = true)
            }
            override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
                taps++
                return ActionResult.Ok(changed = true)
            }
        }
        val screen = AppAccessScreenPort(native, AppAccessPolicy.ALLOW,
            packages = { if (taps == 0) listOf(target) else listOf(null) },
            onlyPackage = target, clock = { testScheduler.currentTime })
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                calls++
                return ModelReply(listOf(call), StopReason.ToolUse, null)
            }
        }
        val events = mutableListOf<RunEvent>()
        val screenshots = mutableMapOf<Int, ByteArray>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(mediaId: Int, png: ByteArray) { screenshots[mediaId] = png }
        }
        val end = AgentLoop(model, toolDispatcher(screen, recordFrames = true), "BASE", 10, sink = sink, autonomous = true,
            clock = { testScheduler.currentTime }, flags = SpeedFlags(batchSteps = call.name == "do_steps"))
            .run("点击登录后确认工作台")

        assertTrue("$end", end is TaskState.Failed)
        assertEquals(com.wangzan101.mika.core.agent.FailureCode.TestWindowUnverified, (end as TaskState.Failed).code)
        assertEquals(1, taps)
        assertEquals(1, calls)
        val results = events.filterIsInstance<RunEvent.ToolResult>()
        val operation = results.single { it.tool == tool }
        val sent = events.filterIsInstance<RunEvent.ActionDispatched>().single()
        val check = events.filterIsInstance<RunEvent.ActionVerification>().single()
        assertEquals(operation.callId, sent.callId)
        assertEquals(sent.callId, check.callId)
        assertEquals(AppAccessDenied.TEST_TARGET_TIMEOUT, check.error)
        assertEquals(30_000L, check.durationMs)
        assertTrue(operation.durationMs < requireNotNull(check.durationMs))
        assertTrue(operation.resultJson.contains("\"ok\":true"))
        assertTrue(operation.resultJson.contains("\"executed\":true"))
        assertArrayEquals(before, screenshots[check.beforeScreenshotId])
        assertEquals("unverified", events.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
        return results
    }

    @Test fun failedTestLaunchKeepsItsErrorWhenTheVirtualDisplayIsEmpty() = runTest {
        var launches = 0
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                launches++
                return ActionResult.Failed("app_not_in_front")
            }
        }
        val screen = AppAccessScreenPort(native, AppAccessPolicy.ALLOW, packages = { emptyList() },
            onlyPackage = "com.example.target", clock = { testScheduler.currentTime })
        val executor = ActionExecutor(toolDispatcher(screen), OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.wangzan101.mika.core.record.RunSink.NONE), autonomous = true)
        val outcome = executor.run(
            Part.ToolCall("launch", "phone_launch_app", """{"package":"com.example.target"}"""), Origin.Model(1),
        )
        assertEquals(1, launches)
        assertTrue(outcome is ActionOutcome.Ran)
        assertEquals(kotlinx.serialization.json.JsonPrimitive("app_not_in_front"), (outcome as ActionOutcome.Ran).content["error"])
    }

    @Test fun blockedScreenIsRefusedBeforeReadButShellStillRuns() = runTest {
        var reads = 0
        var commands = 0
        val screen = object : ScreenPort by FakeScreen() {
            override val appAccess = AppAccessPolicy { AppAccessState(blocked = setOf("bank")) }
            override suspend fun checkAppAccess() { throw AppAccessDenied("app_blocked", "bank") }
            override suspend fun snapshot(): ScreenSnapshot { reads++; error("must not read") }
            override suspend fun systemCommand(command: String): SystemCommandResult { commands++; return SystemCommandResult(0, "shell output") }
        }
        val executor = ActionExecutor(toolDispatcher(screen), OperationGuards(), null, gate = {}, recorder = ActionRecorder(com.wangzan101.mika.core.record.RunSink.NONE), autonomous = true)
        val blocked = executor.run(Part.ToolCall("read", "phone_observe", "{}"), Origin.Model(1))
        assertTrue(blocked is ActionOutcome.Refused)
        assertEquals("app_blocked", (blocked as ActionOutcome.Refused).code)
        assertEquals(0, reads)
        val shell = executor.run(Part.ToolCall("shell", "phone_system_command", """{"command":"id"}"""), Origin.Model(2))
        assertTrue("$shell", shell is ActionOutcome.Ran)
        assertEquals(1, commands)
        assertEquals(0, reads)
    }

    @Test fun allowedLaunchCanLeaveBlockedAppWithoutReadingIt() = runTest {
        var pkg = "bank"
        var blockedReads = 0
        val fake = FakeScreen()
        val native = object : ScreenPort by fake {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                pkg = packageName
                return ActionResult.Ok()
            }
            override suspend fun snapshot(): ScreenSnapshot {
                if (pkg == "bank") { blockedReads++; error("must not read blocked app") }
                return fake.snapshot().copy(packageName = pkg)
            }
        }
        val screen = AppAccessScreenPort(native, AppAccessPolicy { AppAccessState(blocked = setOf("bank")) },
            packages = { listOf(pkg) })
        val executor = ActionExecutor(toolDispatcher(screen), OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.wangzan101.mika.core.record.RunSink.NONE), autonomous = true)
        val outcome = executor.run(Part.ToolCall("launch", "phone_launch_app", """{"package":"com.allowed"}"""), Origin.Model(1))
        assertTrue("$outcome", outcome is ActionOutcome.Ran)
        assertEquals("com.allowed", pkg)
        assertEquals(0, blockedReads)
    }

    @Test fun actionThatEntersBlockedAppReturnsRefusal() = runTest {
        var pkg = "allowed"
        val native = object : ScreenPort by FakeScreen() {
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                pkg = "bank"
                return ActionResult.Ok()
            }
        }
        val screen = AppAccessScreenPort(native, AppAccessPolicy { AppAccessState(blocked = setOf("bank")) },
            packages = { listOf(pkg) })
        val executor = ActionExecutor(toolDispatcher(screen), OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.wangzan101.mika.core.record.RunSink.NONE), autonomous = true)
        val outcome = executor.run(Part.ToolCall("tap", "phone_tap", """{"x":100,"y":100}"""), Origin.Model(1))
        assertTrue("$outcome", outcome is ActionOutcome.Refused)
        assertEquals("app_blocked", (outcome as ActionOutcome.Refused).code)
    }

    /** 单步被应用权限挡住时,结果要交给模型继续判断,不能把整次任务当成异常结束。 */
    @Test fun blockedToolResultReachesModelInsteadOfFailingTask() = runTest {
        var reads = 0
        val screen = object : ScreenPort by FakeScreen() {
            override val appAccess = AppAccessPolicy { AppAccessState(blocked = setOf("bank")) }
            override suspend fun checkAppAccess() { throw AppAccessDenied("app_blocked", "bank") }
            override suspend fun snapshot(): ScreenSnapshot { reads++; error("must not read") }
        }
        var calls = 0
        var toolResult: String? = null
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                calls++
                if (calls == 1) {
                    return ModelReply(listOf(Part.ToolCall("c1", "phone_observe", "{}")), StopReason.ToolUse, null)
                }
                toolResult = messages.asReversed().flatMap { it.parts }.filterIsInstance<Part.ToolResult>()
                    .firstOrNull { it.callId == "c1" }?.content
                return answerReply("这个应用已被你禁用，无法自动读取。")
            }
        }
        val end = AgentLoop(model, toolDispatcher(screen), "BASE", 10).run("看看银行 App")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(0, reads)
        assertEquals(2, calls)
        assertEquals(true, toolResult?.contains("\"error\":\"app_blocked\""))
        assertEquals(true, toolResult?.contains("disabled by the user"))
    }
}
