package com.hiczp.telegram.bot.api.generator

import io.swagger.v3.oas.models.*
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Discriminator
import io.swagger.v3.oas.models.media.MediaType
import io.swagger.v3.oas.models.parameters.Parameter
import io.swagger.v3.oas.models.parameters.RequestBody
import io.swagger.v3.oas.models.responses.ApiResponse
import io.swagger.v3.oas.models.responses.ApiResponses
import io.swagger.v3.oas.models.servers.Server
import io.swagger.v3.oas.models.servers.ServerVariable
import io.swagger.v3.oas.models.servers.ServerVariables
import io.swagger.v3.oas.models.media.Schema as OpenApiSchema

internal class SwaggerGenerator(private val document: ApiDocument) {
    private val models = document.models.associateBy { it.name }
    private val fileModels = findFileModels()

    fun generate(): OpenAPI {
        val components = Components()
        for (model in document.models) {
            val schema = when {
                model.name == INPUT_FILE_SCHEMA -> binary()
                model.alternatives.isNotEmpty() -> schema(alternatives(model.alternatives))
                else -> fieldsSchema(model.fields)
            }
            components.addSchemas(model.name, schema.description(model.description))
        }
        val errorFields = objectSchema()
            .addProperty("ok", schema(ApiType.BooleanLiteral(false)))
            .addProperty("error_code", schema(ApiType.Primitive.INTEGER))
            .addProperty("description", schema(ApiType.Primitive.STRING))
            .addProperty("parameters", reference("ResponseParameters"))
            .required(listOf("ok", "error_code", "description"))
        components.addSchemas("Error", errorFields)
        val paths = Paths()
        document.methods.forEach { method -> paths.addPathItem("/${method.name}", path(method)) }

        return OpenAPI()
            .openapi("3.0.3")
            .info(Info().title("Telegram Bot API").version(document.version))
            .servers(
                listOf(
                    Server().url("https://api.telegram.org/bot{token}").variables(
                        ServerVariables().addServerVariable("token", ServerVariable()._default("<token>")),
                    ),
                ),
            )
            .components(components)
            .paths(paths)
    }

    private fun path(method: Method): PathItem {
        val attachments = method.fields.any(::needsAttachment)
        val multipart = attachments || method.fields.any { it.type.walk { it == ApiType.Reference(INPUT_FILE_SCHEMA) } }
        val post = multipart || !method.name.startsWith("get")
        val operation = Operation().operationId(method.name).summary(method.name)
            .description(method.description)
            .responses(responses(method.result))

        if (post && method.fields.isNotEmpty()) {
            val request = fieldsSchema(method.fields)
            if (attachments) request.additionalProperties(binary())
            operation.requestBody(
                RequestBody().required(method.fields.any { it.required })
                    .content(content(if (multipart) "multipart/form-data" else "application/json", request)),
            )
        }
        if (!post) {
            method.fields.forEach { field ->
                val parameter = Parameter().name(field.name).`in`("query").description(field.description)
                    .required(field.required)
                val schema = schema(field.type)
                if (wireKinds(field.type).any { it == Kind.ARRAY || it == Kind.OBJECT }) {
                    parameter.content(content("application/json", schema))
                } else {
                    parameter.schema(schema)
                }
                operation.addParametersItem(parameter)
            }
        }
        return if (post) PathItem().post(operation) else PathItem().get(operation)
    }

    private fun responses(result: ApiType): ApiResponses {
        val success = objectSchema().addProperty("ok", schema(ApiType.BooleanLiteral(true)))
            .addProperty("result", schema(result))
            .required(listOf("ok", "result"))
        return ApiResponses()
            .addApiResponse(
                "200",
                ApiResponse().description("Successful response").content(content("application/json", success)),
            )
            .addApiResponse(
                "default",
                ApiResponse().description("Telegram error response")
                    .content(content("application/json", reference("Error"))),
            )
    }

    private fun fieldsSchema(fields: List<Field>): OpenApiSchema<*> {
        val result = objectSchema()
        for (field in fields) {
            val property = schema(field.type)
            // OpenAPI 3.0 ignores description siblings of a reference.
            val described = if (field.type is ApiType.Reference) {
                OpenApiSchema<Any>().addAllOfItem(property)
            } else {
                property
            }
            result.addProperty(field.name, described.description(field.description))
        }
        val required = fields.filter { it.required }.map { it.name }
        if (required.isNotEmpty()) result.required(required)
        return result
    }

    private fun schema(type: ApiType): OpenApiSchema<*> = when (type) {
        ApiType.Primitive.STRING -> OpenApiSchema<String>().type("string")
        ApiType.Primitive.INTEGER -> OpenApiSchema<Long>().type("integer").format("int64")
        ApiType.Primitive.NUMBER -> OpenApiSchema<Double>().type("number").format("double")
        ApiType.Primitive.BOOLEAN -> OpenApiSchema<Boolean>().type("boolean")
        is ApiType.Reference -> reference(type.name)
        is ApiType.Array -> OpenApiSchema<List<Any>>().type("array").items(schema(type.items))
        is ApiType.TextLiteral -> OpenApiSchema<String>().type("string").`_enum`(listOf(type.value))
        is ApiType.IntegerLiteral -> OpenApiSchema<Long>().type("integer").format("int64").`_enum`(listOf(type.value))
        is ApiType.BooleanLiteral -> OpenApiSchema<Boolean>().type("boolean").`_enum`(listOf(type.value))
        is ApiType.Choice -> choice(type.alternatives)
    }

