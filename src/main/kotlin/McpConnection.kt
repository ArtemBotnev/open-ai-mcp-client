package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.mcpSseTransport
import io.modelcontextprotocol.kotlin.sdk.client.mcpStreamableHttpTransport
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.ktor.client.HttpClient
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

data class ConnectedClient(
    val client: Client,
    val transportLabel: String,
)

fun buildEndpointCandidates(baseUrl: String): List<String> {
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

suspend fun connectRemoteClient(
    httpClient: HttpClient,
    endpointCandidates: List<String>,
): ConnectedClient {
    val failures = mutableListOf<String>()

    endpointCandidates.forEach { endpoint ->
        attemptConnection(
            transportLabel = "Streamable HTTP",
            failures = failures,
        ) {
            httpClient.mcpStreamableHttpTransport(endpoint)
        }?.let { return it }

        attemptConnection(
            transportLabel = "SSE",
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
        failures += "$transportLabel -> ${e::class.simpleName ?: "Ошибка подключения"}"
        null
    }
}

private fun createClient(): Client =
    Client(
        clientInfo = Implementation(
            name = "my-mcp-kotlin-client",
            version = "1.1.0",
        ),
    )
