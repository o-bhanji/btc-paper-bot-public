package com.banjii.bot.lambda

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.banjii.bot.bot.orchestration.BotRunner
import tools.jackson.module.kotlin.jacksonObjectMapper

class LambdaHandler : RequestHandler<Map<String, Any>, String> {
    private val objectMapper = jacksonObjectMapper()

    override fun handleRequest(
        input: Map<String, Any>,
        context: Context,
    ): String {
        val result = BotRunner().run()
        return objectMapper.writeValueAsString(result)
    }
}
