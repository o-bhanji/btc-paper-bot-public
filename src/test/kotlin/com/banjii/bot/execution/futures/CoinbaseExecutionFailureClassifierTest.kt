package com.banjii.bot.execution.futures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A post-only rejection is not a fault.
 *
 * It means the market moved between reading the book and submitting, so the order would have crossed
 * the spread and filled as a taker — the exact outcome a resting entry exists to prevent. Coinbase
 * reports it through the same failure channel as a genuine rejection, so without its own category it
 * would land in `EXCHANGE_RULES` beside insufficient funds and be read as something broken.
 */
class CoinbaseExecutionFailureClassifierTest {
    @Test
    fun `a post-only rejection gets its own category`() {
        val classified = CoinbaseExecutionFailureClassifier.classify("PREVIEW_POST_ONLY_WOULD_CROSS")

        assertThat(CoinbaseExecutionFailureClassifier.category(classified))
            .isEqualTo(CoinbaseExecutionFailureClassifier.POST_ONLY_REJECTED)
    }

    /** The venue's exact spelling is undocumented and unobserved, so the match is on the substring. */
    @Test
    fun `post-only is recognised however the venue spells it`() {
        listOf(
            "POST_ONLY_ORDER_WOULD_CROSS_SPREAD",
            "Order would cross the spread (post only)",
            "post_only violation",
        ).forEach { message ->
            assertThat(CoinbaseExecutionFailureClassifier.category(CoinbaseExecutionFailureClassifier.classify(message)))
                .describedAs(message)
                .isEqualTo(CoinbaseExecutionFailureClassifier.POST_ONLY_REJECTED)
        }
    }

    /**
     * Ordering guard. `INVALID_REQUEST` and the other `EXCHANGE_RULES` strings are common in real
     * rejection payloads, and a post-only message carrying one must still classify as post-only.
     */
    @Test
    fun `post-only wins over the exchange-rules strings it may appear beside`() {
        val classified = CoinbaseExecutionFailureClassifier.classify("INVALID_REQUEST: POST_ONLY would cross")

        assertThat(CoinbaseExecutionFailureClassifier.category(classified))
            .isEqualTo(CoinbaseExecutionFailureClassifier.POST_ONLY_REJECTED)
    }

    /**
     * Retrying is wrong: the order was refused because filling it would have cost the taker fee, so a
     * resubmission either fails again or succeeds at the price the rejection protected against.
     */
    @Test
    fun `a post-only rejection is not retryable`() {
        val classified = CoinbaseExecutionFailureClassifier.classify("POST_ONLY_WOULD_CROSS")

        assertThat(CoinbaseExecutionFailureClassifier.isRetryable(classified)).isFalse()
    }

    @Test
    fun `the reason text is preserved for the logs`() {
        val classified = CoinbaseExecutionFailureClassifier.classify("PREVIEW_POST_ONLY_WOULD_CROSS")

        assertThat(classified).contains("PREVIEW_POST_ONLY_WOULD_CROSS")
    }

    @Test
    fun `unrelated failures keep the categories they had`() {
        val cases =
            mapOf(
                "HTTP 401 unauthorized" to "AUTH",
                "429 rate limit exceeded" to "RATE_LIMIT",
                "INSUFFICIENT_FUNDS" to "EXCHANGE_RULES",
                "connect timed out" to "NETWORK",
                "503 service unavailable" to "EXCHANGE_UNAVAILABLE",
                "something else entirely" to "UNKNOWN",
            )

        cases.forEach { (message, expected) ->
            assertThat(CoinbaseExecutionFailureClassifier.category(CoinbaseExecutionFailureClassifier.classify(message)))
                .describedAs(message)
                .isEqualTo(expected)
        }
    }
}