    private fun choice(alternatives: List<ApiType>): OpenApiSchema<*> {
        check(alternatives.size > 1)
        val result = OpenApiSchema<Any>()
        val disjoint = alternatives.indices.all { index ->
            alternatives.subList(0, index).none { mayOverlap(it, alternatives[index]) }
        }
        val options = alternatives.map(::schema)
        if (disjoint) {
            result.oneOf(options)
            discriminator(alternatives)?.let { result.discriminator(it) }
        } else {
            result.anyOf(options)
        }
        return result
    }

    private fun discriminator(types: List<ApiType>): Discriminator? {
        val names = types.map { (it as? ApiType.Reference)?.name ?: return null }
        val fields = names.map { name -> constants(ApiType.Reference(name)) }
        for (candidate in fields.first().keys) {
            val tags = fields.mapNotNull { (it[candidate] as? ApiType.TextLiteral)?.value }
            if (tags.size == names.size && tags.toSet().size == names.size) {
                return Discriminator().propertyName(candidate).mapping(tags.zip(names.map(::schemaPath)).toMap())
            }
        }
        return null
    }

    private fun mayOverlap(left: ApiType, right: ApiType): Boolean {
        if (wireKinds(left).intersect(wireKinds(right)).isEmpty()) return false
        if (left.isLiteral() && right.isLiteral()) return left == right
        val rightFields = constants(right)
        return constants(left).none { (name, value) -> rightFields[name]?.let { it != value } == true }
    }

    private fun constants(type: ApiType): Map<String, ApiType> {
        val reference = type as? ApiType.Reference ?: return emptyMap()
        return models.getValue(reference.name).fields.filter { it.required && it.type.isLiteral() }
            .associate { it.name to it.type }
    }

    private fun ApiType.isLiteral(): Boolean =
        this is ApiType.TextLiteral || this is ApiType.IntegerLiteral || this is ApiType.BooleanLiteral

    private enum class Kind { STRING, NUMBER, BOOLEAN, OBJECT, ARRAY }

    private fun wireKinds(type: ApiType, visited: Set<String> = emptySet()): Set<Kind> = when (type) {
        ApiType.Primitive.STRING, is ApiType.TextLiteral -> setOf(Kind.STRING)
        ApiType.Primitive.INTEGER, ApiType.Primitive.NUMBER, is ApiType.IntegerLiteral -> setOf(Kind.NUMBER)
        ApiType.Primitive.BOOLEAN, is ApiType.BooleanLiteral -> setOf(Kind.BOOLEAN)
        is ApiType.Array -> setOf(Kind.ARRAY)
        is ApiType.Choice -> type.alternatives.flatMap { wireKinds(it, visited) }.toSet()
        is ApiType.Reference -> when {
            type.name == INPUT_FILE_SCHEMA -> setOf(Kind.STRING)
            type.name in visited -> Kind.entries.toSet()
            else -> {
                val branches = models.getValue(type.name).alternatives
                if (branches.isEmpty()) setOf(Kind.OBJECT) else branches.flatMap {
                    wireKinds(it, visited + type.name)
                }.toSet()
            }
        }
    }

    private fun findFileModels(): Set<String> {
        val result = mutableSetOf(INPUT_FILE_SCHEMA)
        var changed: Boolean
        do {
            changed = false
            for (model in document.models) {
                if (model.name in result) continue
                val canUpload = model.fields.any { field ->
                    field.allowsAttachment || field.type.walk { it is ApiType.Reference && it.name in result }
                } || model.alternatives.any { it.walk { it is ApiType.Reference && it.name in result } }
                if (canUpload) changed = result.add(model.name) || changed
            }
        } while (changed)
        return result
    }

    private fun needsAttachment(field: Field): Boolean =
        field.type.walk { it is ApiType.Reference && it.name != INPUT_FILE_SCHEMA && it.name in fileModels } ||
                field.allowsAttachment && !field.type.walk { it == ApiType.Reference(INPUT_FILE_SCHEMA) }

    private fun ApiType.walk(test: (ApiType) -> Boolean): Boolean = test(this) || when (this) {
        is ApiType.Array -> items.walk(test)
        is ApiType.Choice -> alternatives.any { it.walk(test) }
        else -> false
    }

    private fun schemaPath(name: String): String = "#/components/schemas/$name"
    private fun reference(name: String) = OpenApiSchema<Any>().`$ref`(schemaPath(name))
    private fun objectSchema() = OpenApiSchema<Any>().type("object")
    private fun binary() = OpenApiSchema<String>().type("string").format("binary")
    private fun content(type: String, schema: OpenApiSchema<*>): Content =
        Content().addMediaType(type, MediaType().schema(schema))
}
