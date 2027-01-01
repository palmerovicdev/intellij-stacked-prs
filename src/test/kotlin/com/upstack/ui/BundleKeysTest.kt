package com.upstack.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Una clave repetida en el bundle no falla: gana la ultima y una opcion muestra la ayuda de otra. */
class BundleKeysTest {

    @Test
    fun `every key of the bundle is defined once`() {
        val text = requireNotNull(javaClass.getResourceAsStream("/messages/UpstackBundle.properties")).reader().readText()
        val keys = mutableListOf<String>()
        var continued = false
        for (line in text.lines()) {
            val starts = !continued && line.isNotBlank() && line.first() !in "#! \t"
            if (starts) keys += line.substringBefore('=').substringBefore(':').trim()
            continued = line.endsWith("\\")
        }
        assertEquals(emptyList<String>(), keys.groupBy { it }.filterValues { it.size > 1 }.keys.toList())
    }

    /** The keys that the code makes with a value inside are not seen here. */
    @Test
    fun `every key that the code names is in the bundle`() {
        val bundle = java.util.Properties().apply { requireNotNull(BundleKeysTest::class.java.getResourceAsStream("/messages/UpstackBundle.properties")).reader().use(::load) }
        val named = Regex("\\bmessage\\((?:if \\([^\"]*\\) )?\"([\\w.-]*\\w)\"")
        val missing = java.io.File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { file -> named.findAll(file.readText()).map { it.groupValues[1] } }.toSet() - bundle.stringPropertyNames()
        assertEquals(emptySet<String>(), missing)
    }
}
