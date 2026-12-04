package com.hiczp.telegram.bot.api.generator

import io.swagger.v3.core.util.Json
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class GenerationTest {
    @Test
    fun documentsLiteralsAndOverlappingUnions() = runTest {
        val swagger = spec()
        val schemas = swagger.path("components").path("schemas")
        val animal = schemas.path("Animal")
        assertEquals("kind", animal.at("/discriminator/propertyName").asText())
        assertEquals("#/components/schemas/Cat", animal.at("/discriminator/mapping/cat").asText())
        assertEquals(
            listOf("Cat", "Dog"),
            animal.path("oneOf").map { it.path("\$ref").asText().substringAfterLast('/') })
        assertEquals("cat", schemas.at("/Cat/properties/kind/enum/0").asText())
        assertEquals(0, schemas.at("/Unavailable/properties/date/enum/0").asInt())
        assertEquals(2, schemas.at("/MaybeAvailable/anyOf").size())
        assertTrue(schemas.at("/Action/properties/enabled/enum/0").asBoolean())
        assertTrue(
            swagger.at("/paths/~1disable/post/responses/200/content/application~1json/schema/properties/result/enum/0")
                .asBoolean()
        )
        assertEquals(
            "#/components/schemas/Animal",
            swagger.at("/paths/~1getAnimal/get/responses/200/content/application~1json/schema/properties/result/\$ref")
                .asText(),
        )
        assertEquals(
            "#/components/schemas/Error",
            swagger.at("/paths/~1disable/post/responses/default/content/application~1json/schema/\$ref").asText(),
        )
        assertTrue(swagger.at("/paths/~1getAnimal/get/parameters/0/content/application~1json/schema").isObject)
    }

    @Test
    fun derivesMultipartFromReferencesAndPreservesObjectAlternatives() = runTest {
        val swagger = spec()
        val schemas = swagger.path("components").path("schemas")
        assertEquals("binary", schemas.at("/InputFile/format").asText())
        val request = swagger.at("/paths/~1upload/post/requestBody/content/multipart~1form-data/schema")
        assertEquals("binary", request.at("/additionalProperties/format").asText())
        assertEquals(2, request.at("/properties/file/anyOf").size())
        assertEquals("Member", schemas.at("/Text/oneOf/1/items/\$ref").asText().substringAfterLast('/'))
        assertEquals("string", schemas.at("/Text/oneOf/0/type").asText())
        assertNull(schemas.path("Text").get("discriminator"))
        assertNotNull(swagger.at("/paths/~1upload/post/responses/200").get("content"))
    }


    @Test
    fun conditionalBooleansKeepBothValues() = runTest {
        val swagger = spec(
            """
            <h4 id="flags">Flags</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
            <tr><td>inside_batch</td><td>Boolean</td><td>Optional. Always <em>True</em>, if sent in a batch.</td></tr>
            <tr><td>restricted</td><td>Boolean</td><td>Always <em>False</em>, unless the caller is an administrator.</td></tr>
            <tr><td>special</td><td>Boolean</td><td>If this item is a draft, the field must be <em>False</em>.</td></tr>
            <tr><td>integer</td><td>Float</td><td>Always 0.5.</td></tr>
            <tr><td>affirmative</td><td>True</td><td>Affirmative.</td></tr>
            </table>
            """.trimIndent(),
        )
        val fields = swagger.at("/components/schemas/Flags/properties")
        for (name in listOf("inside_batch", "restricted", "special", "integer")) {
            assertNull(fields.path(name).get("enum"), name)
        }
        assertTrue(fields.at("/affirmative/enum/0").asBoolean())
    }

    @Test
    fun followsMarkedReturnAlternativesAcrossPunctuationAndSentences() = runTest {
        val swagger = spec(
            """
            <h4 id="getvariants">getVariants</h4>
            <p>Returns a <a href="#cat">Cat</a>, a <a href="#dog">Dog</a>, or False.</p>
            <h4 id="editanimal">editAnimal</h4>
            <p>On success, the edited <a href="#cat">Cat</a> is returned. Otherwise, <em>True</em> is returned.</p>
            <p>Returns an error if the input was an <a href="#animal">Animal</a>.</p>
            """.trimIndent(),
        )
        val variants =
            swagger.at("/paths/~1getVariants/get/responses/200/content/application~1json/schema/properties/result")
        assertEquals(
            listOf("#/components/schemas/Cat", "#/components/schemas/Dog"),
            variants.path("oneOf").take(2).map { it.path("\$ref").asText() },
        )
        assertEquals(false, variants.at("/oneOf/2/enum/0").booleanValue())
        val edit =
            swagger.at("/paths/~1editAnimal/post/responses/200/content/application~1json/schema/properties/result")
        assertEquals("#/components/schemas/Cat", edit.at("/oneOf/0/\$ref").asText())
        assertTrue(edit.at("/oneOf/1/enum/0").asBoolean())
    }

    @Test
    fun tracksObjectAlternativeListsWhenTheLeadInChanges() = runTest {
        val altered = fixture.replace("It can be one of</p>", "The supported representations are listed below.</p>")
        val swagger = Json.mapper().readTree(validatedSwagger(DocumentParser(altered).parse()))
        assertEquals(2, swagger.at("/components/schemas/Animal/oneOf").size())
    }

    @Test
    fun rejectsUnexpectedTableHeadersAndUnexplainedEmptySchemas() = runTest {
        val wrongHeader = fixture.replaceFirst("<th>Field</th>", "<th>Property</th>")
        assertFailsWith<IllegalStateException> { DocumentParser(wrongHeader).parse() }
        val empty = fixture.replace("A text fragment. This fixture has no fields.", "A text fragment.")
        assertFailsWith<IllegalStateException> { DocumentParser(empty).parse() }
    }

    private fun spec(extra: String = "") = Json.mapper().readTree(
        validatedSwagger(DocumentParser(fixture.replace("</div>", "$extra\n</div>")).parse()),
    )

    private val fixture = """
        <div id="dev_page_content">
        <h3>Recent changes</h3><p>Bot API 9.9</p>
        <h3>Getting updates</h3>
        <h4 id="responseparameters">ResponseParameters</h4><p>Additional error information. This fixture has no fields.</p>
        <h4 id="inputfile">InputFile</h4><p>Upload a file.</p>
        <h4 id="cat">Cat</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
        <tr><td>kind</td><td>String</td><td>Type, must be <em>cat</em>.</td></tr></table>
        <h4 id="dog">Dog</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
        <tr><td>kind</td><td>String</td><td>Type, always “dog”.</td></tr></table>
        <h4 id="animal">Animal</h4><p>It can be one of</p>
        <ul><li><a href="#cat">Cat</a></li><li><a href="#dog">Dog</a></li></ul>
        <h4 id="available">Available</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
        <tr><td>date</td><td>Integer</td><td>Timestamp of the available message.</td></tr></table>
        <h4 id="unavailable">Unavailable</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
        <tr><td>date</td><td>Integer</td><td>Always 0.</td></tr></table>
        <h4 id="maybeavailable">MaybeAvailable</h4><p>It can be one of</p>
        <ul><li><a href="#available">Available</a></li><li><a href="#unavailable">Unavailable</a></li></ul>
        <h4 id="action">Action</h4><table><tr><th>Field</th><th>Type</th><th>Description</th></tr>
        <tr><td>enabled</td><td>True</td><td>Enable the operation.</td></tr>
        <tr><td>attachment</td><td>String</td><td>Optional. Attach a file with <code>attach://name</code>.</td></tr></table>
        <h4 id="member">Member</h4><p>A text fragment. This fixture has no fields.</p>
        <h4 id="text">Text</h4><p>It can be either a String, an Array of Member, or any of the following types:</p>
        <ul><li><a href="#cat">Cat</a></li></ul>
        <h4 id="disable">disable</h4><p>Returns True on success.</p>
        <h4 id="getanimal">getAnimal</h4><p>Returns the record in the form of an Animal object.</p>
        <table><tr><th>Parameter</th><th>Type</th><th>Required</th><th>Description</th></tr>
        <tr><td>filters</td><td>Array of String</td><td>Optional</td><td>Allowed values.</td></tr></table>
        <h4 id="upload">upload</h4><p>Returns an Action object.</p>
        <table><tr><th>Parameter</th><th>Type</th><th>Required</th><th>Description</th></tr>
        <tr><td>file</td><td>InputFile or String</td><td>Yes</td><td>Upload or reference a file.</td></tr>
        <tr><td>action</td><td>Action</td><td>Optional</td><td>Action with an attachment.</td></tr></table>
        </div>
    """.trimIndent()
}
