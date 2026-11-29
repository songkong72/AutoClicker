package com.sejun.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HunterAutoWatcherTest {
    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun `출정 버튼이 뜨지 않고 배경 색이 비슷하면 발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val march = List(5) { rgb(45, 130, 235) }
        val same = List(5) { rgb(32, 48, 72) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, same, march))
    }

    @Test fun `집결 목록이 밀려 색이 바뀌어도 저장된 출정 버튼 색과 다르면 오발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val march = List(5) { rgb(45, 130, 235) }
        val scrolledList = List(5) { rgb(180, 140, 80) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, scrolledList, march))
    }

    @Test fun `저장된 출정 버튼 색과 일치하고 대기 배경과 다르면 출정 창이 열린 것으로 본다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val march = List(5) { rgb(45, 130, 235) }
        val current = List(5) { rgb(48, 134, 238) }
        assertTrue(HunterAutoWatcher.isPopupOpened(base, current, march))
    }

    @Test fun `출정 버튼 색이 저장되지 않았으면 오발사를 막기 위해 발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val current = List(5) { rgb(45, 130, 235) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, current, emptyList()))
    }

    @Test fun `화면 전환 중 완전히 어두운 블랙 프레임이면 오발사하지 않는다`() {
        val base = List(5) { rgb(180, 190, 200) }
        val march = List(5) { rgb(10, 10, 10) }
        val black = List(5) { rgb(5, 5, 5) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, black, march))
    }

    @Test fun `발사 직후 최소 쿨타임 안에는 집결 목록으로 돌아와도 재발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        assertFalse(HunterAutoWatcher.isCooldownDone(base, base, 500L))
    }

    @Test fun `최소 쿨타임 이후 기준 배경으로 돌아오면 다시 감시 준비가 된다`() {
        val base = List(5) { rgb(30, 45, 70) }
        assertTrue(HunterAutoWatcher.isCooldownDone(base, base, 1300L))
    }

    @Test fun `출정 버튼 샘플 저장과 복원이 같다`() {
        val list = listOf(rgb(10, 20, 30), rgb(45, 130, 235))
        assertEquals(list, HunterAutoWatcher.decodeSamples(HunterAutoWatcher.encodeSamples(list)))
    }
}
