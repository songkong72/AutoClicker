package com.sejun.autoclicker

/** 앱 아이콘을 눌렀을 때 첫 화면을 건너뛰고 바로 막대를 띄울지 결정한다. */
enum class LaunchAction {
    /** 첫 화면을 건너뛰고 바로 게임 위 막대·과녁·시계를 띄운다. */
    SHOW_OVERLAY,
    /** 막대가 이미 떠 있을 때: 큰 앱 화면 대신 2탭 설정 팝업을 연다. */
    OPEN_SETTINGS_POPUP,
    /** 접근성 스위치는 켜져 있으나 설치/업데이트 직후라 서비스가 아직 연결 중일 때. */
    WAIT_SERVICE_AND_SHOW,
    /** 접근성 동의 전이거나 접근성 스위치가 꺼져 있을 때만 큰 앱 화면을 연다. */
    OPEN_HOME,
}

object LaunchDecider {
    fun decide(
        disclosureAgreed: Boolean,
        accessibilityEnabled: Boolean,
        serviceRunning: Boolean,
        overlaysShowing: Boolean,
    ): LaunchAction = when {
        !disclosureAgreed || !accessibilityEnabled -> LaunchAction.OPEN_HOME
        !serviceRunning -> LaunchAction.WAIT_SERVICE_AND_SHOW
        overlaysShowing -> LaunchAction.OPEN_SETTINGS_POPUP
        else -> LaunchAction.SHOW_OVERLAY
    }
}
