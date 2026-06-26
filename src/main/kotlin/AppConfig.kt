package org.example

import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.util.Properties

//private const val DEFAULT_OPENAI_MODEL = "gpt-5.5"
private const val DEFAULT_OPENAI_MODEL = "gpt-4o"
private const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1"

data class McpServerConfig(
    val id: String,
    val baseUrl: String,
    val required: Boolean,
)

data class AppConfig(
    val mcpServers: List<McpServerConfig>,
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
        mcpServers = resolveMcpServers(properties),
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

private fun resolveMcpServers(properties: Properties): List<McpServerConfig> =
    resolveDeclaredMcpServers(properties)
        .ifEmpty { resolveLegacyMcpServers(properties) }
        .ifEmpty {
            error(
                "Не найден ни один MCP сервер. " +
                    "Укажите mcp.servers и mcp.servers.<id>.baseUrl " +
                    "или используйте legacy-ключи MCP_SERVER_BASE_URL, mcp.server.baseUrl, weather.mcp.server.baseUrl.",
            )
        }

private fun resolveDeclaredMcpServers(properties: Properties): List<McpServerConfig> {
    val rawIds = System.getenv("MCP_SERVERS")
        ?.takeIf { it.isNotBlank() }
        ?: properties.findFirstNonBlank("mcp.servers")
        ?: return emptyList()

    val ids = rawIds.split(",")
        .map(String::trim)
        .filter(String::isNotBlank)
        .distinct()

    require(ids.isNotEmpty()) { "Свойство mcp.servers задано, но список серверов пуст." }

    return ids.map { serverId ->
        validateServerId(serverId)

        val envKey = serverId.toEnvKey()
        val baseUrl = System.getenv("MCP_SERVERS_${envKey}_BASE_URL")
            ?.takeIf { it.isNotBlank() }
            ?: properties.findFirstNonBlank("mcp.servers.$serverId.baseUrl")
            ?: error(
                "Не найден URL для MCP сервера '$serverId'. " +
                    "Укажите MCP_SERVERS_${envKey}_BASE_URL или mcp.servers.$serverId.baseUrl.",
            )

        val required = System.getenv("MCP_SERVERS_${envKey}_REQUIRED")
            ?.toBooleanStrictOrNull()
            ?: properties.findFirstBoolean("mcp.servers.$serverId.required")
            ?: true

        McpServerConfig(
            id = serverId,
            baseUrl = baseUrl,
            required = required,
        )
    }
}

private fun resolveLegacyMcpServers(properties: Properties): List<McpServerConfig> =
    sequenceOf(
        System.getenv("MCP_SERVER_BASE_URL")
            ?.takeIf { it.isNotBlank() }
            ?.let { McpServerConfig(id = "default", baseUrl = it, required = true) },
        properties.findFirstNonBlank("mcp.server.baseUrl")
            ?.let { McpServerConfig(id = "default", baseUrl = it, required = true) },
        properties.findFirstNonBlank("weather.mcp.server.baseUrl")
            ?.let { McpServerConfig(id = "weather", baseUrl = it, required = true) },
    )
        .filterNotNull()
        .firstOrNull()
        ?.let(::listOf)
        .orEmpty()

private fun validateServerId(serverId: String) {
    require(serverId.matches(Regex("[A-Za-z0-9_-]+"))) {
        "Некорректный id MCP сервера '$serverId'. Разрешены буквы, цифры, '-' и '_'."
    }
}

private fun String.toEnvKey(): String =
    uppercase()
        .replace(Regex("[^A-Z0-9]+"), "_")
        .trim('_')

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
