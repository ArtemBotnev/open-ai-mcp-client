package org.example

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

data class WeatherSnapshot(
    val timestamp: String,
    val rawData: JsonObject,
    val source: String,
    val status: String,
)

data class SummaryWindow(
    val startTimestamp: String,
    val endTimestamp: String,
    val snapshots: List<String>,
    val summaryText: String,
    val status: String,
)

data class WeatherHistory(
    val snapshots: List<WeatherSnapshot>,
    val summaries: List<SummaryWindow>,
)

class WeatherHistoryStore(
    private val filePath: Path,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun load(): WeatherHistory =
        readHistory()

    fun upsertSnapshot(snapshot: WeatherSnapshot): WeatherHistory {
        val history = readHistory()
        val updatedSnapshots = history.snapshots
            .filterNot { it.identityKey() == snapshot.identityKey() }
            .plus(snapshot)
            .sortedWith(compareBy<WeatherSnapshot>({ it.timestamp }, { it.source }))

        val updatedHistory = history.copy(snapshots = updatedSnapshots)
        writeHistory(updatedHistory)
        return updatedHistory
    }

    fun upsertSummary(summary: SummaryWindow): WeatherHistory {
        val history = readHistory()
        val updatedSummaries = history.summaries
            .filterNot { it.startTimestamp == summary.startTimestamp && it.endTimestamp == summary.endTimestamp }
            .plus(summary)
            .sortedBy(SummaryWindow::endTimestamp)

        val updatedHistory = history.copy(summaries = updatedSummaries)
        writeHistory(updatedHistory)
        return updatedHistory
    }

    private fun readHistory(): WeatherHistory {
        if (!Files.exists(filePath)) {
            return WeatherHistory(
                snapshots = emptyList(),
                summaries = emptyList(),
            )
        }

        val content = Files.readString(filePath)
        if (content.isBlank()) {
            return WeatherHistory(
                snapshots = emptyList(),
                summaries = emptyList(),
            )
        }

        val root = json.parseToJsonElement(content).jsonObject
        return WeatherHistory(
            snapshots = root["snapshots"]?.jsonArray
                ?.map { it.jsonObject.toWeatherSnapshot() }
                .orEmpty(),
            summaries = root["summaries"]?.jsonArray
                ?.map { it.jsonObject.toSummaryWindow() }
                .orEmpty(),
        )
    }

    private fun writeHistory(history: WeatherHistory) {
        val parent = filePath.parent ?: error("Для ${filePath.toAbsolutePath()} нужен parent directory.")
        Files.createDirectories(parent)

        val tempFile = Files.createTempFile(parent, "weather-history-", ".json")
        Files.writeString(tempFile, history.toJson().toString())

        runCatching {
            Files.move(
                tempFile,
                filePath,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.getOrElse {
            Files.move(
                tempFile,
                filePath,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun WeatherHistory.toJson(): JsonObject =
        buildJsonObject {
            put(
                "snapshots",
                buildJsonArray {
                    snapshots.forEach { add(it.toJson()) }
                },
            )
            put(
                "summaries",
                buildJsonArray {
                    summaries.forEach { add(it.toJson()) }
                },
            )
        }

    private fun WeatherSnapshot.toJson(): JsonObject =
        buildJsonObject {
            put("timestamp", JsonPrimitive(timestamp))
            put("rawData", rawData)
            put("source", JsonPrimitive(source))
            put("status", JsonPrimitive(status))
        }

    private fun SummaryWindow.toJson(): JsonObject =
        buildJsonObject {
            put("startTimestamp", JsonPrimitive(startTimestamp))
            put("endTimestamp", JsonPrimitive(endTimestamp))
            put(
                "snapshots",
                JsonArray(snapshots.map(::JsonPrimitive)),
            )
            put("summaryText", JsonPrimitive(summaryText))
            put("status", JsonPrimitive(status))
        }

    private fun JsonObject.toWeatherSnapshot(): WeatherSnapshot =
        WeatherSnapshot(
            timestamp = getValue("timestamp").jsonPrimitive.content,
            rawData = this["rawData"]?.jsonObject ?: JsonObject(emptyMap()),
            source = getValue("source").jsonPrimitive.content,
            status = getValue("status").jsonPrimitive.content,
        )

    private fun JsonObject.toSummaryWindow(): SummaryWindow =
        SummaryWindow(
            startTimestamp = getValue("startTimestamp").jsonPrimitive.content,
            endTimestamp = getValue("endTimestamp").jsonPrimitive.content,
            snapshots = this["snapshots"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty(),
            summaryText = getValue("summaryText").jsonPrimitive.content,
            status = this["status"]?.jsonPrimitive?.contentOrNull ?: "success",
        )
}

private fun WeatherSnapshot.identityKey(): String =
    "$timestamp|$source"
