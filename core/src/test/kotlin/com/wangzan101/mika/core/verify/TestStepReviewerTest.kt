package com.wangzan101.mika.core.verify

import com.wangzan101.mika.core.action.ActionRecorder
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestStepReviewerTest {
    private class EvidenceSink : RunSink {
        val reviews = mutableListOf<RunEvent.TestStepReview>()
        val frames = mutableMapOf<Int, ByteArray>()
        override fun event(e: RunEvent) { if (e is RunEvent.TestStepReview) reviews += e }
        override fun evidence(mediaId: Int, png: ByteArray): Boolean {
            frames[mediaId] = png
            return true
        }
    }

    @Test fun visuallyFlagsAnIssueAndReusesOnlyMatchingEvidenceAndContext() = runTest {
        var requests = 0
        val vision = object : ChatModel {
            override val capabilities = Capabilities(vision = true, toolCalls = false, reasoning = false, contextTokens = 8_000)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                requests++
                assertTrue(messages.single().parts.any { it is Part.Image })
                assertTrue(tools.isEmpty())
                return ModelReply(listOf(Part.Text("""{"status":"issue","detail":"遮挡了提交按钮","searchBoxVisible":true}""")), StopReason.EndTurn, null)
            }
        }
        val sink = EvidenceSink()
        val recorder = ActionRecorder(sink)
        val reviewer = TestStepReviewer(toolDispatcher(FakeScreen()), vision, "检查表单")
        val before = byteArrayOf(0)
        val after = byteArrayOf(1)
        assertTrue(reviewer.review(recorder, 1, "first", "点击提交", "observed", before, after).searchBoxVisible)
        reviewer.review(recorder, 2, "same", "点击提交", "observed", before, after)
        reviewer.review(recorder, 3, "new-context", "查看表单", "observed", before, after)
        assertEquals(2, requests)
        assertEquals(2, sink.frames.size)
        assertTrue(sink.reviews.all { it.flagged && it.detail == "遮挡了提交按钮" })
        assertEquals(sink.reviews[0].screenshotId, sink.reviews[1].screenshotId)
        assertNotNull(sink.reviews[0].beforeScreenshotId)
    }

    @Test fun missingAfterFrameIsNeverReplacedByTheBeforeFrame() = runTest {
        val sink = EvidenceSink()
        val reviewer = TestStepReviewer(toolDispatcher(FakeScreen()), null, "检查列表")
        val recorder = ActionRecorder(sink)
        reviewer.review(recorder, 1, "back", "返回", "unverified", byteArrayOf(1), null)
        reviewer.review(recorder, 2, "open", "打开应用", "observed", null, byteArrayOf(2))
        val (missing, noModel) = sink.reviews
        assertNull(missing.screenshotId)
        assertNotNull(missing.beforeScreenshotId)
        assertEquals("unavailable", missing.visual)
        assertNotNull(noModel.screenshotId)
        assertEquals("未配置视觉模型", noModel.detail)
        assertFalse(noModel.flagged)
    }
}
