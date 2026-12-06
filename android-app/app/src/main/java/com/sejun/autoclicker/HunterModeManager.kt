package com.sejun.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * 곰 사냥 수동 발사. 화면을 분석하지 않는다.
 * 사용자가 집결 목록에서 직접 고른 뒤 🐻 발사 버튼을 누르면, [timing]의 쉬는 시간 뒤 "쓸 부대" 위치를 누르고, 간격 뒤 "출정" 위치를 누른다.
 * 부대는 최대 7곳까지 저장하고, 누를 때마다 1번 → 2번 → … 순서로 쓴다. 저장한 마지막 부대 다음에는 다시 1번이다.
 * 저장하는 좌표는 화면 픽셀 기준 중심점이다.
 */
object HunterModeManager {
    var isHunterModeEnabled = false

    // 저장된 위치(화면 픽셀, 중심점). 부대가 비었거나 출정이 0,0 이면 아직 저장 전.
    internal var troops: List<TroopPoint> = emptyList()
    var dispatchX: Int = 0
    var dispatchY: Int = 0

    private var lastFireMs = 0L

    /** 발사 시간(헌터 위치 잡기 창에서 정한다). */
    var timing = HunterTiming()
        private set

    /** 창 뜨면 자동 출정(반자동 감시) 켜짐 여부. */
    var autoWatchEnabled = false
        private set

    /** 저장할 때 찍어 둔 실제 '출정' 버튼의 색상 샘플(오발사 방지용). */
    var marchSamples: List<Int> = emptyList()
        private set

    /** 다음 발사에 쓸 부대 번호(0부터). 저장 값이 아니라 이번 실행 중에만 기억한다. */
    var nextTroop = 0
        private set

    val hasTargets: Boolean get() = troops.isNotEmpty() && (dispatchX != 0 || dispatchY != 0)

    /** 다음 발사를 1번 부대부터 다시 시작한다. */
    fun resetSequence() { nextTroop = 0 }

    fun loadSettings(service: AutoClickService) {
        val p = service.getSharedPreferences("HunterPrefs", Context.MODE_PRIVATE)
        troops = HunterTroops.decode(p.getString("troops", null))
        if (troops.isEmpty()) {
            // 예전 버전은 부대를 1곳만 저장했다. 그대로 1개짜리 목록으로 읽는다.
            val ox = p.getInt("troopCX", 0)
            val oy = p.getInt("troopCY", 0)
            if (ox != 0 || oy != 0) troops = listOf(TroopPoint(ox, oy))
        }
        nextTroop = 0
        dispatchX = p.getInt("dispatchCX", 0)
        dispatchY = p.getInt("dispatchCY", 0)
        timing = HunterTiming(
            HunterTiming.clampReady(p.getLong("readyMs", HunterTiming.DEFAULT_READY_MS)),
            HunterTiming.clampGap(p.getLong("gapMs", HunterTiming.DEFAULT_GAP_MS)))
        autoWatchEnabled = p.getBoolean("autoWatch", false)
        marchSamples = HunterAutoWatcher.decodeSamples(p.getString("marchSamples", null))
    }

    /** 실제 '출정' 버튼 색 샘플을 저장한다. */
    fun setMarchSamples(service: AutoClickService, samples: List<Int>) {
        marchSamples = samples
        service.getSharedPreferences("HunterPrefs", Context.MODE_PRIVATE).edit()
            .putString("marchSamples", HunterAutoWatcher.encodeSamples(samples)).apply()
    }

    /** 반자동(창 뜨면 자동 출정) 설정을 저장한다. */
    fun setAutoWatch(service: AutoClickService, on: Boolean) {
        autoWatchEnabled = on
        service.getSharedPreferences("HunterPrefs", Context.MODE_PRIVATE).edit()
            .putBoolean("autoWatch", on).apply()
    }

    /** 발사 시간을 바꾸고 바로 저장한다(다음 발사부터 적용). */
    fun setTiming(service: AutoClickService, t: HunterTiming) {
        timing = HunterTiming(HunterTiming.clampReady(t.readyMs), HunterTiming.clampGap(t.gapMs))
        service.getSharedPreferences("HunterPrefs", Context.MODE_PRIVATE).edit()
            .putLong("readyMs", timing.readyMs).putLong("gapMs", timing.gapMs).apply()
    }

    fun saveSettings(service: AutoClickService, showToast: Boolean = true) {
        service.getSharedPreferences("HunterPrefs", Context.MODE_PRIVATE).edit()
            .putString("troops", HunterTroops.encode(troops))
            .putInt("dispatchCX", dispatchX).putInt("dispatchCY", dispatchY)
            .apply()
        nextTroop = 0
        if (showToast) Toast.makeText(service, T.x.hunterSaved(troops.size), Toast.LENGTH_SHORT).show()
    }

    /** 헌터 모드를 끈다. */
    fun stop() { isHunterModeEnabled = false; resetSequence() }

    /**
     * 화면 발사 버튼이 눌렸을 때 호출. 발사했으면 true.
     * [beforeTap]은 첫 클릭 전에, [afterTap]은 모든 클릭이 끝난 뒤에 부른다. 과녁 오버레이가 클릭을 가로채지 않게 투과시키는 데 쓴다.
     * [onTroopTap]·[onMarchTap]은 부대·출정을 누르는 바로 그때 부른다(사용자가 진동으로 누른 때를 알 수 있게).
     */
    fun fire(service: AutoClickService, repeatCount: Int, beforeTap: () -> Unit = {}, afterTap: () -> Unit = {},
             onTroopTap: () -> Unit = {}, onMarchTap: () -> Unit = {}, skipReadyDelay: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!hasTargets) {
            Toast.makeText(service, T.x.hunterSaveFirst, Toast.LENGTH_SHORT).show()
            return false
        }
        val t = timing
        if (!HunterFirePolicy.allow(hasTargets, repeatCount, now, lastFireMs, SETTLE_MS + t.busyMs)) return false
        lastFireMs = now
        val list = troops
        val idx = HunterTroops.current(nextTroop, list.size)
        val troop = list[idx]
        nextTroop = HunterTroops.next(idx, list.size) // 다음 발사는 다음 부대. 마지막이면 1번으로.
        beforeTap()
        val main = Handler(Looper.getMainLooper())
        // 반자동 감지가 이미 창이 뜬 것을 확인한 뒤라면 readyMs를 기다리지 않고 즉시 부대를 누른다
        val first = if (skipReadyDelay) SETTLE_MS else maxOf(SETTLE_MS, t.readyMs)
        main.postDelayed({ tap(service, troop.x.toFloat(), troop.y.toFloat()); onTroopTap() }, first)
        main.postDelayed({
            tap(service, dispatchX.toFloat(), dispatchY.toFloat())
            onMarchTap()
            val label = if (list.size > 1) T.x.hunterMarchN(idx + 1, list.size) else T.x.hunterFire
            Toast.makeText(service, label, Toast.LENGTH_SHORT).show()
        }, first + t.gapMs)
        main.postDelayed({ afterTap() }, first + t.gapMs + 150L)
        return true
    }

    /** 오버레이가 투과 상태로 바뀔 시간. */
    private const val SETTLE_MS = 40L

    private fun tap(service: AccessibilityService, x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        service.dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, HunterTiming.TAP_MS)).build(), null, null
        )
    }
}
