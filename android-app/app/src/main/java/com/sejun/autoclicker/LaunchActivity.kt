package com.sejun.autoclicker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * 앱 아이콘을 눌렀을 때 첫 화면을 건너뛰고 바로 게임 위 막대를 띄우는 투명 진입 화면.
 * - 권한이 켜져 있고 막대가 꺼져 있으면: 첫 화면 깜빡임 없이 막대·과녁만 띄우고 바로 닫힌다.
 * - 막대가 이미 떠 있거나 권한 설정이 필요하면: 앱 첫 화면([HomeActivity])을 연다.
 */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        T.use(this)

        val service = AutoClickService.instance
        val action = LaunchDecider.decide(
            disclosureAgreed = ProminentDisclosureDialog.isAgreed(this),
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
