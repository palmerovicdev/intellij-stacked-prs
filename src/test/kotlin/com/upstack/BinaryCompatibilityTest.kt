package com.upstack

import com.intellij.openapi.application.PathManager
import com.upstack.gh.GhCli
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.classfile.ClassFile
import java.lang.classfile.constantpool.MemberRefEntry
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.extension
import kotlin.io.path.isDirectory

/**
 * The plugin is compiled against the installed IDE (2026.3) and also runs on 2026.2. Some calls that
 * read the same in the source are compiled to a member that only the newer one has, and fail there
 * with NoSuchMethodError: this reads the compiled classes, where the difference shows.
 */
class BinaryCompatibilityTest {

    @Test
    fun `no call to a member that 2026_2 does not have`() {
        // `job.cancel()`, `mutex.tryLock()`: the default argument goes through a static method of the
        // interface, which was in Job$DefaultImpls before. With the argument written, it is a plain call.
        val defaults = references.filter { (owner, name) ->
            owner.startsWith("kotlinx/coroutines/") && !owner.endsWith("Kt") && name.endsWith("\$default")
        }
        // FileEditorManager was a Java class, without a Companion.
        val companion = references.filter { (owner, _) -> owner.startsWith("com/intellij/openapi/fileEditor/FileEditorManager") }
        assertEquals(emptyList<Reference>(), defaults + companion)
    }

    @Test
    fun `no call to the deprecated members the Marketplace reported`() {
        val deprecated = references.filter { (owner, name, type) ->
            owner == "com/intellij/execution/configurations/PathEnvironmentVariableUtil" && name == "findInPath" ||
                owner == "org/intellij/markdown/parser/MarkdownParser" &&
                (type == "(Lorg/intellij/markdown/flavours/MarkdownFlavourDescriptor;)V" || type.startsWith("(Ljava/lang/String;"))
        }
        assertEquals(emptyList<Reference>(), deprecated)
    }

    private data class Reference(val owner: String, val name: String, val type: String, val from: String)

    private val references: List<Reference> by lazy {
        val classes = classes(Path.of(PathManager.getJarPathForClass(GhCli::class.java)!!))
        assertTrue("No compiled classes found", classes.size > 100)
        classes.flatMap { bytes ->
            val model = ClassFile.of().parse(bytes)
            model.constantPool().filterIsInstance<MemberRefEntry>().map {
                Reference(it.owner().asInternalName(), it.name().stringValue(), it.type().stringValue(), model.thisClass().asInternalName())
            }
        }
    }

    private fun classes(root: Path): List<ByteArray> =
        if (root.isDirectory()) {
            Files.walk(root).use { files -> files.filter { it.extension == "class" }.map(Files::readAllBytes).toList() }
        } else {
            ZipFile(root.toFile()).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.map { zip.getInputStream(it).readBytes() }.toList()
            }
        }
}
