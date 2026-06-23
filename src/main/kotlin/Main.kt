package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StdioClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StdioClientTransport.StderrSeverity
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

fun main() = runBlocking {
    val projectDir = Path.of(System.getProperty("user.dir")).toAbsolutePath()
    val serverJar = (System.getenv("MCP_SERVER_JAR")?.takeIf { it.isNotBlank() }?.let(Path::of)
        ?: projectDir.resolve("mcp_weather_station_server.jar"))
        .toAbsolutePath()
        .normalize()
    require(Files.exists(serverJar)) {
        "MCP jar not found: $serverJar"
    }

    val javaBin = System.getenv("JAVA_BIN")?.takeIf { it.isNotBlank() } ?: "java"
    val serverArgs = System.getenv("MCP_SERVER_ARGS")
        ?.trim()
        ?.split(Regex("\\s+"))
        ?.filter { it.isNotBlank() }
        ?: emptyList()
    val serverCommand = listOf(javaBin, "-jar", serverJar.toString()) + serverArgs

    val serverProcess = ProcessBuilder(serverCommand)
        .start()

    // 1. Создаем транспорт поверх stdio уже запущенного MCP-сервера
    val transport = StdioClientTransport(
        input = serverProcess.inputStream.asSource().buffered(),
        output = serverProcess.outputStream.asSink().buffered(),
        error = serverProcess.errorStream.asSource().buffered(),
        classifyStderr = { line ->
            when {
                "Traceback" in line -> StderrSeverity.FATAL
                "Error" in line -> StderrSeverity.FATAL
                "Exception" in line -> StderrSeverity.FATAL
                else -> StderrSeverity.INFO
            }
        },
    )

    // 2. Создаем клиент по API SDK 0.11.x
    val client = Client(
        clientInfo = Implementation(
            name = "my-mcp-kotlin-client",
            version = "1.0.0",
        ),
    )

    try {
        println("⏳ Запуск MCP сервера: ${serverCommand.joinToString(" ")}")
        withTimeout(10.seconds) {
            client.connect(transport)
        }
        println("✅ Успешно подключено к MCP серверу!")

        // 3. Запрашиваем доступные инструменты
        val toolsResponse = client.listTools()
        println("\n🤖 Доступные инструменты от сервера:")
        toolsResponse.tools.forEach { tool ->
            println("- ${tool.name}: ${tool.description}")
        }

    } catch (e: Exception) {
        println("❌ Ошибка при выполнении: ${e.message}")
        e.printStackTrace()
    } finally {
        // 4. Закрываем клиента и дочерний процесс сервера
        client.close()
        serverProcess.destroy()
        if (!serverProcess.waitFor(3, TimeUnit.SECONDS) && serverProcess.isAlive) {
            serverProcess.destroyForcibly()
            serverProcess.waitFor()
        }
        println("\n🔌 Процесс завершен, соединение закрыто.")
    }
}
