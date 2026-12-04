package com.hiczp.telegram.bot.api.generator

import org.jsoup.nodes.Element

private const val MARK = '\uE000'
private val sentenceBoundary = Regex("""(?<=[.!?])\s+""")
private val arrayPrefix = Regex("""^array of\s+""", RegexOption.IGNORE_CASE)
private val arrayAlternative = Regex("""\s+or\s+(?=array of\s)""", RegexOption.IGNORE_CASE)
private val typeSeparator = Regex("""\s*,\s*(?:(?:and|or)\s+)?|\s+(?:and|or)\s+""", RegexOption.IGNORE_CASE)
private val returnAfter = Regex("""\breturns\s+(.+)""", RegexOption.IGNORE_CASE)
private val returnBefore = Regex("""(.+?)\s+(?:is|are) returned\b""", RegexOption.IGNORE_CASE)
private val errorResult = Regex("""^(?:(?:an?|the)\s+)?(?:HTTP\s+)?error\b""", RegexOption.IGNORE_CASE)
private val continuation = Regex("""^(?:or\s+)?otherwise\b[,\s]*""", RegexOption.IGNORE_CASE)
private val returnSeparator = Regex("""\s*[,;]\s*(?:or\s+)?otherwise\b[,\s]*""", RegexOption.IGNORE_CASE)
private val returnTypeSeparator = Regex(
    """(?:\s*,\s*(?:(?:or|and)\s+)?|\s+(?:or|and)\s+)(?:(?:an?|the)\s+)?""",
    RegexOption.IGNORE_CASE,
)
private val inlineChoices = Regex(
    """\b(?:either|(?:can|may|should) be)\s+(.+?)\s*,?\s+or\s+(?:one of|any of the following)\b""",
    RegexOption.IGNORE_CASE,
)
private val markedType = Regex(
    """(?:\b(?i:array of)\s+)*$MARK([A-Za-z][A-Za-z0-9]*)$MARK""",
)
private val bareType = Regex("""(?:\b(?i:array of)\s+)*\b([A-Z][A-Za-z0-9]*|true|false)\b""")
private val literalDeclaration = Regex(
    """\b(?:always|must(?: be)?)\s+(?:[“"‘']([^”"’']+)[”"’']|$MARK([^$MARK]+)$MARK|(-?\d+|true|false))\s*[.!?]?\s*$""",
    RegexOption.IGNORE_CASE,
)
private val condition = Regex("""\b(?:if|when|unless|except|otherwise|provided|whenever)\b""", RegexOption.IGNORE_CASE)

internal class DocumentTypes(private val namesByAnchor: Map<String, String>) {
    private val names = namesByAnchor.values.toSet()

    fun parse(value: String): ApiType {
        val text = value.trim()
        val prefix = arrayPrefix.find(text)
        if (prefix != null) {
            val separateArrays = text.split(arrayAlternative)
            if (separateArrays.size > 1) return alternatives(separateArrays.map(::parse))
            return ApiType.Array(parse(text.substring(prefix.value.length)))
        }
        val members = text.split(typeSeparator)
        if (members.size > 1) return alternatives(members.map(::parse))
        return primitive(text) ?: ApiType.Reference(text).also {
            require(text in names) { "Unknown documented type: &text" }
        }
    }

    fun linkedType(link: Element): String? {
        val href = link.attr("href")
        val address = if (href.startsWith("#")) DOCUMENT_URL + href else link.absUrl("href")
        if (!address.startsWith("$DOCUMENT_URL#")) return null
        return namesByAnchor[address.substringAfter('#')]
    }

    fun inlineAlternatives(introduction: List<Element>): List<ApiType> {
        val phrase = inlineChoices.find(introduction.joinToString(" ") { it.text() }) ?: return emptyList()
        return mentions(phrase.groupValues[1], bareType).map { parse(it.value) }
    }

    fun result(name: String, introduction: List<Element>): ApiType {
        val declarations = mutableListOf<MutableList<ApiType>>()
        var previous: MutableList<ApiType>? = null
        for (sentence in introduction.flatMap { markReturnTypes(it).split(sentenceBoundary) }) {
            val leadingContinuation = continuation.find(sentence.trimStart())
            val text = leadingContinuation?.let { sentence.trimStart().substring(it.value.length) } ?: sentence
            val clauses = text.split(returnSeparator)
            val first = returnClause(name, clauses.first(), implied = leadingContinuation != null)
            if (first.isEmpty()) {
                previous = null
                continue
            }
            val group = if (leadingContinuation != null) {
                checkNotNull(previous) { "Return alternative without a preceding result in $name" }
            } else {
                mutableListOf<ApiType>().also { declarations.add(it) }
            }
            group.addAll(first)
            for (clause in clauses.drop(1)) {
                val branch = returnClause(name, clause, implied = true)
                check(branch.isNotEmpty()) { "Unrecognized return alternative in $name: ${clause.withoutMarks()}" }
                group.addAll(branch)
            }
            previous = group
        }
        val results = declarations.distinctBy { it.toSet() }
        check(results.size == 1) {
            "Expected one documented result declaration for $name, found ${results.size}. " +
                    introduction.joinToString(" ") { it.text() }.take(240)
        }
        return alternatives(results.single())
    }

