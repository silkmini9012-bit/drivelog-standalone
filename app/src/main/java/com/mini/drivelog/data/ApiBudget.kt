package com.mini.drivelog.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 테슬라 요금 지키기.
 * 테슬라는 매달 10달러까지 무료(요청 약 5,000번). 이 앱은 그 안에서만 쓴다.
 * 평소에는 차가 위치를 직접 보내 주므로(1번 약 0.01원) 이 조회(1번 약 2.8원)는 거의 쓰지 않는다.
 *  - 차가 보내 주는 방식일 때: 신호가 안 올 때만 대신 조회하고, 한 달 1,000번에서 멈춤
 *  - 그 전 방식일 때: 3,500번부터 아껴 쓰고 4,300번에서 멈춤
 *    (다 쓰면 테슬라가 차의 신호 설정까지 지우므로 여유를 남긴다)
 * 테슬라 개발자 화면의 '청구 한도'를 0으로 두면, 혹시 넘어도 테슬라가 막아서 돈이 안 나간다.
 */
object ApiBudget {
    const val SAVE_FROM = 3500
    const val STOP_AT = 4300
    const val LIVE_STOP_AT = 1000

    private fun month(): String = SimpleDateFormat("yyyyMM", Locale.KOREA).format(Date())

    @Synchronized
    fun count() {
        val m = month()
        if (Prefs.apiMonth != m) {
            Prefs.apiMonth = m
            Prefs.apiCount = 0
        }
        Prefs.apiCount = Prefs.apiCount + 1
    }

    fun used(): Int = if (Prefs.apiMonth == month()) Prefs.apiCount else 0
    fun saving(): Boolean = used() >= SAVE_FROM
    fun stopped(): Boolean = used() >= (if (Prefs.telemetryLive) LIVE_STOP_AT else STOP_AT)
    /** 화면 표시용: 이번 달 예상 요금(달러, 무료 10달러 안이면 0원) */
    fun usedDollars(): Double = used() / 500.0
}
