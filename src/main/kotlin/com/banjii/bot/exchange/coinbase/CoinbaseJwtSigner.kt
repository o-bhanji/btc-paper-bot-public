package com.banjii.bot.exchange.coinbase

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.io.StringReader
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64

private const val DEFAULT_COINBASE_ISSUER = "coinbase-cloud"
private const val JWT_EXPIRY_SECONDS = 120L
private const val DER_SEQUENCE_TAG = 0x30
private const val DER_INTEGER_TAG = 0x02
private const val DER_LONG_LENGTH_FLAG = 0x80
private const val DER_LONG_LENGTH_MASK = 0x7f
private const val BYTE_MASK = 0xff
private const val ES256_COMPONENT_SIZE = 32
private const val ES256_SIGNATURE_SIZE = 64
private const val ZERO_PREFIX_BYTE = 0

class CoinbaseJwtSigner(
    private val apiKey: String,
    rawSecret: String,
    private val issuer: String = DEFAULT_COINBASE_ISSUER,
    /**
     * The `aud` claim, omitted by default.
     *
     * CDP's JWT specification lists `aud: ["cdp_service"]` as required, but `api.coinbase.com` accepts
     * tokens without it — every live call this system makes proves that. It is therefore opt-in rather
     * than default: adding a claim the working host does not ask for is a change to every signed
     * request in the system, and this one exists to probe a host that may be stricter.
     */
    private val audience: List<String>? = null,
    /**
     * Overrides the `nonce` header, which otherwise carries the current epoch second.
     *
     * CDP's specification asks for a random hex string of about 16 characters. Epoch seconds satisfy
     * "changes every request" and `api.coinbase.com` accepts them, but a stricter validator might not.
     */
    private val nonceFactory: (() -> String)? = null,
) {
    private val privateKey: PrivateKey = parseEcPrivateKey(normalizePem(rawSecret))

    fun buildRestJwt(
        method: String,
        host: String,
        path: String,
    ): String = buildJwt("${method.uppercase()} $host$path")

    /**
     * A token with **no `uri` claim**, which is the shape Coinbase's WebSocket authentication uses.
     *
     * A REST JWT binds itself to exactly one endpoint through `uri`. A connection-level or
     * protocol-level authentication has no single endpoint to name, so the claim is omitted rather
     * than guessed at.
     */
    fun buildConnectionJwt(): String = buildJwt(uri = null)

    /**
     * Any literal `uri` claim, or none. An escape hatch for probing a host whose expected value is not
     * documented — a JSON-RPC gateway has no HTTP path to bind to, so `METHOD host/path` may not be
     * what it verifies against.
     */
    fun buildJwtWithUri(uri: String?): String = buildJwt(uri)

    private fun buildJwt(uri: String?): String {
        val now = Instant.now().epochSecond
        val payload =
            buildMap<String, Any> {
                put("iss", issuer)
                put("sub", apiKey)
                put("nbf", now)
                put("exp", now + JWT_EXPIRY_SECONDS)
                uri?.let { put("uri", it) }
                audience?.let { put("aud", it) }
            }
        val header =
            mapOf(
                "alg" to "ES256",
                "typ" to "JWT",
                "kid" to apiKey,
                "nonce" to (nonceFactory?.invoke() ?: now.toString()),
            )

        val mapper = jacksonObjectMapper()
        val enc = Base64.getUrlEncoder().withoutPadding()
        val headerPart = enc.encodeToString(mapper.writeValueAsBytes(header))
        val payloadPart = enc.encodeToString(mapper.writeValueAsBytes(payload))
        val signingInput = "$headerPart.$payloadPart"

        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(privateKey)
        sig.update(signingInput.toByteArray(Charsets.UTF_8))
        val derSignature = sig.sign()
        val joseSignature = derToJoseEs256(derSignature)
        val sigPart = enc.encodeToString(joseSignature)

        return "$signingInput.$sigPart"
    }

    private fun normalizePem(raw: String): String = raw.replace("\\n", "\n").trim()

    private fun parseEcPrivateKey(pem: String): PrivateKey {
        return tryPkcs8First(pem) ?: parseWithPemParser(pem)
    }

    private fun tryPkcs8First(pem: String): PrivateKey? {
        val base64 =
            pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace("\\s".toRegex(), "")
        if (base64.isBlank()) return null
        return try {
            val der = Base64.getDecoder().decode(base64)
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
        } catch (_: Exception) {
            null
        }
    }

    private fun parseWithPemParser(pem: String): PrivateKey {
        PEMParser(StringReader(pem)).use { parser ->
            val obj = parser.readObject() ?: error("Could not parse private key PEM")
            val converter = JcaPEMKeyConverter()
            return when (obj) {
                is PEMKeyPair -> converter.getPrivateKey(obj.privateKeyInfo)
                is PrivateKeyInfo -> converter.getPrivateKey(obj)
                else -> error("Unsupported key format: ${obj.javaClass.simpleName}")
            }
        }
    }

    private fun derToJoseEs256(der: ByteArray): ByteArray {
        require(der.isNotEmpty() && der[0].toInt() == DER_SEQUENCE_TAG) { "Invalid DER ECDSA signature" }
        var index = 1
        val seqLen = der[index].toInt() and BYTE_MASK
        index += if (seqLen and DER_LONG_LENGTH_FLAG != 0) 1 + (seqLen and DER_LONG_LENGTH_MASK) else 1

        require(der[index].toInt() == DER_INTEGER_TAG) { "Invalid DER ECDSA signature (R marker)" }
        index += 1
        val rLen = der[index].toInt() and BYTE_MASK
        index += 1
        val r = der.copyOfRange(index, index + rLen)
        index += rLen

        require(der[index].toInt() == DER_INTEGER_TAG) { "Invalid DER ECDSA signature (S marker)" }
        index += 1
        val sLen = der[index].toInt() and BYTE_MASK
        index += 1
        val s = der.copyOfRange(index, index + sLen)

        val out = ByteArray(ES256_SIGNATURE_SIZE)
        copyIntToFixed(r, out, 0)
        copyIntToFixed(s, out, ES256_COMPONENT_SIZE)
        return out
    }

    private fun copyIntToFixed(
        src: ByteArray,
        out: ByteArray,
        offset: Int,
    ) {
        var value = src
        while (value.isNotEmpty() && value[0].toInt() == ZERO_PREFIX_BYTE) {
            value = value.copyOfRange(1, value.size)
        }
        require(value.size <= ES256_COMPONENT_SIZE) { "ECDSA integer too large" }
        val pad = ES256_COMPONENT_SIZE - value.size
        value.copyInto(out, offset + pad)
    }
}
