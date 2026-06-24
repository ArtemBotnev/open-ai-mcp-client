package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class WeatherDevice(
    val id: Int,
    val type: String?,
    val name: String?,
    val location: String?,
)

data class WeatherMeasure(
    val name: String?,
    val value: Double,
    val unit: String?,
    val sensorName: String?,
    val sensorPlace: String?,
    val sensorError: Boolean,
)

data class WeatherMeasurement(
    val measurementTimestamp: String?,
    val timeZoneHours: Int?,
    val device: WeatherDevice?,
    val temperature: WeatherMeasure?,
    val humidity: WeatherMeasure?,
    val pressure: WeatherMeasure?,
    val measures: List<WeatherMeasure>,
)

class WeatherStationToolClient(
    private val mcpClient: Client,
) {
    suspend fun loadAvailableTools(): List<Tool> =
        mcpClient.loadAllTools()

    fun ensureRequiredToolsAvailable(tools: List<Tool>) {
        val availableNames = tools.map(Tool::name).toSet()
        val missing = REQUIRED_TOOL_NAMES.filterNot(availableNames::contains)
        if (missing.isNotEmpty()) {
            error("На MCP сервере не хватает инструментов: ${missing.joinToString(", ")}")
        }
    }

    suspend fun resolveDevices(preferredDeviceId: Int?): List<WeatherDevice> {
        val devices = listDevices()
        if (devices.isEmpty()) {
            error("MCP сервер не вернул ни одного погодного устройства.")
        }

        return preferredDeviceId
            ?.let { deviceId ->
                listOf(
                    devices.firstOrNull { it.id == deviceId }
                        ?: error("Устройство с id=$deviceId не найдено. Доступны: ${devices.joinToString { it.id.toString() }}"),
                )
            }
            ?: devices
    }

    suspend fun getLatestMeasurement(deviceId: Int): WeatherMeasurement {
        val result = callTool(
            name = GET_LAST_MEASUREMENT_TOOL,
            arguments = buildJsonObject {
                put("deviceId", JsonPrimitive(deviceId))
                put("includeAdditional", JsonPrimitive(true))
            },
        )

        val payload = result.structuredResultObject()
        val measures = payload["measures"]?.jsonArray
            ?.map { it.jsonObject.toWeatherMeasure() }
            .orEmpty()

        return WeatherMeasurement(
            measurementTimestamp = payload["timestamp"]?.jsonPrimitive?.contentOrNull,
            timeZoneHours = payload["timeZoneHours"]?.jsonPrimitive?.intOrNull,
            device = payload["device"]?.jsonObject?.toWeatherDevice(),
            temperature = measures.findMatching(TEMPERATURE_KEYWORDS),
            humidity = measures.findMatching(HUMIDITY_KEYWORDS),
            pressure = measures.findMatching(PRESSURE_KEYWORDS),
            measures = measures,
        )
    }

    private suspend fun listDevices(): List<WeatherDevice> {
        val result = callTool(
            name = LIST_DEVICES_TOOL,
            arguments = JsonObject(emptyMap()),
        )

        return result.structuredResultArray()
            .map { it.jsonObject.toWeatherDevice() }
    }

    private suspend fun callTool(
        name: String,
        arguments: JsonObject,
    ): CallToolResult {
        val result = mcpClient.callTool(
            CallToolRequest(
                CallToolRequestParams(
                    name = name,
                    arguments = arguments,
                ),
            ),
        )

        if (result.isError == true) {
            error("Инструмент '$name' завершился ошибкой: ${result.describeTextContent()}")
        }

        return result
    }

    private fun CallToolResult.structuredResultArray() =
        structuredResult("ожидался массив результатов").jsonArray

    private fun CallToolResult.structuredResultObject() =
        structuredResult("ожидался объект результата").jsonObject

    private fun CallToolResult.structuredResult(context: String) =
        structuredContent?.get("result")
            ?: error("Инструмент не вернул structuredContent.result, $context.")

    private fun CallToolResult.describeTextContent(): String =
        content
            .filterIsInstance<TextContent>()
            .joinToString("\n") { it.text }
            .ifBlank { "подробности скрыты" }

    private fun JsonObject.toWeatherDevice(): WeatherDevice =
        WeatherDevice(
            id = this["id"]?.jsonPrimitive?.intOrNull
                ?: error("id отсутствует в ответе MCP."),
            type = this["type"]?.jsonPrimitive?.contentOrNull,
            name = this["name"]?.jsonPrimitive?.contentOrNull,
            location = this["location"]?.jsonPrimitive?.contentOrNull,
        )

    private fun JsonObject.toWeatherMeasure(): WeatherMeasure =
        WeatherMeasure(
            name = this["measureName"]?.jsonPrimitive?.contentOrNull,
            value = this["measureValue"]?.jsonPrimitive?.doubleOrNull
                ?: error("measureValue отсутствует в ответе MCP."),
            unit = this["measureUnit"]?.jsonPrimitive?.contentOrNull,
            sensorName = this["sensorName"]?.jsonPrimitive?.contentOrNull,
            sensorPlace = this["sensorPlace"]?.jsonPrimitive?.contentOrNull,
            sensorError = this["sensorError"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
        )

    private fun List<WeatherMeasure>.findMatching(keywords: List<String>): WeatherMeasure? =
        firstOrNull { measure ->
            val haystack = listOfNotNull(
                measure.name,
                measure.sensorName,
                measure.sensorPlace,
            ).joinToString(" ").lowercase()

            keywords.any(haystack::contains)
        }

    private companion object {
        private const val LIST_DEVICES_TOOL = "list_devices"
        private const val GET_LAST_MEASUREMENT_TOOL = "get_last_measurement"

        private val REQUIRED_TOOL_NAMES = listOf(
            LIST_DEVICES_TOOL,
            GET_LAST_MEASUREMENT_TOOL,
        )

        private val TEMPERATURE_KEYWORDS = listOf(
            "temperature",
            "temp",
            "temperat",
            "температ",
        )

        private val HUMIDITY_KEYWORDS = listOf(
            "humidity",
            "humid",
            "влаж",
        )

        private val PRESSURE_KEYWORDS = listOf(
            "pressure",
            "press",
            "давлен",
        )
    }
}
