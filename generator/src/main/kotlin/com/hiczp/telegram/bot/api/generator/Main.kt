package com.hiczp.telegram.bot.api.generator

import io.swagger.v3.core.util.Json
import io.swagger.v3.parser.OpenAPIV3Parser
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Paths
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

fun main(args: Array<String>) {
    require(args.size <= 1) { "Provide at most one HTML snapshot for verification" }
    val snapshot = args.singleOrNull()
    val html = if (snapshot != null) Paths.get(snapshot).readText() else fetchDocumentation()
    val document = DocumentParser(html).parse()
    val spec = validatedSwagger(document)
    val output = Paths.get("build", "swagger", "telegram-bot-api.json")
    output.parent.createDirectories()
    output.writeText(spec)
    println("Telegram Bot API ${document.version}: ${document.methods.size} methods, ${document.models.size} models")
    println(output.toAbsolutePath())
}

internal fun validatedSwagger(document: ApiDocument): String {
    val json = Json.pretty(SwaggerGenerator(document).generate())
    val validation = OpenAPIV3Parser().readContents(json, null, null)
    check(validation.openAPI != null && validation.messages.isEmpty()) {
        validation.messages.joinToString("\n", prefix = "Invalid OpenAPI document\n")
    }
    return json
}

private fun fetchDocumentation(): String {
    val proxy = System.getenv("HTTPS_PROXY") ?: System.getenv("HTTP_PROXY")
    val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(20))
    if (!proxy.isNullOrBlank()) {
        val address = URI(proxy)
        val port = if (address.port != -1) address.port else if (address.scheme == "https") 443 else 80
        client.proxy(ProxySelector.of(InetSocketAddress(address.host, port)))
    }
    val request = HttpRequest.newBuilder(URI(DOCUMENT_URL))
        .timeout(Duration.ofMinutes(1))
        .build()
    return client.build().use { http ->
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Fetching Telegram documentation failed with HTTP ${response.statusCode()}" }
        response.body()
    }
}
