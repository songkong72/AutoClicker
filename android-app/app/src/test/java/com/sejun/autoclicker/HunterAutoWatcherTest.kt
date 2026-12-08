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

    @Test fun `발사 후 0점8초가 지나도 출정 창이 그대로 남았으면 딱 1회 출정만 재시도한다`() {
        val march = List(9) { rgb(95, 180, 245) }
        val closed = List(9) { rgb(30, 50, 82) }
        // 0.8초 전에는 아직 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 700L, alreadyRetried = false))
        // 0.8초가 지나도 출정 버튼이 그대로 보이면 재시도한다
        assertTrue(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 800L, alreadyRetried = false))
        // 이미 1회 재시도했다면 무한 클릭을 막기 위해 다시 누르지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 2000L, alreadyRetried = true))
        // 창이 이미 닫혔다면 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(closed, march, elapsedMs = 1200L, alreadyRetried = false))
    }

    @Test fun `사용자가 발사 시간을 길게 잡았으면 첫 출정 클릭 완료 후에만 재시도한다`() {
        val march = List(9) { rgb(95, 180, 245) }
        // 첫 발사 완료에 1200ms 걸리면 1550ms 전에는 재시도하지 않는다
        assertFalse(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 1400L, alreadyRetried = false, fireDurationMs = 1200L))
        assertTrue(HunterAutoWatcher.shouldRetryMarch(march, march, elapsedMs = 1550L, alreadyRetried = false, fireDurationMs = 1200L))
    }

    @Test fun `내가 집결을 여는 집결 시작 팝업을 감지해 대기로 전환한다`() {
        val blueBtn = rgb(85, 170, 245)
        val whiteText = rgb(250, 250, 250)
        val lightPopup = rgb(210, 222, 232)
        val dimBg = rgb(55, 65, 80)
        // 중앙 파란 버튼(가운데 1점 글자 허용) + 위 밝은 팝업 + 바깥 어두운 딤 배경
        assertTrue(HunterAutoWatcher.isRallyStartRowMatch(
            buttonPixels = listOf(blueBtn, whiteText, blueBtn, blueBtn),
            bodyPixels = listOf(lightPopup, lightPopup, lightPopup),
            dimPixels = listOf(dimBg, dimBg, dimBg, dimBg),
        ))
    }

    @Test fun `집결 목록이나 월드맵에서는 집결 시작 팝업으로 오감지하지 않는다`() {
        val blueBtn = rgb(85, 170, 245)
        val lightCard = rgb(215, 225, 235)
        val brightMap = rgb(175, 195, 215)
        val dimBg = rgb(55, 65, 80)
        // 집결 목록 카드(파란 버튼 없음)
        assertFalse(HunterAutoWatcher.isRallyStartRowMatch(
            buttonPixels = listOf(lightCard, lightCard, lightCard, lightCard),
            bodyPixels = listOf(lightCard, lightCard, lightCard),
            dimPixels = listOf(dimBg, dimBg, dimBg, dimBg),
        ))
        // 바깥 배경이 어두운 딤이 아니면(밝은 맵/일반 화면) 오감지하지 않는다
        assertFalse(HunterAutoWatcher.isRallyStartRowMatch(
            buttonPixels = listOf(blueBtn, blueBtn, blueBtn, blueBtn),
            bodyPixels = listOf(lightCard, lightCard, lightCard),
            dimPixels = listOf(brightMap, brightMap, brightMap, brightMap),
        ))
    }

    @Test fun `실측 출정 버튼 하늘파랑은 감지하고 월드맵 하단 바 및 집결 목록 남색은 차단한다`() {
        val marchBlue = rgb(79, 165, 252)
        val whiteText = rgb(255, 255, 255)
        val worldMapBar = rgb(82, 118, 176)
        val rallyListNavy = rgb(56, 98, 148)
        // 출정 버튼: 과녁이 약간 치우쳐 5점만 하늘파랑이어도 감지
        assertTrue(HunterAutoWatcher.isMarchButtonBlue(
            listOf(whiteText, whiteText, whiteText, whiteText, marchBlue, marchBlue, marchBlue, marchBlue, marchBlue)
        ))
        // 월드맵 하단 '연맹/도시' 파란 바는 어두운 남색이라 오발사하지 않는다
        assertFalse(HunterAutoWatcher.isMarchButtonBlue(List(9) { worldMapBar }))
        // 집결 목록 하단 남색 배경(자동 참여 버튼 옆)에서도 오발사하지 않는다
        assertFalse(HunterAutoWatcher.isMarchButtonBlue(List(9) { rallyListNavy }))
    }

    @Test fun `상단 네이비 헤더 검증으로 에이스 궁병 훈련 화면의 가속 버튼 오발사를 차단한다`() {
        val marchHeader = rgb(12, 49, 94)
        val trainHeaderL = rgb(95, 142, 184)
        val trainHeaderM = rgb(248, 249, 253)
        val worldHeader = rgb(67, 91, 103)
        // 출정 창 상단 헤더: 통과
        assertTrue(HunterAutoWatcher.hasDarkNavyHeader(listOf(listOf(marchHeader, marchHeader, marchHeader))))
        // 에이스 궁병 훈련 창 상단: 밝은 하늘색이라 차단
        assertFalse(HunterAutoWatcher.hasDarkNavyHeader(listOf(listOf(trainHeaderL, trainHeaderM, trainHeaderL))))
        // 월드맵 상단 상태바: 차단
        assertFalse(HunterAutoWatcher.hasDarkNavyHeader(listOf(listOf(worldHeader, worldHeader, worldHeader))))
    }
}
