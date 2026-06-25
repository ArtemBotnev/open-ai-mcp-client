package org.example

import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.util.Properties

//private const val DEFAULT_OPENAI_MODEL = "gpt-5.5"
private const val DEFAULT_OPENAI_MODEL = "gpt-4o"
private const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"

data class AppConfig(
    val remoteBaseUrl: String,
    val openAiApiKey: String,
    val openAiBaseUrl: String,
    val openAiModel: String,
    val pipelineEnabled: Boolean,
    val pipelineMaxIterations: Int,
    val defaultTimeZone: ZoneId,
)

fun loadAppConfig(projectDir: Path): AppConfig {
    val properties = loadLocalProperties(resolveLocalPropertiesPath(projectDir))

    return AppConfig(
        remoteBaseUrl = resolveRemoteBaseUrl(properties),
        openAiApiKey = resolveOpenAiApiKey(properties),
        openAiBaseUrl = resolveOpenAiBaseUrl(properties),
        openAiModel = resolveOpenAiModel(properties),
        pipelineEnabled = resolvePipelineEnabled(properties),
        pipelineMaxIterations = resolvePipelineMaxIterations(properties),
        defaultTimeZone = resolveDefaultTimeZone(properties),
    )
}

private fun loadLocalProperties(path: Path?): Properties {
    val properties = Properties()

    if (path == null || !Files.exists(path)) {
        return properties
    }

    path.toFile().inputStream().use(properties::load)
    return properties
}

private fun resolveLocalPropertiesPath(projectDir: Path): Path? =
    sequenceOf(
        System.getProperty("app.config")
            ?.takeIf { it.isNotBlank() }
            ?.let(Path::of),
        jarDirectory()?.resolve("local.properties"),
        projectDir.resolve("local.properties"),
    )
        .filterNotNull()
        .distinct()
        .firstOrNull(Files::exists)

private fun jarDirectory(): Path? =
    runCatching {
        Path.of(AppConfig::class.java.protectionDomain.codeSource.location.toURI())
            .toAbsolutePath()
            .parent
    }.getOrNull()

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

private fun resolvePipelineEnabled(properties: Properties): Boolean =
    System.getenv("AGENT_PIPELINE_ENABLED")
        ?.toBooleanStrictOrNull()
        ?: properties.findFirstBoolean("agent.pipeline.enabled")
        ?: true

private fun resolvePipelineMaxIterations(properties: Properties): Int =
    System.getenv("AGENT_PIPELINE_MAX_ITERATIONS")
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?: properties.findFirstPositiveInt("agent.pipeline.maxIterations")
        ?: 12

private fun resolveDefaultTimeZone(properties: Properties): ZoneId =
    sequenceOf(
        System.getenv("AGENT_TIME_DEFAULT_ZONE"),
        properties.findFirstNonBlank("agent.time.defaultZone"),
    )
        .filterNotNull()
        .map(String::trim)
        .firstNotNullOfOrNull(::parseZoneId)
        ?: ZoneId.systemDefault()

private fun parseZoneId(raw: String): ZoneId? =
    runCatching { ZoneId.of(raw) }.getOrNull()

private fun Properties.findFirstNonBlank(vararg keys: String): String? =
    keys.asSequence()
        .mapNotNull(::getProperty)
        .map(String::trim)
        .firstOrNull(String::isNotBlank)

private fun Properties.findFirstBoolean(vararg keys: String): Boolean? =
    keys.asSequence()
        .mapNotNull(::getProperty)
        .map(String::trim)
        .mapNotNull(String::toBooleanStrictOrNull)
        .firstOrNull()

private fun Properties.findFirstPositiveInt(vararg keys: String): Int? =
    keys.asSequence()
        .mapNotNull(::getProperty)
        .map(String::trim)
        .mapNotNull(String::toIntOrNull)
        .firstOrNull { it > 0 }
