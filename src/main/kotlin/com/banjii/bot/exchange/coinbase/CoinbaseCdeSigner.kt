package com.banjii.bot.exchange.coinbase

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class CoinbaseCdeSigner(
    private val apiSecret: String,
) {
    fun sign(
        timestampSeconds: String,
        method: String,
        requestPath: String,
        body: String = "",
    ): String {
        val payload = timestampSeconds + method.uppercase() + requestPath + body
        val mac = Mac.getInstance(HMAC_SHA256)
        val keyBytes = decodeSecret(apiSecret)
        mac.init(SecretKeySpec(keyBytes, HMAC_SHA256))
        val signature = mac.doFinal(payload.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(signature)
    }

    private fun decodeSecret(secret: String): ByteArray {
        val trimmed = secret.trim()
        return runCatching { Base64.getDecoder().decode(trimmed) }
            .getOrElse { trimmed.toByteArray(StandardCharsets.UTF_8) }
    }

    private companion object {
        const val HMAC_SHA256 = "HmacSHA256"
    }
}
