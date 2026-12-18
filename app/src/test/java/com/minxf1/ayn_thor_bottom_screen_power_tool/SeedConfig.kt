package com.minxf1.ayn_thor_bottom_screen_power_tool

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.io.StringReader

/**
 * Strict reader for the bundled default_config.json shared by host tests. It validates the whole
 * document, rejects duplicate keys and unexpected value types, and exposes integers and booleans.
 */
object SeedConfig {
    val text: String by lazy {
        listOf("src/main/assets/default_config.json", "app/src/main/assets/default_config.json")
            .map(::File).first { it.isFile }.readText()
    }

    private val parsed: Pair<Int, Map<String, Map<String, Any>>> by lazy { parse(text) }

    val version: Int get() = parsed.first
    val sections: Map<String, Map<String, Any>> get() = parsed.second

    fun section(name: String): Map<String, Any> = sections.getValue(name)

    fun ints(name: String): Map<String, Int> = section(name).mapValues { (key, value) ->
        value as? Int ?: throw AssertionError("$name/$key is not an integer: $value")
    }

    fun parse(json: String): Pair<Int, Map<String, Map<String, Any>>> {
        val reader = JsonReader(StringReader(json))
        reader.strictness = Strictness.STRICT
        var version: Int? = null
        val sections = LinkedHashMap<String, Map<String, Any>>()
        val topLevel = HashSet<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            check(topLevel.add(name)) { "Duplicate key $name" }
            if (name == "version") {
                version = reader.nextInt()
            } else {
                sections[name] = readSection(name, reader)
            }
        }
        reader.endObject()
        check(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing content after the root object" }
        return checkNotNull(version) { "Missing version" } to sections
    }

    private fun readSection(section: String, reader: JsonReader): Map<String, Any> {
        val values = LinkedHashMap<String, Any>()
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            val value: Any = when (reader.peek()) {
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NUMBER -> reader.nextString().let {
                    it.toIntOrNull() ?: throw IllegalStateException("$section/$key is not an integer: $it")
                }
                else -> throw IllegalStateException("$section/$key has unsupported type ${reader.peek()}")
            }
            check(values.put(key, value) == null) { "Duplicate key $section/$key" }
        }
        reader.endObject()
        return values
    }
}
