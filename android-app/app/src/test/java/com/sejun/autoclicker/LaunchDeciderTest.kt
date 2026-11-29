package com.sejun.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchDeciderTest {
    @Test fun `권한이 켜져 있고 막대가 꺼져 있으면 첫 화면을 건너뛰고 바로 막대를 띄운다`() {
        assertEquals(
            LaunchAction.SHOW_OVERLAY,
            LaunchDecider.decide(
                disclosureAgreed = true,
                accessibilityEnabled = true,
                serviceRunning = true,
                overlaysShowing = false,
            ),
        )
    }

    @Test fun `막대가 이미 떠 있을 때 앱 아이콘을 다시 누르면 큰 화면 대신 2탭 설정 팝업을 연다`() {
        assertEquals(
            LaunchAction.OPEN_SETTINGS_POPUP,
            LaunchDecider.decide(
                disclosureAgreed = true,
                accessibilityEnabled = true,
                serviceRunning = true,
                overlaysShowing = true,
            ),
        )
    }

    @Test fun `설치나 업데이트 직후 접근성이 켜져 있는데 서비스가 재연결 중이면 연결되자마자 막대를 띄운다`() {
        assertEquals(
            LaunchAction.WAIT_SERVICE_AND_SHOW,
            LaunchDecider.decide(
                disclosureAgreed = true,
                accessibilityEnabled = true,
                serviceRunning = false,
                overlaysShowing = false,
            ),
        )
    }

    @Test fun `접근성 안내에 아직 동의하지 않았으면 첫 화면을 연다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(
                disclosureAgreed = false,
                accessibilityEnabled = true,
                serviceRunning = true,
                overlaysShowing = false,
            ),
        )
    }

    @Test fun `접근성 스위치가 꺼져 있으면 첫 화면을 열어 권한 설정을 돕는다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(
                disclosureAgreed = true,
                accessibilityEnabled = false,
                serviceRunning = false,
                overlaysShowing = false,
            ),
        )
    }
}
