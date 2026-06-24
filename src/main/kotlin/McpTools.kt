package org.example

import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Tool

suspend fun Client.loadAllTools(): List<Tool> {
    val tools = mutableListOf<Tool>()
    var cursor: String? = null

    do {
        val response = listTools(ListToolsRequest(PaginatedRequestParams(cursor = cursor)))
        tools += response.tools
        cursor = response.nextCursor
    } while (cursor != null)

    return tools
}
