package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

data class ConnectedServer(
    val config: McpServerConfig,
    val client: Client,
    val transportLabel: String,
)

private data class ToolRoute(
    val connection: ConnectedServer,
    val remoteToolName: String,
)

class MultiServerMcpGateway(
    private val connections: List<ConnectedServer>,
) {
    private var toolRoutes: Map<String, ToolRoute> = emptyMap()

    suspend fun loadTools(): List<Tool> {
        val routes = linkedMapOf<String, ToolRoute>()
        val exposedTools = mutableListOf<Tool>()

        connections.forEach { connection ->
            loadServerTools(connection.client).forEach { tool ->
                val exposedName = exposedToolName(connection.config.id, tool.name)
                check(routes.putIfAbsent(exposedName, ToolRoute(connection, tool.name)) == null) {
                    "Конфликт инструментов: '$exposedName' зарегистрирован более одного раза."
                }

                exposedTools += tool.copy(
                    name = exposedName,
                    description = namespacedDescription(connection.config.id, tool.name, tool.description),
                )
            }
        }

        toolRoutes = routes
        return exposedTools
    }

    suspend fun callTool(
        exposedName: String,
        arguments: JsonObject,
    ): CallToolResult {
        val route = toolRoutes[exposedName]
            ?: error("Инструмент '$exposedName' не зарегистрирован.")

        return route.connection.client.callTool(
            CallToolRequest(
                CallToolRequestParams(
                    name = route.remoteToolName,
                    arguments = arguments,
                ),
            ),
        )
    }

    fun combinedServerInstructions(): String? =
        connections.mapNotNull { connection ->
            connection.client.serverInstructions
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.let { instructions ->
                    buildString {
                        appendLine("Сервер ${connection.config.id}:")
                        append(instructions)
                    }
                }
        }
            .takeIf(List<String>::isNotEmpty)
            ?.joinToString("\n\n")

    private suspend fun loadServerTools(client: Client): List<Tool> {
        val tools = mutableListOf<Tool>()
        var cursor: String? = null

        do {
            val response = client.listTools(ListToolsRequest(PaginatedRequestParams(cursor = cursor)))
            tools += response.tools
            cursor = response.nextCursor
        } while (cursor != null)

        return tools
    }

    private fun exposedToolName(serverId: String, remoteToolName: String): String {
        val rawName = "${serverId}__${remoteToolName}"
        val sanitizedName = rawName.map(::normalizeToolNameChar).joinToString("")
            .replace(Regex("_+"), "_")
            .trim('_')
            .ifBlank { "tool" }

        if (sanitizedName.length <= 64 && sanitizedName == rawName) {
            return sanitizedName
        }

        val suffix = shortHash(rawName)
        val base = sanitizedName.take((64 - suffix.length - 1).coerceAtLeast(1)).trimEnd('_')
        return "${base}_$suffix"
    }

    private fun namespacedDescription(serverId: String, remoteToolName: String, description: String?): String =
        description
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { "[$serverId/$remoteToolName] $it" }
            ?: "[$serverId/$remoteToolName] Инструмент MCP сервера '$serverId'."

    private fun normalizeToolNameChar(char: Char): String =
        if (char.isLetterOrDigit() || char == '_' || char == '-') {
            char.toString()
        } else {
            "_"
        }

    private fun shortHash(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(8)
}
