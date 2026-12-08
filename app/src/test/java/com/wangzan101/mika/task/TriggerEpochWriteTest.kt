package com.wangzan101.mika.task

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunPhase
import com.wangzan101.mika.core.run.StoredRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TriggerEpochWriteTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun uncertainWriteUsesTheRunEpoch() {
        val store = ConversationStore(tmp.newFolder("c"))
        val id = "thread"
        store.append(id, Turn("计划", "旧结果", "succeeded"))
        store.delete(id)
        val stale = StoredRun(RunId("run"), id, "计划", RunPhase.Interrupted, triggerWindowKey = "window", epoch = 0)
        writeUncertainTurn(listOf(stale), store, id, "计划", "结果不明", "window")
        assertTrue(store.turns(id).isEmpty())

        val current = stale.copy(epoch = store.epoch(id), id = RunId("run-2"), triggerWindowKey = "window-2")
        writeUncertainTurn(listOf(current), store, id, "计划", "新的结果", "window-2")
        assertEquals(listOf("计划"), store.turns(id).map { it.userText })
        assertEquals("新的结果", store.turns(id).single().outcome)
    }
}
