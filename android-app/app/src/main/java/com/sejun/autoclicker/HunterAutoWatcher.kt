package com.sejun.autoclicker

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 곰 사냥 반자동 감시 판정기:
 * 사용자가 '헌터 위치 저장'을 누를 때 기억해 둔 실제 출정 버튼 영역의 9개 색 샘플([marchSamples])과
 * 현재 화면의 출정 버튼 자리가 일정 비율 이상 일치할 때만 출정 창이 열린 것으로 본다.
 * - 버튼 가운데 '출정' 글자 획이 1~2px 어긋나도 바깥쪽 파란 바탕 점들이 일치하면 안정적으로 감지한다.
 * - 집결 목록이 스크롤되거나 밀리는 단순 색 변화에는 9개 점 패턴이 맞지 않아 오발사하지 않는다.
 * - 발사 후에는 출정 창이 실제로 닫힐 때까지(출정 버튼 색이 사라질 때까지) 재발사를 막는다.
 */
object HunterAutoWatcher {
    enum class State { IDLE, WATCHING, COOLDOWN, MANUAL_ONCE }

    /** dp 기준 9개 샘플 좌표: '출정' 버튼 안쪽(글자 좌우·상하 파란 바탕)에 안정적으로 들어가도록 잡는다. */
    private val OFFSETS_DP = listOf(
        0 to 0,
        -18 to 0, 18 to 0,
        -30 to 0, 30 to 0,
        -18 to -8, 18 to -8,
        -18 to 8, 18 to 8,
    )

    /** 예전 버전(5개 점 저장)과의 호환용 오프셋. */
    private val LEGACY_OFFSETS_PX = listOf(0 to 0, -18 to 0, 18 to 0, 0 to -8, 0 to 8)

    /** 점 1개가 같은 색으로 인정되는 RGB 맨해튼 거리 한도(0~765). */
    const val POINT_MATCH_THRESHOLD = 66
    const val MIN_LUMA = 25.0
    /** Android AccessibilityService.takeScreenshot 최소 간격(333ms)에 맞춘 감시 주기. */
    const val WATCH_INTERVAL_MS = 350L
    const val COOLDOWN_MIN_MS = 900L
    /** 발사 후 이 시간이 지나도 출정 버튼이 그대로 남아 있으면(클릭 씹힘) 딱 1회 출정 버튼만 다시 누른다. */
    const val RETRY_MARCH_AFTER_MS = 800L
    /** '집결 시작' 팝업 감지 후 출정 창에 들어가지 않고 취소했을 때 자동 감시로 돌아오는 시간. */
    const val MANUAL_ONCE_TIMEOUT_MS = 15_000L

