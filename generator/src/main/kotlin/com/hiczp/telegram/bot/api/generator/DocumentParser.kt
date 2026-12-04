package com.hiczp.telegram.bot.api.generator

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal const val DOCUMENT_URL = "https://core.telegram.org/bots/api"
internal const val INPUT_FILE_SCHEMA = "InputFile"

internal class DocumentParser(private val html: String) {
    private val typeName = Regex("[A-Z][A-Za-z0-9]*")
    private val methodName = Regex("[a-z][A-Za-z0-9]*")
    private val versionText = Regex("""Bot API (\d+\.\d+(?:\.\d+)?)""")
    private val optional = Regex("""^(?:Optional\b|This field is optional\b)""", RegexOption.IGNORE_CASE)
    private val emptyObject = Regex(
        """\b(?:holds|contains|carries|has) no (?:information|fields|data|properties)\b|\bempty object\b""",
        RegexOption.IGNORE_CASE,
    )

    private data class Section(val name: String, val anchor: String, val content: List<Element>) {
        val introduction: List<Element> get() = content.takeWhile { it.normalName() != "table" }
        val description: String
            get() = content.filter { it.normalName() != "table" }
                .joinToString("\n\n") { it.markdown() }
    }

    fun parse(): ApiDocument {
        val page = checkNotNull(Jsoup.parse(html, DOCUMENT_URL).getElementById("dev_page_content")) {
            "Could not find the Bot API document body"
        }
        val elements = page.children()
        val changes = elements.indexOfFirst { it.isChapter("recent-changes", "Recent changes") }
        val updates = elements.indexOfFirst { it.isChapter("getting-updates", "Getting updates") }
        check(changes >= 0 && updates > changes) { "Could not locate the changelog and API definition sections" }
        val version = elements.subList(changes + 1, updates)
            .firstNotNullOfOrNull { versionText.matchEntire(it.text())?.groupValues?.get(1) }
            ?: error("Could not find the Bot API version in the changelog")
        val sections = elements.drop(updates + 1).asSequence()
            .filter { it.normalName() == "h4" }
            .map { heading ->
                val content = generateSequence(heading.nextElementSibling()) { it.nextElementSibling() }
                    .takeWhile { it.normalName() != "h3" && it.normalName() != "h4" }
                    .toList()
                Section(heading.text(), heading.sectionAnchor(), content)
            }
            .filter { typeName.matches(it.name) || methodName.matches(it.name) }
            .toList()
        check(sections.all { it.anchor.isNotEmpty() }) { "An API section has no anchor" }
        check(sections.distinctBy { it.name }.size == sections.size) { "Duplicate API section names" }
        check(sections.distinctBy { it.anchor }.size == sections.size) { "Duplicate API section anchors" }
        val modelSections = sections.filter { typeName.matches(it.name) }
        val types = DocumentTypes(modelSections.associate { it.anchor to it.name })
        val models = modelSections.map { section ->
            val fields = fields(section, "field", types)
            val branches = if (fields == null) branches(section, types) else emptyList()
            Schema(section.name, section.description, fields.orEmpty(), branches)
        }
        val methods = sections.filter { methodName.matches(it.name) }.map { section ->
            Method(
                section.name,
                section.description,
                fields(section, "parameter", types).orEmpty(),
                types.result(section.name, section.introduction),
            )
        }
        check(models.isNotEmpty() && methods.isNotEmpty()) { "The page contains no API models or methods" }
        return ApiDocument(version, models, methods)
    }

