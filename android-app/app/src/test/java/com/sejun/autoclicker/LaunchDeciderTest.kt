package com.sejun.autoclicker

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchDeciderTest {
    @Test fun `권한이 켜져 있고 막대가 꺼져 있으면 첫 화면을 건너뛰고 바로 막대를 띄운다`() {
        assertEquals(
            LaunchAction.SHOW_OVERLAY,
            LaunchDecider.decide(disclosureAgreed = true, serviceRunning = true, overlaysShowing = false),
        )
    }

    @Test fun `막대가 이미 떠 있을 때 앱 아이콘을 다시 누르면 첫 화면을 연다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(disclosureAgreed = true, serviceRunning = true, overlaysShowing = true),
        )
    }

    @Test fun `접근성 안내에 아직 동의하지 않았으면 첫 화면을 연다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(disclosureAgreed = false, serviceRunning = true, overlaysShowing = false),
        )
    }

    @Test fun `접근성 서비스가 꺼져 있으면 첫 화면을 열어 권한 설정을 돕는다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(disclosureAgreed = true, serviceRunning = false, overlaysShowing = false),
        )
    }

    @Test fun `처음 설치한 상태에서는 첫 화면을 연다`() {
        assertEquals(
            LaunchAction.OPEN_HOME,
            LaunchDecider.decide(disclosureAgreed = false, serviceRunning = false, overlaysShowing = false),
        )
    }
}
