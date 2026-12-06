package com.banjii.bot.performance

import java.text.NumberFormat
import java.util.Locale

object ReportFormat {
    fun euro(value: Double): String = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(value)

    fun percent(value: Double): String = "${decimal(value)}%"

    fun btc(value: Double): String = decimal(value, maximumFractionDigits = 8)

    fun minutes(value: Double): String = decimal(value, maximumFractionDigits = 1)

    fun decimal(
        value: Double,
        maximumFractionDigits: Int = 2,
    ): String =
        NumberFormat.getNumberInstance(Locale.GERMANY).apply {
            minimumFractionDigits = 0
            this.maximumFractionDigits = maximumFractionDigits
        }.format(value)
}
