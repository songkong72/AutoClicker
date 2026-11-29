package com.sejun.autoclicker

/** 앱 아이콘을 눌렀을 때 첫 화면을 건너뛰고 바로 막대를 띄울지 결정한다. */
enum class LaunchAction {
    /** 첫 화면을 건너뛰고 바로 게임 위 막대와 과녁을 띄운다. */
    SHOW_OVERLAY,
    /** 앱 첫 화면(권한 설정·방 바꾸기·관리)을 연다. */
    OPEN_HOME,
}

object LaunchDecider {
    fun decide(
        disclosureAgreed: Boolean,
        serviceRunning: Boolean,
        overlaysShowing: Boolean,
    ): LaunchAction =
        if (disclosureAgreed && serviceRunning && !overlaysShowing) LaunchAction.SHOW_OVERLAY
        else LaunchAction.OPEN_HOME
}