    /** 비트맵에서 출정 버튼 주변 색 샘플을 꺼낸다. [expectedCount]가 5면 예전 저장 방식에 맞춘다. */
    fun sampleColors(
        bitmap: Bitmap,
        cx: Int,
        cy: Int,
        density: Float = 1f,
        expectedCount: Int = OFFSETS_DP.size,
    ): List<Int> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        val offsets = if (expectedCount == LEGACY_OFFSETS_PX.size) {
            LEGACY_OFFSETS_PX
        } else {
            val d = density.coerceAtLeast(1f)
            OFFSETS_DP.map { (dx, dy) -> (dx * d).roundToInt() to (dy * d).roundToInt() }
        }
        return offsets.map { (dx, dy) ->
            val x = (cx + dx).coerceIn(0, w - 1)
            val y = (cy + dy).coerceIn(0, h - 1)
            bitmap.getPixel(x, y)
        }
    }

    fun encodeSamples(samples: List<Int>): String = samples.joinToString(",")

    fun decodeSamples(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    private fun red(c: Int) = (c ushr 16) and 0xFF
    private fun green(c: Int) = (c ushr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF

    private fun luma(c: Int): Double = 0.299 * red(c) + 0.587 * green(c) + 0.114 * blue(c)

    private fun pixelDistance(c1: Int, c2: Int): Int =
        abs(red(c1) - red(c2)) + abs(green(c1) - green(c2)) + abs(blue(c1) - blue(c2))

    /** 두 색상 샘플 목록 사이의 평균 RGB 맨해튼 거리(0~765). */
    fun colorDistance(a: List<Int>, b: List<Int>): Double {
        if (a.isEmpty() || a.size != b.size) return 0.0
        var sum = 0L
        for (i in a.indices) sum += pixelDistance(a[i], b[i])
        return sum.toDouble() / a.size
    }

    /** 평균 밝기(0~255). 완전히 어두운 화면 전환/블랙아웃 중 오작동을 막기 위해 본다. */
    fun averageLuma(samples: List<Int>): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (c in samples) sum += luma(c)
        return sum / samples.size
    }

    /**
     * 현재 화면의 출정 버튼 자리가 저장해 둔 실제 출정 버튼 색([marchSamples])과 일치하는지 판정한다.
     * 9개 점 중 6개 이상(예전 5개 점이면 4개 이상)이 일치하면 가운데 글자 흔들림과 무관하게 출정 창으로 본다.
     */
    fun isMarchVisible(
        currentSamples: List<Int>,
        marchSamples: List<Int>,
    ): Boolean {
        if (marchSamples.isEmpty() || currentSamples.size != marchSamples.size) return false
        if (averageLuma(currentSamples) < MIN_LUMA) return false
        var matched = 0
        for (i in marchSamples.indices) {
            if (pixelDistance(marchSamples[i], currentSamples[i]) <= POINT_MATCH_THRESHOLD) {
                matched++
            }
        }
        val required = if (marchSamples.size >= 9) 6 else ((marchSamples.size * 3 + 3) / 4).coerceAtLeast(1)
        return matched >= required
    }

    /** 발사 후 최소 대기 시간이 지나고 출정 창이 실제로 닫혔는지(출정 버튼이 사라졌는지) 본다. */
    fun isCooldownDone(
        currentSamples: List<Int>,
        marchSamples: List<Int>,
        elapsedMs: Long,
    ): Boolean = isCooldownDone(isMarchVisible(currentSamples, marchSamples), elapsedMs)

    fun isCooldownDone(marchVisible: Boolean, elapsedMs: Long): Boolean {
        if (elapsedMs < COOLDOWN_MIN_MS) return false
        return !marchVisible
    }

    /**
     * 발사 후 [RETRY_MARCH_AFTER_MS](또는 첫 발사 완료 + 350ms 중 긴 시간)가 지났는데도 출정 창이 아직 안 닫혔다면
     * 팝업 애니메이션·프레임 드랍으로 클릭이 씹힌 것으로 보고 딱 1회 출정 버튼만 다시 누른다.
     */
    fun shouldRetryMarch(
        currentSamples: List<Int>,
        marchSamples: List<Int>,
        elapsedMs: Long,
        alreadyRetried: Boolean,
        fireDurationMs: Long = 0L,
    ): Boolean = shouldRetryMarch(
        isMarchVisible(currentSamples, marchSamples),
        elapsedMs,
        alreadyRetried,
        fireDurationMs,
    )

    fun shouldRetryMarch(
        marchVisible: Boolean,
        elapsedMs: Long,
        alreadyRetried: Boolean,
        fireDurationMs: Long = 0L,
    ): Boolean {
        val waitMs = maxOf(RETRY_MARCH_AFTER_MS, fireDurationMs + 350L)
        if (alreadyRetried || elapsedMs < waitMs) return false
        return marchVisible
    }

    /**
     * 저장된 색 샘플에 의존하지 않고, 출정 버튼 자리의 9개 점 중 5개 이상이
     * 화이트아웃 서바이벌 고유의 선명한 하늘파란색([isBlueButtonPixel])인지 직접 판정한다.
     * - 월드맵 하단 바(RGB 82,118,176)나 집결 목록 남색 배경(RGB 56,98,148)은 기준 미달로 차단된다.
     * - 과녁이 출정 버튼 중앙에서 약간 치우쳐도 5/9 이상으로 안정적으로 잡는다.
     */
    fun isMarchButtonBlue(currentSamples: List<Int>): Boolean {
        if (currentSamples.isEmpty()) return false
        if (averageLuma(currentSamples) < MIN_LUMA) return false
        val matched = currentSamples.count { isBlueButtonPixel(it) }
        val required = if (currentSamples.size >= 9) 5 else ((currentSamples.size * 3 + 3) / 4).coerceAtLeast(1)
        return matched >= required
    }

    /**
     * 현재 화면이 실제 '출정' 창인지 판정한다.
     * 1) [cx],[cy] 자리가 선명한 파란 출정 버튼(9점 중 5점 이상)이고
     * 2) 화면 최상단(y=2.5% 또는 5%)에 '← 출정' 창의 어두운 네이비 헤더(RGB ≈ 12,49,94)가 있을 때만 통과한다.
     *    → 병영 훈련('가속' 파란 버튼)이나 월드맵 같은 엉뚱한 화면의 파란 버튼 오발사를 100% 차단한다.
     */
    fun isMarchScreen(bitmap: Bitmap, cx: Int, cy: Int, density: Float = 1f): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 100 || h < 100) return false
        val samples = sampleColors(bitmap, cx, cy, density = density, expectedCount = OFFSETS_DP.size)
        if (!isMarchButtonBlue(samples)) return false
        val headerRows = listOf(0.025f, 0.05f).map { yf ->
            val y = (h * yf).roundToInt().coerceIn(0, h - 1)
            listOf(0.35f, 0.50f, 0.65f).map { xf ->
                bitmap.getPixel((w * xf).roundToInt().coerceIn(0, w - 1), y)
            }
        }
        return hasDarkNavyHeader(headerRows)
    }

    internal fun hasDarkNavyHeader(headerRows: List<List<Int>>): Boolean =
        headerRows.any { row -> row.count { isDarkNavyHeaderPixel(it) } >= 2 }

    private fun isDarkNavyHeaderPixel(c: Int): Boolean {
        val r = red(c); val g = green(c); val b = blue(c)
        return r <= 35 && g <= 70 && b <= 115 && (b - r) >= 35
    }

    /**
     * 내가 직접 집결을 열 때 뜨는 '집결 시작(5분/10분 선택)' 모달 팝업인지 감지한다.
     * 감지되면 이번 1회만 수동([State.MANUAL_ONCE])으로 전환해 내 주력 집결 부대를 직접 고르고,
     * 출정이 끝나 창이 닫히면 자동으로 다시 감시([State.WATCHING])로 복귀한다.
     */
    fun isRallyStartPopup(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 100 || h < 100) return false
        fun px(xf: Float, yf: Float): Int =
            bitmap.getPixel((w * xf).roundToInt().coerceIn(0, w - 1), (h * yf).roundToInt().coerceIn(0, h - 1))

        val dimPixels = listOf(
            px(0.20f, 0.18f), px(0.80f, 0.18f),
            px(0.20f, 0.82f), px(0.80f, 0.82f),
        )
        val candidateYs = floatArrayOf(0.56f, 0.58f, 0.60f, 0.62f, 0.64f)
        for (by in candidateYs) {
            val buttonPixels = listOf(px(0.40f, by), px(0.44f, by), px(0.56f, by), px(0.60f, by))
            val bodyY = (by - 0.10f).coerceAtLeast(0.30f)
            val bodyPixels = listOf(px(0.35f, bodyY), px(0.50f, bodyY), px(0.65f, bodyY))
            if (isRallyStartRowMatch(buttonPixels, bodyPixels, dimPixels)) return true
        }
        return false
    }

    internal fun isRallyStartRowMatch(
        buttonPixels: List<Int>,
        bodyPixels: List<Int>,
        dimPixels: List<Int>,
    ): Boolean {
        if (buttonPixels.size < 4 || bodyPixels.size < 3 || dimPixels.isEmpty()) return false
        val blueCount = buttonPixels.count { isBlueButtonPixel(it) }
        if (blueCount < 3) return false
        val lightCount = bodyPixels.count { isLightPopupPixel(it) }
        if (lightCount < 2) return false
        val dimLuma = averageLuma(dimPixels)
        val bodyLuma = averageLuma(bodyPixels)
        return dimLuma <= 125.0 && (bodyLuma - dimLuma) >= 60.0
    }

    /** 화이트아웃 서바이벌의 파란 '출정'·'집결 시작' 버튼 고유색(실측 RGB ≈ 79,165,252). 월드맵 하단 바(82,118,176)는 배제한다. */
    private fun isBlueButtonPixel(c: Int): Boolean {
        val r = red(c); val g = green(c); val b = blue(c)
        return b >= 195 && g >= 130 && r <= 135 && (b - r) >= 95
    }

    private fun isLightPopupPixel(c: Int): Boolean {
        val r = red(c); val g = green(c); val b = blue(c)
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        return luma(c) >= 165.0 && (maxC - minC) <= 60
    }
}
