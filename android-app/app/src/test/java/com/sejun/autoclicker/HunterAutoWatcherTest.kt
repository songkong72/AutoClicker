package com.sejun.autoclicker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HunterAutoWatcherTest {
    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun `출정 버튼이 뜨지 않고 배경 색이 비슷하면 발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val same = List(5) { rgb(32, 48, 72) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, same))
    }

    @Test fun `기준 배경과 색이 뚜렷하게 달라지고 어둡지 않으면 출정 창이 열린 것으로 본다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val button = List(5) { rgb(45, 130, 235) }
        assertTrue(HunterAutoWatcher.isPopupOpened(base, button))
    }

    @Test fun `화면 전환 중 완전히 어두운 블랙 프레임이면 오발사하지 않는다`() {
        val base = List(5) { rgb(180, 190, 200) }
        val black = List(5) { rgb(5, 5, 5) }
        assertFalse(HunterAutoWatcher.isPopupOpened(base, black))
    }

    @Test fun `발사 직후 최소 쿨타임 안에는 집결 목록으로 돌아와도 재발사하지 않는다`() {
        val base = List(5) { rgb(30, 45, 70) }
        assertFalse(HunterAutoWatcher.isCooldownDone(base, base, 500L))
    }

    @Test fun `최소 쿨타임 이후 기준 배경으로 돌아오면 다시 감시 준비가 된다`() {
        val base = List(5) { rgb(30, 45, 70) }
        assertTrue(HunterAutoWatcher.isCooldownDone(base, base, 1300L))
    }

    @Test fun `최대 쿨타임이 지나면 목록이 스크롤되어 배경이 달라도 새 기준으로 복귀한다`() {
        val base = List(5) { rgb(30, 45, 70) }
        val scrolled = List(5) { rgb(90, 90, 90) }
        assertTrue(HunterAutoWatcher.isCooldownDone(base, scrolled, 2300L))
    }
}