    fun withLiteral(type: ApiType, description: Element): ApiType {
        if (type !is ApiType.Primitive) return type
        val known = description.markedText("em, i, code, strong, b") { true }
            .split(sentenceBoundary)
            .mapNotNull { sentence ->
                val match = literalDeclaration.find(sentence) ?: return@mapNotNull null
                if (condition.containsMatchIn(sentence.substring(0, match.range.first))) return@mapNotNull null
                val quoted = match.groupValues[1].ifEmpty { match.groupValues[2] }
                val value = quoted.ifEmpty { match.groupValues[3] }
                when (type) {
                    ApiType.Primitive.STRING -> quoted.takeIf(String::isNotEmpty)?.let { ApiType.TextLiteral(it) }
                    ApiType.Primitive.INTEGER -> value.toLongOrNull()?.let { ApiType.IntegerLiteral(it) }
                    ApiType.Primitive.BOOLEAN -> value.lowercase().toBooleanStrictOrNull()
                        ?.let { ApiType.BooleanLiteral(it) }

                    ApiType.Primitive.NUMBER -> null
                }
            }.distinct()
        check(known.size <= 1) { "Conflicting unconditional literals: ${description.text()}" }
        return known.singleOrNull() ?: type
    }

    private fun markReturnTypes(element: Element): String =
        element.markedText("a[href], em, i, code, strong, b") {
            if (it.normalName() == "a") linkedType(it) == it.text()
            else primitive(it.text()) != null || it.text() in names
        }

    private fun returnClause(name: String, clause: String, implied: Boolean): List<ApiType> {
        val forward = returnAfter.find(clause)?.groupValues?.get(1)
        if (forward != null && errorResult.containsMatchIn(forward.trimStart().withoutMarks())) return emptyList()
        val reverse = returnBefore.find(clause)?.groupValues?.get(1)
        val phrase = forward ?: reverse ?: if (implied) clause else return emptyList()
        val marked = mentions(phrase, markedType)
        val plain = mentions(phrase, bareType).filter { candidate ->
            marked.none { candidate.range.first <= it.range.last && it.range.first <= candidate.range.last }
        }
        val candidates = (marked + plain).sortedBy { it.range.first }
        if (candidates.isEmpty()) return emptyList()

        val groups = mutableListOf<MutableList<MatchResult>>()
        var previousEnd = -1
        for (candidate in candidates) {
            if (previousEnd < 0 || !returnTypeSeparator.matches(phrase.substring(previousEnd, candidate.range.first))) {
                groups.add(mutableListOf())
            }
            groups.last().add(candidate)
            previousEnd = candidate.range.last + 1
        }
        val declared = groups.filter { group -> group.any { MARK in it.value } }.ifEmpty { groups }
        val selected = declared.singleOrNull() ?: error("Competing result types in $name: ${phrase.withoutMarks()}")
        val expression = selected.joinToString(" or ") { it.value.withoutMarks() }
        return listOf(parse(expression))
    }

    private fun mentions(text: String, pattern: Regex): List<MatchResult> =
        pattern.findAll(text).filter { match ->
            val type = match.groupValues[1]
            type in names || primitive(type) != null
        }.toList()

    private fun primitive(text: String): ApiType? = when (text.lowercase()) {
        "string" -> ApiType.Primitive.STRING
        "int", "integer" -> ApiType.Primitive.INTEGER
        "float", "float number", "number" -> ApiType.Primitive.NUMBER
        "boolean" -> ApiType.Primitive.BOOLEAN
        "true" -> ApiType.BooleanLiteral(true)
        "false" -> ApiType.BooleanLiteral(false)
        else -> null
    }
}

private fun String.withoutMarks(): String = replace(MARK.toString(), "")

private fun Element.markedText(selector: String, accept: (Element) -> Boolean): String {
    val copy = clone()
    val elements = copy.select(selector).filter(accept)
    for (element in elements) {
        if (element.parents().none { it in elements }) {
            element.prependText(MARK.toString())
            element.appendText(MARK.toString())
        }
    }
    return copy.text()
}
