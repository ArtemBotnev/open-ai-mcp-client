package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.error as toolError
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class ConsoleChatAgent(
    private val mcpClient: Client,
    private val openAiClient: OpenAiChatClient,
    private val serverInstructions: String?,
) {
    private val conversation = mutableListOf<JsonObject>()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun run() {
        val tools = loadAllTools()
        printToolCatalog(tools)

        conversation += systemMessage(buildSystemPrompt(tools))

        println()
        println("💬 Чат запущен. Для выхода введите exit.")

        while (true) {
            print("\nВы> ")
            System.out.flush()

            val userInput = readlnOrNull()?.trim() ?: break
            if (userInput.isBlank()) {
                continue
            }
            if (userInput.equals("exit", ignoreCase = true) || userInput.equals("quit", ignoreCase = true)) {
                break
            }

            conversation += userMessage(userInput)
            val answer = resolveAssistantReply(tools)

            if (answer.isNotBlank()) {
                println("\nАгент> $answer")
            }
        }
    }

    private suspend fun loadAllTools(): List<Tool> {
        val tools = mutableListOf<Tool>()
        var cursor: String? = null

        do {
            val response = mcpClient.listTools(ListToolsRequest(PaginatedRequestParams(cursor = cursor)))
            tools += response.tools
            cursor = response.nextCursor
        } while (cursor != null)

        return tools
    }

    private fun printToolCatalog(tools: List<Tool>) {
        println("\n🤖 Доступные инструменты от MCP сервера:")
        if (tools.isEmpty()) {
            println("- Сервер не вернул ни одного инструмента.")
            return
        }

        tools.forEach { tool ->
            println("- ${tool.name}: ${tool.description ?: "без описания"}")
        }
    }

    private fun buildSystemPrompt(tools: List<Tool>): String =
        buildString {
            appendLine("Ты консольный ИИ-агент, подключенный к MCP серверу.")
            appendLine("Отвечай по-русски, кратко и по делу.")
            appendLine("Если для ответа нужны данные с сервера, используй доступные инструменты.")
            appendLine("Не выдумывай результаты инструментов. Опирайся на их фактический вывод.")
            appendLine("Если инструмент вернул ошибку, честно сообщи об этом пользователю и предложи уточнить запрос.")

            if (!serverInstructions.isNullOrBlank()) {
                appendLine()
                appendLine("Инструкции от MCP сервера:")
                appendLine(serverInstructions.trim())
            }

            if (tools.isNotEmpty()) {
                appendLine()
                appendLine("Список доступных инструментов:")
                tools.forEach { tool ->
                    append("- ")
                    append(tool.name)
                    tool.description?.takeIf { it.isNotBlank() }?.let {
                        append(": ")
                        append(it)
                    }
                    appendLine()
                }
            }
        }.trim()

    private suspend fun resolveAssistantReply(tools: List<Tool>): String {
        repeat(MAX_TOOL_ITERATIONS) {
            val turn = openAiClient.complete(conversation, tools)
            conversation += turn.assistantMessage

            if (turn.toolCalls.isEmpty()) {
                return turn.text.ifBlank { "Не удалось сформировать текстовый ответ." }
            }

            turn.toolCalls.forEach { toolCall ->
                println("\n🔧 Вызов инструмента: ${toolCall.name}")
                val toolResult = executeToolCall(toolCall)
                conversation += toolMessage(toolCall.id, toolResult)
            }
        }

        error("Модель не завершила ответ после $MAX_TOOL_ITERATIONS итераций вызова инструментов.")
    }

    private suspend fun executeToolCall(toolCall: OpenAiToolCall): String =
        runCatching {
            val arguments = parseToolArguments(toolCall.arguments)
            val result = mcpClient.callTool(
                CallToolRequest(
                    CallToolRequestParams(
                        name = toolCall.name,
                        arguments = arguments,
                    ),
                ),
            )
            McpJson.encodeToString(CallToolResult.serializer(), result)
        }.getOrElse { error ->
            McpJson.encodeToString(
                CallToolResult.serializer(),
                CallToolResult.toolError("Ошибка вызова '${toolCall.name}'. Подробности скрыты."),
            )
        }

    private fun parseToolArguments(rawArguments: String): JsonObject {
        if (rawArguments.isBlank()) {
            return JsonObject(emptyMap())
        }

        val parsed = json.parseToJsonElement(rawArguments)
        return parsed as? JsonObject
            ?: error("OpenAI вернул не JSON object для аргументов инструмента '${rawArguments.take(120)}'")
    }

    private fun systemMessage(content: String): JsonObject =
        message(role = "system", content = JsonPrimitive(content))

    private fun userMessage(content: String): JsonObject =
        message(role = "user", content = JsonPrimitive(content))

    private fun toolMessage(toolCallId: String, content: String): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive("tool"))
            put("tool_call_id", JsonPrimitive(toolCallId))
            put("content", JsonPrimitive(content))
        }

    private fun message(role: String, content: kotlinx.serialization.json.JsonElement): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive(role))
            put("content", content)
        }

    companion object {
        private const val MAX_TOOL_ITERATIONS = 8
    }
}
