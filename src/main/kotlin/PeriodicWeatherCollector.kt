package org.example

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class PeriodicWeatherCollector(
    private val openAiClient: OpenAiChatClient,
    private val weatherToolClient: WeatherStationToolClient,
    private val historyStore: WeatherHistoryStore,
    private val configuredDeviceId: Int?,
) {
    private val zoneId = ZoneId.systemDefault()
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zoneId)

    suspend fun run() {
        val tools = weatherToolClient.loadAvailableTools()
        printToolCatalog(tools)
        weatherToolClient.ensureRequiredToolsAvailable(tools)

        val devices = weatherToolClient.resolveDevices(configuredDeviceId)
        println()
        if (configuredDeviceId != null) {
            val device = devices.single()
            println("🌦️ Сборщик запущен для устройства #${device.id}: ${device.displayName()}")
        } else {
            println("🌦️ Сборщик запущен для всех устройств: ${devices.size} шт.")
            devices.forEach { device ->
                println("- #${device.id}: ${device.displayName()}")
            }
        }

        var nextTick = nextTick(Instant.now())
        println("🕒 Следующий сбор: ${formatTime(nextTick)}")

        while (currentCoroutineContext().isActive) {
            delayUntil(nextTick)

            val tickDevices = weatherToolClient.resolveDevices(configuredDeviceId)
            var history = historyStore.load()

            val outcomes = tickDevices.map { device ->
                collectSnapshot(device, nextTick)
            }

            outcomes.forEach { outcome ->
                history = historyStore.upsertSnapshot(outcome.snapshot)
                printSnapshot(outcome, nextTick)
            }

            if (isSummaryBoundary(nextTick)) {
                buildAndPrintSummary(history, nextTick)
            }

            nextTick = nextTick.plus(1, ChronoUnit.MINUTES)
            while (nextTick.isBefore(Instant.now())) {
                nextTick = nextTick.plus(1, ChronoUnit.MINUTES)
            }
        }
    }

    private suspend fun collectSnapshot(
        device: WeatherDevice,
        tickTime: Instant,
    ): CollectionOutcome =
        runCatching {
            val measurement = weatherToolClient.getLatestMeasurement(device.id)
            CollectionOutcome(
                device = device,
                snapshot = WeatherSnapshot(
                    timestamp = tickTime.truncatedTo(ChronoUnit.MINUTES).toString(),
                    rawData = measurement.toJson(),
                    source = buildSnapshotSource(device.id),
                    status = SNAPSHOT_STATUS_SUCCESS,
                ),
                measurement = measurement,
            )
        }.getOrElse { error ->
            CollectionOutcome(
                device = device,
                snapshot = WeatherSnapshot(
                    timestamp = tickTime.truncatedTo(ChronoUnit.MINUTES).toString(),
                    rawData = buildJsonObject {
                        put("error", JsonPrimitive(userSafeErrorMessage(error)))
                        put("deviceId", JsonPrimitive(device.id))
                        put("device", device.toJson())
                    },
                    source = buildSnapshotSource(device.id),
                    status = SNAPSHOT_STATUS_FAILED,
                ),
                measurement = null,
                errorMessage = userSafeErrorMessage(error),
            )
        }

    private suspend fun buildAndPrintSummary(
        history: WeatherHistory,
        endTick: Instant,
    ) {
        val summaryStart = endTick.minus(4, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MINUTES)
        val summaryEnd = endTick.truncatedTo(ChronoUnit.MINUTES)
        val windowSnapshots = history.snapshots.filter { snapshot ->
            val timestamp = Instant.parse(snapshot.timestamp)
            !timestamp.isBefore(summaryStart) && !timestamp.isAfter(summaryEnd)
        }

        if (windowSnapshots.isEmpty()) {
            println("📝 Summary пропущен: за окно ${formatTime(summaryStart)} - ${formatTime(summaryEnd)} нет данных.")
            return
        }

        runCatching {
            val summaryText = requestSummary(windowSnapshots, summaryStart, summaryEnd)
            if (summaryText.isBlank()) {
                error("OpenAI вернул пустой summary.")
            }

            historyStore.upsertSummary(
                SummaryWindow(
                    startTimestamp = summaryStart.toString(),
                    endTimestamp = summaryEnd.toString(),
                    snapshots = windowSnapshots.map { "${it.timestamp}|${it.source}" },
                    summaryText = summaryText,
                    status = SUMMARY_STATUS_SUCCESS,
                ),
            )

            println()
            println("📝 Summary ${formatTime(summaryStart)} - ${formatTime(summaryEnd)}")
            println(summaryText)
        }.onFailure { error ->
            println("⚠️ Не удалось сформировать summary: ${userSafeErrorMessage(error)}")
        }
    }

    private suspend fun requestSummary(
        snapshots: List<WeatherSnapshot>,
        start: Instant,
        end: Instant,
    ): String {
        val payload = buildJsonArray {
            snapshots.forEach { snapshot ->
                add(
                    buildJsonObject {
                        put("timestamp", JsonPrimitive(snapshot.timestamp))
                        put("status", JsonPrimitive(snapshot.status))
                        put("source", JsonPrimitive(snapshot.source))
                        put("device", snapshot.rawData["device"] ?: JsonNull)
                        put("temperature", snapshot.rawData["temperature"] ?: JsonNull)
                        put("humidity", snapshot.rawData["humidity"] ?: JsonNull)
                        put("pressure", snapshot.rawData["pressure"] ?: JsonNull)
                        put("measurementTimestamp", snapshot.rawData["measurementTimestamp"] ?: JsonNull)
                        snapshot.rawData["error"]?.let { put("error", it) }
                    },
                )
            }
        }

        val messages = listOf(
            systemMessage(
                """
                Ты формируешь краткую сводку по погодным измерениям.
                Отвечай по-русски.
                Верни только человекочитаемый текст списком.
                Верни 4-6 коротких пунктов, без вступления и без выдуманных данных.
                Включи:
                - фактическую сводку по температуре, влажности, давлению и изменениям за период;
                - оценку, насколько такая погода комфортна для человека;
                - практичную рекомендацию, как лучше одеваться в такую погоду.
                Если устройств несколько, явно называй устройство в пунктах, где это важно.
                Если были ошибки сбора, укажи это отдельным пунктом.
                Рекомендации по одежде должны быть бытовыми и краткими: например, футболка, кофта, ветровка, зонт.
                """.trimIndent(),
            ),
            userMessage(
                buildString {
                    appendLine("Сделай summary за период ${formatTime(start)} - ${formatTime(end)}.")
                    appendLine("Оцени температуру, влажность, давление и заметные изменения.")
                    appendLine("Отдельно напиши, насколько погода комфортна и как стоит одеваться.")
                    appendLine("Данные:")
                    append(payload.toString())
                },
            ),
        )

        return openAiClient.completeText(messages)
    }

    private fun printToolCatalog(tools: List<io.modelcontextprotocol.kotlin.sdk.types.Tool>) {
        println("\n🤖 Доступные инструменты от MCP сервера:")
        if (tools.isEmpty()) {
            println("- Сервер не вернул ни одного инструмента.")
            return
        }

        tools.forEach { tool ->
            println("- ${tool.name}: ${tool.description ?: "без описания"}")
        }
    }

    private fun printSnapshot(outcome: CollectionOutcome, tickTime: Instant) {
        println()
        println("⏱️ Снимок ${formatTime(tickTime)}")
        println("- Устройство: #${outcome.device.id} ${outcome.device.displayName()}")
        println("- Статус: ${outcome.snapshot.status}")

        outcome.measurement?.let { measurement ->
            println("- Температура: ${measurement.temperature?.formatForConsole() ?: "н/д"}")
            println("- Влажность: ${measurement.humidity?.formatForConsole() ?: "н/д"}")
            println("- Давление: ${measurement.pressure?.formatForConsole() ?: "н/д"}")
            println("- Источник: ${outcome.snapshot.source}")
            return
        }

        println("- Ошибка: ${outcome.errorMessage ?: "подробности скрыты"}")
    }

    private fun nextTick(now: Instant): Instant {
        val truncated = now.truncatedTo(ChronoUnit.MINUTES)
        return if (now == truncated) truncated else truncated.plus(1, ChronoUnit.MINUTES)
    }

    private suspend fun delayUntil(target: Instant) {
        val delayMillis = (target.toEpochMilli() - Instant.now().toEpochMilli()).coerceAtLeast(0)
        if (delayMillis > 0) {
            delay(delayMillis)
        }
    }

    private fun isSummaryBoundary(tickTime: Instant): Boolean =
        tickTime.atZone(zoneId).minute % 5 == 0

    private fun formatTime(instant: Instant): String =
        timeFormatter.format(instant)

    private fun systemMessage(content: String): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive("system"))
            put("content", JsonPrimitive(content))
        }

    private fun userMessage(content: String): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive("user"))
            put("content", JsonPrimitive(content))
        }

    private data class CollectionOutcome(
        val device: WeatherDevice,
        val snapshot: WeatherSnapshot,
        val measurement: WeatherMeasurement?,
        val errorMessage: String? = null,
    )

    private companion object {
        private const val SNAPSHOT_STATUS_SUCCESS = "success"
        private const val SNAPSHOT_STATUS_FAILED = "failed"
        private const val SUMMARY_STATUS_SUCCESS = "success"

        private fun buildSnapshotSource(deviceId: Int): String =
            "mcp:get_last_measurement:device:$deviceId"
    }
}

