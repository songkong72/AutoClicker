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
    enum class State { IDLE, WATCHING, COOLDOWN }

    /** dp 기준 9개 샘플 좌표: 중심 + '출정' 글자 좌우·상하 바깥쪽 파란 바탕까지 넓게 잡는다. */
    private val OFFSETS_DP = listOf(
        0 to 0,
        -24 to 0, 24 to 0,
        -42 to 0, 42 to 0,
        -24 to -10, 24 to -10,
        -24 to 10, 24 to 10,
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
    const val RETRY_MARCH_AFTER_MS = 1000L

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
        for (c in samples) {
            sum += 0.299 * red(c) + 0.587 * green(c) + 0.114 * blue(c)
        }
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
    ): Boolean {
        if (elapsedMs < COOLDOWN_MIN_MS) return false
        return !isMarchVisible(currentSamples, marchSamples)
    }

    /**
     * 발사 후 [RETRY_MARCH_AFTER_MS](또는 첫 발사 완료 + 500ms 중 긴 시간)가 지났는데도 출정 창이 아직 안 닫혔다면
     * 팝업 애니메이션·프레임 드랍으로 클릭이 씹힌 것으로 보고 딱 1회 출정 버튼만 다시 누른다.
     */
    fun shouldRetryMarch(
        currentSamples: List<Int>,
        marchSamples: List<Int>,
        elapsedMs: Long,
        alreadyRetried: Boolean,
        fireDurationMs: Long = 0L,
    ): Boolean {
        val waitMs = maxOf(RETRY_MARCH_AFTER_MS, fireDurationMs + 500L)
        if (alreadyRetried || elapsedMs < waitMs) return false
        return isMarchVisible(currentSamples, marchSamples)
    }
}
