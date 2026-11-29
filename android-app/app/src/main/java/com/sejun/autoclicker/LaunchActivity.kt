package com.sejun.autoclicker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * 앱 아이콘을 눌렀을 때 큰 첫 화면 없이 바로 막대·과녁·시계를 띄우는 투명 진입 화면.
 * - 접근성 동의 전이거나 권한이 꺼져 있을 때만 큰 화면([HomeActivity])을 연다.
 * - 권한이 켜져 있고 막대가 꺼져 있으면: 바로 막대·과녁·시계만 띄우고 닫힌다.
 * - 설치/업데이트 직후라 접근성 서비스가 아직 재연결 중이면: 연결되자마자 막대를 띄우도록 예약한다.
 * - 막대가 이미 떠 있으면: 큰 화면 대신 2탭 설정 팝업만 연다.
 */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        T.use(this)

        val service = AutoClickService.instance
        val action = LaunchDecider.decide(
            disclosureAgreed = ProminentDisclosureDialog.isAgreed(this),
            accessibilityEnabled = AutoClickService.hasAccessibilityPermission(this),
            serviceRunning = service != null,
            overlaysShowing = service?.isOverlaysShowing() == true,
        )

        when (action) {
            LaunchAction.SHOW_OVERLAY -> {
                service?.showOverlays()
                if (service?.isOverlaysShowing() == true) {
                    Toast.makeText(this, T.a.quickLaunched, Toast.LENGTH_SHORT).show()
                }
            }
            LaunchAction.OPEN_SETTINGS_POPUP -> {
                service?.openSettingsFromOutside()
            }
            LaunchAction.WAIT_SERVICE_AND_SHOW -> {
                AutoClickService.pendingShowOverlays = true
                Toast.makeText(this, T.a.quickLaunched, Toast.LENGTH_SHORT).show()
            }
            LaunchAction.OPEN_HOME -> {
                startActivity(
                    Intent(this, HomeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
        }

        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
