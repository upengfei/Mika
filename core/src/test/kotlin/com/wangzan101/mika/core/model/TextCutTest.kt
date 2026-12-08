package com.wangzan101.mika.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import com.wangzan101.mika.core.cap.web.PageRead
import com.wangzan101.mika.core.cap.web.segment

class TextCutTest {
    private val emoji = "🎉"
    private val loneHigh = 0xD83C.toChar().toString()

    @Test fun aCutInsideAnEmojiStepsBackOneUnit() {
        assertEquals("ab", "ab$emoji tail".takeWhole(3))
        assertEquals("ab$emoji ", "ab$emoji tail".takeWhole(5))
    }

    @Test fun aOneUnitCutDoesNotReturnHalfACharacter() {
        assertEquals("", emoji.takeWhole(1))
        val text = "a${emoji}b"
        val first = PageRead(2, 0).segment(text)
        assertEquals("a", first.text)
        val next = PageRead(1, checkNotNull(first.nextOffset)).segment(text)
        assertEquals(emoji, next.text)
        assertEquals("b", PageRead(1, checkNotNull(next.nextOffset)).segment(text).text)
    }

    @Test fun everythingElseIsTake() {
        val s = "a$emoji b"
        for (max in 0..s.length + 3) {
            val expected = if (max == 2) "a" else s.take(max)
            assertEquals("max=$max", expected, s.takeWhole(max))
        }
        assertEquals("", "".takeWhole(5))
        assertEquals("a$loneHigh", "a$loneHigh".takeWhole(5))
        assertEquals("a$loneHigh", "a${loneHigh}b".takeWhole(2))
    }

    @Test fun wholeEndCountsFromTheGivenStart() {
        val s = "xx ab$emoji tail"
        assertEquals(5, s.wholeEnd(3, 3))
        assertEquals(s.length, s.wholeEnd(3, 100))
        assertEquals(s.length, s.wholeEnd(s.length, 1))
    }
}
