import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
}

fun main() {
    val host = System.getenv("MCP_HOST")?.trim()?.ifBlank { null } ?: "127.0.0.1"
    val port = System.getenv("MCP_PORT")
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it in 1..65535 }
        ?: 3004

    println("Starting File Writer MCP Server on http://$host:$port/mcp")
    println("Output directory: ${resolveOutputDirectory()}")

    embeddedServer(CIO, host = host, port = port) {
        install(ContentNegotiation) { json(McpJson) }
        mcpStreamableHttp { createServer() }
    }.start(wait = true)
}

private fun createServer(): Server {
    val server = Server(
        Implementation(
            name = "file-writer-mcp-server",
            version = "1.0.0",
        ),
        ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = false),
            ),
        ),
    )

    server.addTool(
        name = "save_text_to_txt",
        description = """
            Save final human-readable text into a .txt file.
            Use this when the user asks to save, export, or write the final result into a file.
            If a previous tool returned structured JSON, save the final text field rather than the raw JSON blob.
            Returns the full saved file path.
        """.trimIndent(),
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject("content") {
                    put("type", "string")
                    put("description", "Text content to save into the file")
                }
                putJsonObject("file_name") {
                    put("type", "string")
                    put("description", "Optional file name. If omitted, a timestamped name will be generated.")
                }
            },
            required = listOf("content"),
        ),
    ) { request ->
        try {
            val content = request.arguments?.get("content")?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.ifBlank { null }
                ?: return@addTool errorResult("Error: 'content' parameter is required")
            val requestedFileName = request.arguments?.get("file_name")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.ifBlank { null }

            val outputDirectory = resolveOutputDirectory()
            if (!Files.exists(outputDirectory)) {
                Files.createDirectories(outputDirectory)
            }
            val fileName = normalizeFileName(requestedFileName)
            val outputPath = outputDirectory.resolve(fileName)
            Files.writeString(outputPath, content)

            val result = SaveTextResult(
                status = "saved",
                path = outputPath.toAbsolutePath().normalize().toString(),
                fileName = fileName,
                bytesWritten = content.toByteArray(Charsets.UTF_8).size,
            )
            successResult(json.encodeToString(result))
        } catch (e: Exception) {
            errorResult("Error saving text file: ${e.message}")
        }
    }

    return server
}

private fun resolveOutputDirectory(): Path {
    val envPath = System.getenv("FILE_WRITER_OUTPUT_DIR")
        ?.trim()
        ?.ifBlank { null }
    if (envPath != null) {
        return Paths.get(envPath).toAbsolutePath().normalize()
    }
    return Paths.get(
        System.getProperty("user.home"),
        ".file-writer-mcp",
        "exports",
    ).toAbsolutePath().normalize()
}

private fun normalizeFileName(requestedFileName: String?): String {
    val baseName = requestedFileName
        ?.replace(Regex("[\\\\/:*?\"<>|]+"), "_")
        ?.replace(Regex("\\s+"), "_")
        ?.trim('_')
        ?.ifBlank { null }
        ?: "saved_text_${ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}"
    return if (baseName.endsWith(".txt", ignoreCase = true)) {
        baseName
    } else {
        "$baseName.txt"
    }
}

private fun successResult(payload: String): CallToolResult {
    return CallToolResult(content = listOf(TextContent(payload)))
}

private fun errorResult(message: String): CallToolResult {
    return CallToolResult(
        content = listOf(TextContent(message)),
        isError = true,
    )
}

@Serializable
private data class SaveTextResult(
    val status: String,
    val path: String,
    val fileName: String,
    val bytesWritten: Int,
)
