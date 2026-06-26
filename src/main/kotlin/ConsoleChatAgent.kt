package org.example

import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private data class PendingChoice(
    val prompt: String,
    val optionsByNumber: Map<String, String>,
)

class ConsoleChatAgent(
    private val mcpGateway: MultiServerMcpGateway,
    private val openAiClient: OpenAiChatClient,
    private val serverInstructions: String?,
    private val pipelineEnabled: Boolean,
    private val maxToolIterations: Int,
    private val defaultTimeZone: java.time.ZoneId,
) {
    private val conversation = mutableListOf<JsonObject>()
    private var pendingChoice: PendingChoice? = null
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun run() {
        val tools = mcpGateway.loadTools()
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

            val normalizedInput = normalizeUserInput(userInput)
            conversation += userMessage(normalizedInput)
            val answer = runCatching { resolveAssistantReply(tools) }
                .onFailure { error ->
                    println("\n❌ Ошибка в ходе диалога: ${userSafeErrorMessage(error)}")
                }
                .getOrNull()
                ?: continue

            if (answer.isNotBlank()) {
                pendingChoice = extractPendingChoice(answer)
                println("\nАгент> $answer")
            } else {
                pendingChoice = null
            }
        }
    }

    private fun printToolCatalog(tools: List<Tool>) {
        println("\n🤖 Доступные инструменты от MCP серверов:")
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
            appendLine("Ты консольный ИИ-агент, подключенный к нескольким MCP серверам.")
            appendLine("Отвечай по-русски, кратко и по делу.")
            appendLine("Если для ответа нужны данные с сервера, используй доступные инструменты.")
            appendLine("Не выдумывай результаты инструментов. Опирайся на их фактический вывод.")
            appendLine("Если инструмент вернул ошибку, честно сообщи об этом пользователю и предложи уточнить запрос.")
            appendLine("Имя каждого инструмента содержит префикс сервера в начале имени, обычно в формате <serverId>__<toolName>.")
            appendLine("Имена инструментов уже нормализованы для OpenAI API. Выбирай инструмент по этому префиксу и описанию.")
            appendLine("Если аргумент инструмента ожидает дату или время, ты сам обязан преобразовать естественное выражение пользователя в ISO 8601 с offset до вызова инструмента.")
            appendLine("Не передавай в tool arguments фразы вроде 'сегодня', 'завтра', 'в 16:30', 'московское время'. Передавай уже нормализованное значение.")
            appendLine("Для одиночного момента времени используй формат вроде 2026-06-25T15:30:00+03:00.")
            appendLine("Для интервала времени, если это подходит схеме инструмента, нормализуй обе границы интервала.")
            if (pipelineEnabled) {
                appendLine("Если запрос включает несколько действий, выполняй их как пошаговый пайплайн.")
                appendLine("Для зависимых шагов выбирай только следующий обязательный инструмент.")
                appendLine("Не вызывай следующий инструмент, пока не получил фактический результат предыдущего шага.")
                appendLine("Используй вывод предыдущих инструментов как вход для следующих.")
                appendLine("Если для следующего шага не хватает данных, задай уточняющий вопрос.")
            }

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
        repeat(maxToolIterations) {
            val turn = openAiClient.complete(buildModelMessages(), tools)

            if (turn.toolCalls.isEmpty()) {
                conversation += turn.assistantMessage
                return turn.text.ifBlank { "Не удалось сформировать текстовый ответ." }
            }

            if (pipelineEnabled && turn.toolCalls.size > 1) {
                println("\n⚠️ Модель попыталась вызвать несколько инструментов сразу. Запрашиваю только следующий шаг пайплайна.")
                conversation += systemMessage(singleToolPerTurnInstruction())
                return@repeat
            }

            conversation += turn.assistantMessage
            turn.toolCalls.forEach { toolCall ->
                println("\n🔧 Вызов инструмента: ${toolCall.name}")
                val toolResult = executeToolCall(toolCall)
                conversation += toolMessage(toolCall.id, toolResult)
            }
        }

        error("Модель не завершила ответ после $maxToolIterations итераций вызова инструментов.")
    }

    private suspend fun executeToolCall(toolCall: OpenAiToolCall): String =
        runCatching {
            val arguments = parseToolArguments(toolCall.arguments)
            val result = mcpGateway.callTool(toolCall.name, arguments)
            McpJson.encodeToString(CallToolResult.serializer(), result)
        }.getOrElse { error ->
            McpJson.encodeToString(
                CallToolResult.serializer(),
                CallToolResult(
                    content = listOf(
                        TextContent(
                            "Ошибка вызова '${toolCall.name}': ${userSafeErrorMessage(error)}",
                        ),
                    ),
                    isError = true,
                ),
            )
        }

    private fun normalizeUserInput(userInput: String): String {
        val choice = pendingChoice ?: return userInput
        val normalized = userInput.trim()
        val selectedCode = when {
            normalized in choice.optionsByNumber -> choice.optionsByNumber.getValue(normalized)
            else -> extractCodeFromInput(normalized)
                ?.takeIf { code -> choice.optionsByNumber.values.any { it.equals(code, ignoreCase = true) } }
        } ?: return userInput

        pendingChoice = null
        val selectedNumber = choice.optionsByNumber.entries
            .firstOrNull { (_, code) -> code.equals(selectedCode, ignoreCase = true) }
            ?.key
            .orEmpty()

        return buildString {
            append("Выбираю вариант ")
            append(selectedNumber.ifBlank { "с кодом" })
            append(", код станции ")
            append(selectedCode)
            append(". ")
            append(choice.prompt)
        }.trim()
    }

    private fun extractPendingChoice(answer: String): PendingChoice? {
        val optionRegex = Regex("""(?m)^\s*(\d+)\.\s+.*?\bкод(?:\s+\S+)?\s*:\s*([A-Za-z0-9_-]+)\s*$""")
        val options = optionRegex.findAll(answer)
            .associate { match ->
                match.groupValues[1] to match.groupValues[2]
            }

        if (options.size < 2) {
            return null
        }

        val prompt = answer.lineSequence()
            .lastOrNull { line ->
                val trimmed = line.trim()
                trimmed.endsWith("?") || "код" in trimmed.lowercase()
            }
            ?.trim()
            ?: "Какой код подходит для запроса?"

        return PendingChoice(
            prompt = prompt,
            optionsByNumber = options,
        )
    }

    private fun extractCodeFromInput(input: String): String? =
        Regex("""([A-Za-z]\w+)""").find(input)?.value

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

    private fun message(role: String, content: JsonElement): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive(role))
            put("content", content)
        }

    private fun singleToolPerTurnInstruction(): String =
        buildString {
            appendLine("Системное ограничение агента: не более одного tool call за одну итерацию.")
            appendLine("Выбери только следующий обязательный шаг пайплайна.")
            appendLine("После результата этого шага либо вызови следующий инструмент, либо дай финальный ответ.")
        }.trim()

    private fun buildModelMessages(): List<JsonObject> =
        conversation + runtimeDateContextMessage()

    private fun runtimeDateContextMessage(): JsonObject {
        val now = ZonedDateTime.now(defaultTimeZone)
        val currentDate = now.toLocalDate().toString()
        val currentDateTime = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))

        return systemMessage(
            buildString {
                appendLine("Текущее время для нормализации относительных дат:")
                appendLine("- timezone: ${defaultTimeZone.id}")
                appendLine("- current_date: $currentDate")
                appendLine("- current_datetime: $currentDateTime")
                appendLine("Если пользователь говорит 'сегодня', 'завтра', 'вчера', 'в 16:30', 'с 16:30 по 17:00', 'московское время' и подобные выражения, сначала сам преобразуй их в точные даты/время относительно этого контекста, затем формируй tool arguments.")
            },
        )
    }
}
