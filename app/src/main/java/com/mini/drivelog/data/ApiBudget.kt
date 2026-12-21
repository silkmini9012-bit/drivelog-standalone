package com.mini.drivelog.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 테슬라 요금 지키기.
 * 테슬라는 매달 10달러까지 무료(요청 약 5,000번). 이 앱은 그 안에서만 쓴다.
 *  - 4,000번(약 8달러)부터: 아껴 쓰기 (주행 중 30초 간격, 주차 중 조회 안 함)
 *  - 4,700번(약 9.4달러)부터: 이번 달은 테슬라 조회를 멈춤 (다음 달 1일에 자동으로 다시 시작)
 * 테슬라 개발자 화면의 '청구 한도'를 0으로 두면, 혹시 넘어도 테슬라가 막아서 돈이 안 나간다.
 */
object ApiBudget {
    const val SAVE_FROM = 4000
    const val STOP_AT = 4700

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
    fun stopped(): Boolean = used() >= STOP_AT
    /** 화면 표시용: 이번 달 예상 요금(달러, 무료 10달러 안이면 0원) */
    fun usedDollars(): Double = used() / 500.0
}
