package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.record.ExplorationIssueKind
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.uistate.ScreenEvent
import com.wangzan101.mika.core.uistate.ScreenPort
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.UiElement
import com.wangzan101.mika.core.uistate.UiTreeNode
import com.wangzan101.mika.core.uistate.UiWindowTree
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExplorationEvidenceTest {
    private class Screen : ScreenPort by FakeScreen() {
        val messages = MutableSharedFlow<ScreenEvent>()
        val action = UiElement("button", "button", "下一步", 200, 700, listOf(0, 600, 400, 800), null,
            clickable = true, editable = false, scrollable = false)
        val normal = ScreenSnapshot("page", "com.x", listOf(action), 1000, 1000)
        var current = normal
        var frame: ByteArray? = byteArrayOf(1)
        override suspend fun snapshot() = current
        override suspend fun peek() = current
        override suspend fun screenshotPng() = frame
        override fun transientMessages() = messages

        fun popup(text: String, role: String = "dialog"): ScreenSnapshot {
            val node = UiTreeNode(role, listOf(100, 100, 400, 400), text = text)
            val window = UiWindowTree(1, "application", 1, null, "com.x", true, true, listOf(node))
            return normal.copy(windows = listOf(window))
        }
    }

    private class Recorder {
        val events = mutableListOf<RunEvent.ExplorationIssue>()
        val frames = mutableMapOf<Int, ByteArray>()
        private var next = 0
        fun exploration(screen: Screen, goal: String = "探索应用") = ExplorationEvidence(
            "com.x", goal, toolDispatcher(screen), object : RunSink {
                override fun event(e: RunEvent) { if (e is RunEvent.ExplorationIssue) events += e }
                override fun evidence(mediaId: Int, png: ByteArray): Boolean {
                    frames[mediaId] = png
                    return true
                }
            }, { ++next }, { 1L },
        )
    }

    @Test fun transientErrorWithoutButtonsKeepsEvidenceAndAllowsNextStep() = runTest {
        val screen = Screen()
        val recorder = Recorder()
        val exploration = recorder.exploration(screen)
        exploration.whileActing(2) {
            screen.messages.emit(ScreenEvent("toast", "com.x", "保存失败"))
            delay(100)
        }
        val issue = recorder.events.single()
        assertEquals(2, issue.step)
        assertEquals(ExplorationIssueKind.Error, issue.kind)
        assertTrue(issue.screenshotId in recorder.frames.keys)
        assertNull(exploration.blockedByPopup(3, Verb.Tap, screen.action, screen.normal))
    }

    @Test fun persistentModalRetainsErrorOnceAndStopsAnOutsideTap() = runTest {
        val screen = Screen().apply { current = popup("登录失败") }
        val recorder = Recorder()
        val exploration = recorder.exploration(screen)
        assertNull(exploration.observe(2, screen.current))
        assertNull(exploration.observe(3, screen.current))
        assertNotNull(exploration.blockedByPopup(3, Verb.Tap, screen.action, screen.current))
        assertEquals(listOf(ExplorationIssueKind.Error, ExplorationIssueKind.PopupBlocked), recorder.events.map { it.kind })
        assertTrue(recorder.events.all { it.screenshotId in recorder.frames.keys })
    }

    @Test fun requiredVisibleTextMismatchUsesTheCurrentPageAsEvidence() = runTest {
        val screen = Screen()
        val recorder = Recorder()
        val exploration = recorder.exploration(screen, "点击「登录」后，应显示「账户首页」")
        assertNotNull(exploration.observe(2, screen.current, action = "登录"))
        val issue = recorder.events.single()
        assertEquals(ExplorationIssueKind.Mismatch, issue.kind)
        assertEquals("账户首页", issue.expected)
        assertTrue(issue.actual.contains("下一步"))
        assertTrue(issue.screenshotId in recorder.frames.keys)
    }

    @Test fun protectedScreenOnlyUsesAnEarlierScreenshot() = runTest {
        val screen = Screen().apply { current = normal.copy(protected = true) }
        val recorder = Recorder()
        val exploration = recorder.exploration(screen)
        exploration.remember(byteArrayOf(1))
        exploration.issue(2, ExplorationIssueKind.CannotVerify, "无法确认结果", screen = screen.current)
        val issue = recorder.events.single()
        assertNull(issue.screenshotId)
        assertTrue(issue.beforeScreenshotId in recorder.frames.keys)
        assertTrue(issue.captureNote.orEmpty().contains("系统保护"))
    }

    @Test fun ownerlessScreenCanProvideEvidenceOnlyWhenTheVerifiedTargetIsRecorded() = runTest {
        val screen = Screen()
        val recorder = Recorder()
        val exploration = recorder.exploration(screen)
        val ownerless = screen.normal.copy(packageName = null, unreadableApp = "com.x")
        assertTrue(exploration.readable(ownerless))
        assertTrue(!exploration.readable(ownerless.copy(unreadableApp = "com.other")))
        assertTrue(!exploration.readable(ownerless.copy(unreadableApp = null)))
    }

    @Test fun captureBlockedWindowKeepsTextEvidenceAndSaysWhyNoScreenshot() = runTest {
        val screen = Screen().apply {
            current = normal.copy(captureError = "display_capture_unavailable")
            frame = null
        }
        val recorder = Recorder()
        val exploration = recorder.exploration(screen)
        assertTrue(exploration.readable(screen.current))
        exploration.issue(2, ExplorationIssueKind.CannotVerify, "点击「下一步」后无法确认业务结果", screen = screen.current)
        val issue = recorder.events.single()
        assertNull(issue.screenshotId)
        assertTrue(issue.captureNote.orEmpty().contains("画面不可用"))
    }
}
