package com.sejun.autoclicker

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 곰 사냥 반자동 감시 판정기:
 * 사용자가 '헌터 위치 저장'을 누를 때 기억해 둔 실제 출정 버튼 색([marchSamples])과
 * 현재 화면의 출정 버튼 자리가 일치하고, 대기 배경([baseSamples])과도 다를 때만 발사한다.
 * (집결 목록이 스크롤되거나 밀리는 단순 색 변화에는 오발사하지 않는다.)
 */
object HunterAutoWatcher {
    enum class State { IDLE, ARMING, WATCHING, COOLDOWN }

    private val OFFSETS = listOf(0 to 0, -18 to 0, 18 to 0, 0 to -8, 0 to 8)
    const val DIFF_THRESHOLD = 30.0
    const val MATCH_THRESHOLD = 42.0
    const val MIN_LUMA = 25.0
    const val COOLDOWN_MIN_MS = 1200L
    const val COOLDOWN_MAX_MS = 2200L

    /** 비트맵에서 출정 버튼 중심과 상하좌우 5개 점의 RGB 값을 꺼낸다. */
    fun sampleColors(bitmap: Bitmap, cx: Int, cy: Int): List<Int> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        return OFFSETS.map { (dx, dy) ->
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

    /** 두 색상 샘플 목록 사이의 평균 RGB 맨해튼 거리(0~765). */
    fun colorDistance(a: List<Int>, b: List<Int>): Double {
        if (a.isEmpty() || a.size != b.size) return 0.0
        var sum = 0L
        for (i in a.indices) {
            val c1 = a[i]
            val c2 = b[i]
            sum += abs(red(c1) - red(c2)) +
                abs(green(c1) - green(c2)) +
                abs(blue(c1) - blue(c2))
        }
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
     * 대기 중 기준 화면([baseSamples])과 달라졌을 뿐만 아니라,
     * 저장해 둔 실제 출정 버튼 색([marchSamples])과 일치할 때만 출정 창이 뜬 것으로 본다.
     */
    fun isPopupOpened(
        baseSamples: List<Int>,
        currentSamples: List<Int>,
        marchSamples: List<Int>,
    ): Boolean {
        if (baseSamples.isEmpty() || marchSamples.isEmpty()) return false
        if (baseSamples.size != currentSamples.size || marchSamples.size != currentSamples.size) return false
        if (averageLuma(currentSamples) < MIN_LUMA) return false
        return colorDistance(marchSamples, currentSamples) <= MATCH_THRESHOLD &&
            colorDistance(baseSamples, currentSamples) >= DIFF_THRESHOLD
    }

    /** 발사 후 집결 목록으로 돌아왔는지(기준 배경과 다시 비슷해졌거나 최대 대기 시간이 지났는지). */
    fun isCooldownDone(
        baseSamples: List<Int>,
        currentSamples: List<Int>,
        elapsedMs: Long,
    ): Boolean {
        if (elapsedMs < COOLDOWN_MIN_MS) return false
        if (elapsedMs >= COOLDOWN_MAX_MS) return true
        return colorDistance(baseSamples, currentSamples) < DIFF_THRESHOLD * 0.7
    }
}