    private fun fields(section: Section, firstHeader: String, types: DocumentTypes): List<Field>? {
        val tables = section.content.filter { it.normalName() == "table" }
        if (tables.isEmpty()) return null
        val expected = if (firstHeader == "parameter") {
            setOf(firstHeader, "type", "required", "description")
        } else {
            setOf(firstHeader, "type", "description")
        }
        val candidates = tables.mapNotNull { table ->
            val rows = table.select("tr")
            val headers = rows.first()?.children()?.map { it.text().lowercase() }.orEmpty()
            if (headers.toSet().containsAll(expected)) headers to rows else null
        }
        val (headers, rows) = candidates.singleOrNull()
            ?: error("Expected one table with columns $expected in ${section.name}")
        check(headers.distinct().size == headers.size) { "Duplicate table headers in ${section.name}" }
        val columns = headers.withIndex().associate { (index, header) -> header to index }

        val fields = rows.drop(1).map { row ->
            check(row.childrenSize() == headers.size) { "Incomplete table row in ${section.name}: ${row.text()}" }
            fun cell(column: String): Element = row.child(columns.getValue(column))
            val name = cell(firstHeader).text()
            val description = cell("description")
            val required = if (firstHeader == "field") {
                !optional.containsMatchIn(description.text())
            } else {
                when (val value = cell("required").text().lowercase()) {
                    "yes", "required" -> true
                    "optional", "no" -> false
                    else -> error("Unknown required status in ${section.name}.$name: $value")
                }
            }
            val type = try {
                types.withLiteral(types.parse(cell("type").text()), description)
            } catch (failure: IllegalArgumentException) {
                throw IllegalArgumentException("Cannot read the documented type of ${section.name}.$name", failure)
            }
            Field(
                name,
                type,
                required,
                description.markdown(),
                description.text().contains("attach://") ||
                        description.select("a[href]")
                            .any { it.attr("href").substringAfterLast('#') == "sending-files" },
            )
        }
        check(fields.isNotEmpty()) { "Empty field or parameter table in ${section.name}" }
        check(fields.distinctBy { it.name }.size == fields.size) { "Duplicate fields in ${section.name}" }
        return fields
    }

    private fun branches(section: Section, types: DocumentTypes): List<ApiType> {
        val lists = section.introduction.filter { it.normalName() in setOf("ul", "ol") }
        if (lists.isEmpty()) {
            check(section.name == INPUT_FILE_SCHEMA || emptyObject.containsMatchIn(section.description)) {
                "Expected a field table, alternatives, or an explicit empty-object declaration for ${section.name}"
            }
            return emptyList()
        }
        val list = lists.singleOrNull() ?: error("Multiple alternative lists in ${section.name}")
        val references = list.children().map { item ->
            val link = item.select("a[href]").singleOrNull()
            val type = link?.let(types::linkedType)
            if (type != null && link.text() == item.text()) ApiType.Reference(type) else {
                try {
                    types.parse(item.text())
                } catch (failure: IllegalArgumentException) {
                    throw IllegalArgumentException(
                        "Unrecognized union branch in ${section.name}: ${item.text()}",
                        failure
                    )
                }
            }
        }
        val inline = types.inlineAlternatives(section.introduction.takeWhile { it != list })
        val branches = (inline + references).distinct()
        check(branches.size >= 2) { "Expected at least two alternatives in ${section.name}" }
        return branches
    }
}

private fun Element.sectionAnchor(): String =
    id().ifEmpty { selectFirst("a[name]")?.attr("name").orEmpty() }

private fun Element.isChapter(anchor: String, title: String): Boolean =
    normalName() == "h3" && (sectionAnchor() == anchor || text().equals(title, ignoreCase = true))

private fun Element.markdown(): String = buildString {
    for (node in childNodes()) {
        when (node) {
            is TextNode -> append(node.text())
            is Element -> when (node.normalName()) {
                "a" -> {
                    val address = node.absUrl("href")
                    val label = node.text()
                    if (address.isNotBlank() && label.isNotBlank() && label != address) append("[$label]($address)")
                    else append(label)
                }

                "em", "i" -> append("*${node.markdown()}*")
                "strong", "b" -> append("**${node.markdown()}**")
                "code" -> append("`${node.text()}`")
                "br" -> append('\n')
                "li" -> append("- ${node.markdown()}\n")
                else -> append(node.markdown())
            }
        }
    }
}.trim()
