package org.example

import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class OpenAiToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

data class OpenAiTurn(
    val assistantMessage: JsonObject,
    val text: String,
    val toolCalls: List<OpenAiToolCall>,
)

class OpenAiChatClient(
    private val httpClient: HttpClient,
    private val apiKey: String,
    private val baseUrl: String,
    private val model: String,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun complete(
        messages: List<JsonObject>,
        tools: List<Tool>,
    ): OpenAiTurn {
        val responseText = httpClient.post("${baseUrl.removeSuffix("/")}/chat/completions") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            setBody(
                buildRequestPayload(messages, tools).toString(),
            )
        }.let { response ->
            val body = response.bodyAsText()
            if (!response.status.isSuccess()) {
                error(extractOpenAiErrorMessage(response.status.value, body))
            }
            body
        }

        return parseCompletionResponse(responseText)
    }

    private fun buildRequestPayload(
        messages: List<JsonObject>,
        tools: List<Tool>,
    ): JsonObject =
        buildJsonObject {
            put("model", JsonPrimitive(model))
            put("messages", JsonArray(messages))
            if (tools.isNotEmpty()) {
                put("tool_choice", JsonPrimitive("auto"))
                put(
                    "tools",
                    buildJsonArray {
                        tools.forEach { add(it.toOpenAiToolDefinition()) }
                    },
                )
            }
        }

    private fun parseCompletionResponse(rawResponse: String): OpenAiTurn {
        val root = json.parseToJsonElement(rawResponse).jsonObject
        val choices = root["choices"]?.jsonArray.orEmpty()
        val message = choices.firstOrNull()
            ?.jsonObject
            ?.get("message")
            ?.jsonObject
            ?: error("OpenAI не вернул message в choices[0].")

        return OpenAiTurn(
            assistantMessage = message.toConversationMessage(),
            text = message.extractTextContent(),
            toolCalls = message.extractToolCalls(),
        )
    }

    private fun Tool.toOpenAiToolDefinition(): JsonObject =
        buildJsonObject {
            put("type", JsonPrimitive("function"))
            put(
                "function",
                buildJsonObject {
                    put("name", JsonPrimitive(name))
                    description?.takeIf { it.isNotBlank() }?.let {
                        put("description", JsonPrimitive(it))
                    }
                    put("parameters", McpJson.encodeToJsonElement(ToolSchema.serializer(), inputSchema))
                },
            )
        }

    private fun JsonObject.toConversationMessage(): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive("assistant"))
            put("content", this@toConversationMessage["content"] ?: JsonNull)
            this@toConversationMessage["tool_calls"]?.let { put("tool_calls", it) }
        }

    private fun JsonObject.extractTextContent(): String {
        val content = this["content"] ?: return ""

        return when (content) {
            JsonNull -> ""
            is JsonPrimitive -> content.content
            is JsonArray -> content.mapNotNull(::extractTextPart).joinToString("\n").trim()
            else -> content.toString()
        }
    }

    private fun extractTextPart(element: JsonElement): String? {
        val jsonObject = element as? JsonObject ?: return null
        val type = jsonObject["type"]?.jsonPrimitive?.contentOrNull

        return when (type) {
            "text" -> jsonObject["text"]?.jsonPrimitive?.contentOrNull
            "output_text" -> jsonObject["text"]?.jsonPrimitive?.contentOrNull
            else -> null
        }
    }

    private fun JsonObject.extractToolCalls(): List<OpenAiToolCall> =
        this["tool_calls"]?.jsonArray
            ?.map { item ->
                val toolCall = item.jsonObject
                val function = toolCall["function"]?.jsonObject
                    ?: error("tool_call.function отсутствует в ответе OpenAI.")

                OpenAiToolCall(
                    id = toolCall["id"]?.jsonPrimitive?.content
                        ?: error("tool_call.id отсутствует в ответе OpenAI."),
                    name = function["name"]?.jsonPrimitive?.content
                        ?: error("tool_call.function.name отсутствует в ответе OpenAI."),
                    arguments = function["arguments"]?.jsonPrimitive?.content.orEmpty(),
                )
            }
            .orEmpty()

    private fun extractOpenAiErrorMessage(
        statusCode: Int,
        responseBody: String,
    ): String {
        val apiMessage = runCatching {
            json.parseToJsonElement(responseBody)
                .jsonObject["error"]
                ?.jsonObject
                ?.get("message")
                ?.jsonPrimitive
                ?.contentOrNull
        }.getOrNull()

        val safeDetails = apiMessage
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: responseBody
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(240)
                .ifBlank { "подробности скрыты" }

        return "OpenAI API вернул статус $statusCode: $safeDetails"
    }
}
