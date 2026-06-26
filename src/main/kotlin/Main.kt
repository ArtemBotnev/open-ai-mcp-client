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
        val connectedServers = mutableListOf<ConnectedServer>()
        val httpClient = HttpClient(CIO) {
            install(SSE)
        }

        try {
            println("⏳ Подключение к MCP серверам...")
            config.mcpServers.forEach { serverConfig ->
                val endpointCandidates = buildEndpointCandidates(serverConfig.baseUrl)
                runCatching {
                    connectRemoteClient(httpClient, endpointCandidates)
                }.onSuccess { connection ->
                    connectedServers += ConnectedServer(
                        config = serverConfig,
                        client = connection.client,
                        transportLabel = connection.transportLabel,
                    )
                    println("✅ MCP сервер '${serverConfig.id}' подключен (${connection.transportLabel})")
                }.onFailure { error ->
                    if (serverConfig.required) {
                        error(
                            "Не удалось подключить обязательный MCP сервер '${serverConfig.id}': " +
                                "${userSafeErrorMessage(error)}",
                        )
                    }

                    println("⚠️ MCP сервер '${serverConfig.id}' пропущен: ${userSafeErrorMessage(error)}")
                }
            }

            check(connectedServers.isNotEmpty()) {
                "Не удалось подключиться ни к одному MCP серверу."
            }

            val mcpGateway = MultiServerMcpGateway(connectedServers)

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
                mcpGateway = mcpGateway,
                openAiClient = openAiClient,
                serverInstructions = mcpGateway.combinedServerInstructions(),
                pipelineEnabled = config.pipelineEnabled,
                maxToolIterations = config.pipelineMaxIterations,
                defaultTimeZone = config.defaultTimeZone,
            ).run()
        } catch (e: Exception) {
            println("❌ Ошибка при выполнении: ${userSafeErrorMessage(e)}")
        } finally {
            connectedServers.forEach { connection ->
                runCatching { connection.client.close() }
            }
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

internal fun userSafeErrorMessage(error: Throwable): String =
    error.message
        ?.takeIf { it.isNotBlank() }
        ?.replace(Regex("""https?://\S+"""), "[hidden]")
        ?: "подробности скрыты"
