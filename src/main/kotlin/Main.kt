package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.mcpSseTransport
import io.modelcontextprotocol.kotlin.sdk.client.mcpStreamableHttpTransport
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Path
import java.util.Properties
import kotlin.time.Duration.Companion.seconds

fun main() = runBlocking {
    val projectDir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
    val properties = loadLocalProperties(projectDir.resolve("local.properties"))
    val remoteBaseUrl = resolveRemoteBaseUrl(properties)
    val endpointCandidates = buildEndpointCandidates(remoteBaseUrl)
    var connectedClient: Client? = null
    val httpClient = HttpClient(CIO) {
        install(SSE)
    }

    try {
        println("⏳ Подключение к удаленному MCP серверу: $remoteBaseUrl")
        val connection = connectRemoteClient(httpClient, endpointCandidates)
        val client = connection.client
        connectedClient = client

        println("✅ Успешно подключено к MCP серверу!")
        println("🔗 Транспорт: ${connection.transportLabel}")

        // 1. Запрашиваем доступные инструменты
        val toolsResponse = client.listTools()
        println("\n🤖 Доступные инструменты от сервера:")
        toolsResponse.tools.forEach { tool ->
            println("- ${tool.name}: ${tool.description}")
        }
    } catch (e: Exception) {
        println("❌ Ошибка при выполнении: ${e.message}")
        e.printStackTrace()
    } finally {
        runCatching { connectedClient?.close() }
        httpClient.close()
        println("\n🔌 Соединение закрыто.")
    }
}

private data class ConnectedClient(
    val client: Client,
    val transportLabel: String,
)

private fun loadLocalProperties(path: Path): Properties {
    val properties = Properties()
    path.toFile().inputStream().use(properties::load)
    return properties
}

private fun resolveRemoteBaseUrl(properties: Properties): String =
    System.getenv("MCP_SERVER_BASE_URL")
        ?.takeIf { it.isNotBlank() }
        ?: properties.getProperty("weather.mcp.server.baseUrl")
            ?.takeIf { it.isNotBlank() }
        ?: error(
            "Не найден URL удаленного MCP сервера. " +
                "Укажите MCP_SERVER_BASE_URL или weather.mcp.server.baseUrl в local.properties.",
        )

private fun buildEndpointCandidates(baseUrl: String): List<String> {
    val normalizedBaseUrl = baseUrl.trim().removeSuffix("/")
    val path = java.net.URI(normalizedBaseUrl).path.orEmpty()

    return buildList {
        when {
            path.isBlank() || path == "/" -> {
                add("$normalizedBaseUrl/mcp")
                add(normalizedBaseUrl)
            }

            path.endsWith("/mcp") -> add(normalizedBaseUrl)

            else -> {
                add(normalizedBaseUrl)
                add("$normalizedBaseUrl/mcp")
            }
        }
    }.distinct()
}

private suspend fun connectRemoteClient(
    httpClient: HttpClient,
    endpointCandidates: List<String>,
): ConnectedClient {
    val failures = mutableListOf<String>()

    endpointCandidates.forEach { endpoint ->
        attemptConnection(
            transportLabel = "Streamable HTTP ($endpoint)",
            failures = failures,
        ) {
            httpClient.mcpStreamableHttpTransport(endpoint)
        }?.let { return it }

        attemptConnection(
            transportLabel = "SSE ($endpoint)",
            failures = failures,
        ) {
            httpClient.mcpSseTransport(endpoint)
        }?.let { return it }
    }

    error(
        buildString {
            appendLine("Не удалось подключиться к удаленному MCP серверу.")
            appendLine("Проверенные варианты:")
            failures.forEach { appendLine("- $it") }
        }.trim(),
    )
}

private suspend fun attemptConnection(
    transportLabel: String,
    failures: MutableList<String>,
    transportFactory: () -> Transport,
): ConnectedClient? {
    val client = createClient()

    return try {
        withTimeout(10.seconds) {
            client.connect(transportFactory())
        }
        ConnectedClient(
            client = client,
            transportLabel = transportLabel,
        )
    } catch (e: Exception) {
        runCatching { client.close() }
        failures += "$transportLabel -> ${e.message ?: e::class.simpleName.orEmpty()}"
        null
    }
}

private fun createClient(): Client =
    Client(
        clientInfo = Implementation(
            name = "my-mcp-kotlin-client",
            version = "1.0.0",
        ),
    )
