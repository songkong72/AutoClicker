package com.sejun.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HunterAutoWatcherTest {
    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun `출정 버튼 색과 일치하면 출정 창이 열린 것으로 본다`() {
        val blue = rgb(95, 180, 245)
        val march = List(9) { blue }
        val current = List(9) { rgb(98, 184, 248) }
        assertTrue(HunterAutoWatcher.isMarchVisible(current, march))
    }

    @Test fun `버튼 가운데 출정 글자 2~3개 점이 어긋나도 나머지 파란 바탕이 일치하면 감지한다`() {
        val blue = rgb(95, 180, 245)
        val whiteText = rgb(255, 255, 255)
        val darkOutline = rgb(20, 40, 60)
        val march = listOf(whiteText, blue, blue, blue, blue, blue, blue, blue, blue)
        // 가운데와 좌우 2점이 글자 획으로 크게 달라져도 나머지 6개 점이 일치하면 통과
        val current = listOf(darkOutline, whiteText, darkOutline, blue, blue, blue, blue, blue, blue)
        assertTrue(HunterAutoWatcher.isMarchVisible(current, march))
    }

    @Test fun `집결 목록 배경이나 스크롤 카드처럼 색이 다르면 오발사하지 않는다`() {
        val blue = rgb(95, 180, 245)
        val march = List(9) { blue }
        val rallyList = List(9) { rgb(30, 50, 82) }
        val scrolledCard = List(9) { rgb(180, 140, 80) }
        assertFalse(HunterAutoWatcher.isMarchVisible(rallyList, march))
        assertFalse(HunterAutoWatcher.isMarchVisible(scrolledCard, march))
    }

    @Test fun `출정 버튼 색이 저장되지 않았으면 오발사를 막기 위해 발사하지 않는다`() {
        val current = List(9) { rgb(95, 180, 245) }
        assertFalse(HunterAutoWatcher.isMarchVisible(current, emptyList()))
    }

    @Test fun `화면 전환 중 완전히 어두운 블랙 프레임이면 오발사하지 않는다`() {
        val black = List(9) { rgb(5, 5, 5) }
        assertFalse(HunterAutoWatcher.isMarchVisible(black, black))
    }

    @Test fun `예전 버전의 5개 점 저장 데이터와도 호환된다`() {
        val blue = rgb(95, 180, 245)
        val march5 = List(5) { blue }
        val current5 = listOf(rgb(255, 255, 255), blue, blue, blue, blue)
        assertTrue(HunterAutoWatcher.isMarchVisible(current5, march5))
        assertFalse(HunterAutoWatcher.isMarchVisible(List(5) { rgb(30, 50, 80) }, march5))
    }

    @Test fun `발사 직후 최소 쿨타임 안에는 창이 닫혀도 재발사하지 않는다`() {
        val march = List(9) { rgb(95, 180, 245) }
        val closed = List(9) { rgb(30, 50, 82) }
        assertFalse(HunterAutoWatcher.isCooldownDone(closed, march, 500L))
    }

    @Test fun `출정 창이 아직 열려 있으면 시간이 지나도 쿨다운을 풀지 않아 연달아 오발사하지 않는다`() {
        val march = List(9) { rgb(95, 180, 245) }
        assertFalse(HunterAutoWatcher.isCooldownDone(march, march, 5000L))
    }

    @Test fun `최소 쿨타임 이후 출정 창이 실제로 닫히면 다시 감시 준비가 된다`() {
        val march = List(9) { rgb(95, 180, 245) }
        val closed = List(9) { rgb(30, 50, 82) }
        assertTrue(HunterAutoWatcher.isCooldownDone(closed, march, 1000L))
    }

    @Test fun `출정 버튼 샘플 저장과 복원이 같다`() {
        val list = listOf(rgb(10, 20, 30), rgb(45, 130, 235))
        assertEquals(list, HunterAutoWatcher.decodeSamples(HunterAutoWatcher.encodeSamples(list)))
    }

    @Test fun `발사 후 1초가 지나도 출정 창이 그대로 남았으면 딱 1회 출정만 재시도한다`() {
        val march = List(9) { rgb(95, 180, 245) }
        val closed = List(9) { rgb(30, 50, 82) }
        // 1초 전에는 아직 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 800L, alreadyRetried = false))
        // 1초가 지나도 출정 버튼이 그대로 보이면 재시도한다
        assertTrue(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 1000L, alreadyRetried = false))
        // 이미 1회 재시도했다면 무한 클릭을 막기 위해 다시 누르지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 2000L, alreadyRetried = true))
        // 창이 이미 닫혔다면 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(closed, march, elapsedMs = 1200L, alreadyRetried = false))
    }

    @Test fun `사용자가 발사 시간을 길게 잡았으면 첫 출정 클릭 완료 후에만 재시도한다`() {
        val march = List(9) { rgb(95, 180, 245) }
        // 첫 발사 완료에 1200ms 걸리면 1700ms 전에는 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 1500L, alreadyRetried = false, fireDurationMs = 1200L))
        assertTrue(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 1700L, alreadyRetried = false, fireDurationMs = 1200L))
    }
}
