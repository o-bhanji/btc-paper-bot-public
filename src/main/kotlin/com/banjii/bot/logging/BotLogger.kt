package com.banjii.bot.logging

import java.time.Instant

object BotLogger {
    fun info(message: String) {
        log(level = "INFO", message = message)
    }

    fun error(message: String) {
        log(level = "ERROR", message = message)
    }

    private fun log(
        level: String,
        message: String,
    ) {
        println("[${Instant.now()}] [$level] $message")
    }
}
