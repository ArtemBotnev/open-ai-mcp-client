package org.example

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

fun main() {
    configureLogging()

    runBlocking {
        val projectDir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        val config = loadAppConfig(projectDir)
        val endpointCandidates = buildEndpointCandidates(config.remoteBaseUrl)
        var connectedClient: io.modelcontextprotocol.kotlin.sdk.client.Client? = null
        val httpClient = HttpClient(CIO) {
            install(SSE)
        }

        try {
            println("⏳ Подключение к удаленному MCP серверу...")
            val connection = connectRemoteClient(httpClient, endpointCandidates)
            connectedClient = connection.client

            println("✅ Успешно подключено к MCP серверу!")
            println("🔗 Транспорт: ${connection.transportLabel}")
            println("🧠 OpenAI model: ${config.openAiModel}")
            println("🧭 Pipeline mode: ${if (config.pipelineEnabled) "sequential" else "legacy"}")
            println("🕒 Default time zone: ${config.defaultTimeZone.id}")

            val openAiClient = OpenAiChatClient(
                httpClient = httpClient,
                apiKey = config.openAiApiKey,
                baseUrl = config.openAiBaseUrl,
                model = config.openAiModel,
            )

            ConsoleChatAgent(
                mcpClient = connection.client,
                openAiClient = openAiClient,
                serverInstructions = connection.client.serverInstructions,
                pipelineEnabled = config.pipelineEnabled,
                maxToolIterations = config.pipelineMaxIterations,
                defaultTimeZone = config.defaultTimeZone,
            ).run()
        } catch (e: Exception) {
            println("❌ Ошибка при выполнении: ${userSafeErrorMessage(e)}")
        } finally {
            runCatching { connectedClient?.close() }
            httpClient.close()
            println("\n🔌 Соединение закрыто.")
        }
    }
}

private fun configureLogging() {
    System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")
    System.setProperty("org.slf4j.simpleLogger.showThreadName", "false")
    System.setProperty("org.slf4j.simpleLogger.showLogName", "false")
    System.setProperty("org.slf4j.simpleLogger.showShortLogName", "false")
}

private fun userSafeErrorMessage(error: Throwable): String =
    error.message
        ?.takeIf { it.isNotBlank() }
        ?.replace(Regex("""https?://\S+"""), "[hidden]")
        ?: "подробности скрыты"
