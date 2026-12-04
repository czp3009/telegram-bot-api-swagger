package com.hiczp.telegram.bot.api.generator

internal data class ApiDocument(
    val version: String,
    val models: List<Schema>,
    val methods: List<Method>,
)

internal data class Schema(
    val name: String,
    val description: String,
    val fields: List<Field>,
    val alternatives: List<ApiType>,
)

internal data class Method(
    val name: String,
    val description: String,
    val fields: List<Field>,
    val result: ApiType,
)

internal data class Field(
    val name: String,
    val type: ApiType,
    val required: Boolean,
    val description: String,
    val allowsAttachment: Boolean,
)

internal sealed interface ApiType {
    enum class Primitive : ApiType { STRING, INTEGER, NUMBER, BOOLEAN }

    data class Reference(val name: String) : ApiType
    data class Array(val items: ApiType) : ApiType
    data class Choice(val alternatives: List<ApiType>) : ApiType
    data class TextLiteral(val value: String) : ApiType
    data class IntegerLiteral(val value: Long) : ApiType
    data class BooleanLiteral(val value: Boolean) : ApiType
}

internal fun alternatives(types: List<ApiType>): ApiType {
    val flattened = types.flatMap { if (it is ApiType.Choice) it.alternatives else listOf(it) }.distinct()
    return flattened.singleOrNull() ?: ApiType.Choice(flattened)
}
