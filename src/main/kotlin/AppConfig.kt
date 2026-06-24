package org.example

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

//private const val DEFAULT_OPENAI_MODEL = "gpt-5.5"
private const val DEFAULT_OPENAI_MODEL = "gpt-4o"
private const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"

data class AppConfig(
    val remoteBaseUrl: String,
    val openAiApiKey: String,
    val openAiBaseUrl: String,
    val openAiModel: String,
    val weatherDeviceId: Int?,
)

fun loadAppConfig(projectDir: Path): AppConfig {
    val properties = loadLocalProperties(projectDir.resolve("local.properties"))

    return AppConfig(
        remoteBaseUrl = resolveRemoteBaseUrl(properties),
        openAiApiKey = resolveOpenAiApiKey(properties),
        openAiBaseUrl = resolveOpenAiBaseUrl(properties),
        openAiModel = resolveOpenAiModel(properties),
        weatherDeviceId = resolveWeatherDeviceId(properties),
    )
}

private fun loadLocalProperties(path: Path): Properties {
    val properties = Properties()

    if (!Files.exists(path)) {
        return properties
    }

    path.toFile().inputStream().use(properties::load)
    return properties
}

private fun resolveRemoteBaseUrl(properties: Properties): String =
    System.getenv("MCP_SERVER_BASE_URL")
        ?.takeIf { it.isNotBlank() }
        ?: properties.findFirstNonBlank("mcp.server.baseUrl", "weather.mcp.server.baseUrl")
        ?: error(
            "Не найден URL удаленного MCP сервера. " +
                "Укажите MCP_SERVER_BASE_URL, mcp.server.baseUrl или weather.mcp.server.baseUrl.",
        )

private fun resolveOpenAiApiKey(properties: Properties): String =
    System.getenv("OPENAI_API_KEY")
        ?.takeIf { it.isNotBlank() }
        ?: properties.findFirstNonBlank("openai.api.key", "openai.apiKey")
        ?: error(
            "Не найден API key OpenAI. " +
                "Укажите OPENAI_API_KEY или openai.api.key в local.properties.",
        )

private fun resolveOpenAiBaseUrl(properties: Properties): String =
    System.getenv("OPENAI_BASE_URL")
        ?.takeIf { it.isNotBlank() }
        ?: properties.findFirstNonBlank("openai.baseUrl")
        ?: DEFAULT_OPENAI_BASE_URL

private fun resolveOpenAiModel(properties: Properties): String =
    System.getenv("OPENAI_MODEL")
        ?.takeIf { it.isNotBlank() }
        ?: properties.findFirstNonBlank("openai.model")
        ?: DEFAULT_OPENAI_MODEL

private fun resolveWeatherDeviceId(properties: Properties): Int? =
    resolveOptionalInt(
        rawValue = System.getenv("WEATHER_DEVICE_ID")
            ?.takeIf { it.isNotBlank() }
            ?: properties.findFirstNonBlank("weather.deviceId"),
        keyName = "WEATHER_DEVICE_ID/weather.deviceId",
    )

private fun Properties.findFirstNonBlank(vararg keys: String): String? =
    keys.asSequence()
        .mapNotNull(::getProperty)
        .map(String::trim)
        .firstOrNull(String::isNotBlank)

private fun resolveOptionalInt(rawValue: String?, keyName: String): Int? {
    val normalized = rawValue?.trim()?.takeIf(String::isNotBlank) ?: return null
    return normalized.toIntOrNull()
        ?: error("Значение $keyName должно быть целым числом.")
}
