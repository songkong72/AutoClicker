package com.sejun.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HunterTimingTest {
    @Test fun `처음 값은 쉬는 시간 0점05초, 부대에서 출정 0점15초`() {
        val t = HunterTiming()
        assertEquals(50L, t.readyMs)
        assertEquals(150L, t.gapMs)
    }

    @Test fun `0점01초씩 맞추고 0초에서 1초 사이로 묶는다`() {
        assertEquals(0L, HunterTiming.clampReady(-50))
        assertEquals(1000L, HunterTiming.clampReady(1200))
        assertEquals(110L, HunterTiming.clampReady(112))
        assertEquals(60L, HunterTiming.clampGap(58))
        // 부대 → 출정은 앞 클릭과 겹치지 않게 0.05초보다 짧게 두지 않는다
        assertEquals(50L, HunterTiming.clampGap(0))
        assertEquals(1000L, HunterTiming.clampGap(1050))
    }

    @Test fun `화면 값은 초로`() {
        assertEquals("0.01", HunterTiming.label(10))
        assertEquals("0.05", HunterTiming.label(50))
        assertEquals("0.15", HunterTiming.label(150))
        assertEquals("1", HunterTiming.label(1000))
        assertEquals("0", HunterTiming.label(0))
        assertEquals("0.05초", StrKo.sec(HunterTiming.label(50)))
    }

    @Test fun `시간을 길게 잡으면 그만큼 다음 발사를 더 오래 막는다`() {
        val long = HunterTiming(800, 600)
        assertFalse(HunterFirePolicy.allow(true, 0, nowMs = 10_000 + 1_000, lastFireMs = 10_000, busyMs = long.busyMs))
        assertTrue(HunterFirePolicy.allow(true, 0, nowMs = 10_000 + long.busyMs + 60, lastFireMs = 10_000, busyMs = long.busyMs))
        // 짧으면 기본 0.4초
        assertFalse(HunterFirePolicy.allow(true, 0, nowMs = 10_000 + 399, lastFireMs = 10_000, busyMs = HunterTiming().busyMs))
    }

    @Test fun `반자동 감시는 팝업 안정 대기 시간과 사용자 쉬는 시간 중 긴 값을 쓴다`() {
        // 기본 readyMs(50ms)라도 반자동 감시는 최소 180ms 기다려 팝업 애니메이션 중 클릭 씹힘을 막는다
        assertEquals(HunterModeManager.AUTO_WATCH_SETTLE_MS, HunterModeManager.firstTapDelayMs(50L, autoWatch = true))
        // 사용자가 300ms로 더 길게 잡았으면 그 값을 그대로 따른다
        assertEquals(300L, HunterModeManager.firstTapDelayMs(300L, autoWatch = true))
        // 수동 발사는 기존대로 최소 40ms
        assertEquals(40L, HunterModeManager.firstTapDelayMs(0L, autoWatch = false))
        assertEquals(50L, HunterModeManager.firstTapDelayMs(50L, autoWatch = false))
    }

    @Test fun `반자동 감시는 부대에서 출정 간격도 최소 220ms를 보장한다`() {
        assertEquals(HunterModeManager.AUTO_WATCH_MIN_GAP_MS, HunterModeManager.gapDelayMs(150L, autoWatch = true))
        assertEquals(300L, HunterModeManager.gapDelayMs(300L, autoWatch = true))
        assertEquals(150L, HunterModeManager.gapDelayMs(150L, autoWatch = false))
    }
}