private fun WeatherMeasurement.toJson(): JsonObject =
    buildJsonObject {
        measurementTimestamp?.let { put("measurementTimestamp", JsonPrimitive(it)) }
        timeZoneHours?.let { put("timeZoneHours", JsonPrimitive(it)) }
        device?.let { put("device", it.toJson()) }
        put("temperature", temperature?.toJson() ?: JsonNull)
        put("humidity", humidity?.toJson() ?: JsonNull)
        put("pressure", pressure?.toJson() ?: JsonNull)
        put(
            "measures",
            JsonArray(measures.map(WeatherMeasure::toJson)),
        )
    }

private fun WeatherDevice.toJson(): JsonObject =
    buildJsonObject {
        put("id", JsonPrimitive(id))
        name?.let { put("name", JsonPrimitive(it)) }
        type?.let { put("type", JsonPrimitive(it)) }
        location?.let { put("location", JsonPrimitive(it)) }
    }

private fun WeatherMeasure.toJson(): JsonObject =
    buildJsonObject {
        name?.let { put("name", JsonPrimitive(it)) }
        put("value", JsonPrimitive(value))
        unit?.let { put("unit", JsonPrimitive(it)) }
        sensorName?.let { put("sensorName", JsonPrimitive(it)) }
        sensorPlace?.let { put("sensorPlace", JsonPrimitive(it)) }
        put("sensorError", JsonPrimitive(sensorError))
    }

private fun WeatherMeasure.formatForConsole(): String =
    buildString {
        append(value)
        unit?.takeIf { it.isNotBlank() }?.let {
            append(' ')
            append(it)
        }
        sensorPlace?.takeIf { it.isNotBlank() }?.let {
            append(" (")
            append(it)
            append(')')
        }
    }

private fun WeatherDevice.displayName(): String =
    listOfNotNull(name, location, type)
        .filter(String::isNotBlank)
        .distinct()
        .joinToString(" / ")
        .ifBlank { "device-$id" }
