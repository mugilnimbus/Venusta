package com.venusta.app.ledger

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlin.math.roundToInt

internal fun calculateEmiPaymentMinor(principalMinor: Long, annualInterestBps: Int, months: Int): Long {
    if (principalMinor <= 0 || months <= 0) return 0
    val monthlyRate = annualInterestBps / 10_000.0 / 12.0
    if (monthlyRate == 0.0) return kotlin.math.ceil(principalMinor.toDouble() / months).toLong()
    val factor = Math.pow(1.0 + monthlyRate, months.toDouble())
    return kotlin.math.round(principalMinor * monthlyRate * factor / (factor - 1.0)).toLong()
}

/** Returns the nominal annual rate in basis points implied by a fixed amortising payment. */
internal fun deriveAnnualInterestBps(principalMinor: Long, monthlyPaymentMinor: Long, months: Int): Int? {
    if (principalMinor <= 0 || monthlyPaymentMinor <= 0 || months <= 0) return null
    val total = monthlyPaymentMinor.toDouble() * months
    if (total + 0.5 < principalMinor) return null
    if (kotlin.math.abs(total - principalMinor) < 1.0) return 0
    fun payment(rate: Double): Double {
        if (rate == 0.0) return principalMinor.toDouble() / months
        val factor = Math.pow(1.0 + rate, months.toDouble())
        return principalMinor * rate * factor / (factor - 1.0)
    }
    var low = 0.0
    var high = 1.0
    if (payment(high) < monthlyPaymentMinor) return null
    repeat(100) {
        val mid = (low + high) / 2.0
        if (payment(mid) < monthlyPaymentMinor) low = mid else high = mid
    }
    return (((low + high) / 2.0) * 12.0 * 10_000.0).roundToInt().coerceIn(0, 1_000_000)
}
