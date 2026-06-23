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
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

fun main() = runBlocking {
    val defaultWeatherServer = "/home/artem/.local/share/pipx/venvs/mcp-weather-server/bin/mcp_weather_server"
    val serverBin = System.getenv("MCP_SERVER_BIN") ?: defaultWeatherServer
    val serverArgs = System.getenv("MCP_SERVER_ARGS")
        ?.trim()
        ?.split(Regex("\\s+"))
        ?.filter { it.isNotBlank() }
        ?: emptyList()
    val serverCommand = listOf(serverBin) + serverArgs

    val serverProcess = ProcessBuilder(serverCommand)
        .apply {
            environment()["PYTHONUNBUFFERED"] = "1"
            environment()["PYTHONIOENCODING"] = "utf-8"
        }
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
