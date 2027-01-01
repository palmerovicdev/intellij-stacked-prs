package com.upstack.ui.kit

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** The pictures of the GitHub users, one for the whole IDE: every tab shows the same one, and it stays on disk for a week. */
@Service(Service.Level.APP)
internal class AvatarPictures(private val scope: CoroutineScope) {
    private val pictures = ConcurrentHashMap<String, Deferred<BufferedImage?>>()
    // The name, written: without it, what is compiled does not exist in 2026.2 (BinaryCompatibilityTest).
    private val few = Dispatchers.IO.limitedParallelism(AT_ONCE, null)

    /** Only a test changes these. */
    internal var folder: Path = PathManager.getSystemDir().resolve("upstack").resolve("avatars")
    internal var download: (host: String, login: String) -> ByteArray = { host, login ->
        URI("https://$host/$login.png?size=48").toURL().openConnection().apply {
            connectTimeout = 3_000
            readTimeout = 5_000
        }.getInputStream().use { it.readAllBytes() }
    }

    /** [done] is called once with the picture, on any thread; never if there is none. */
    fun ask(host: String, login: String, done: (BufferedImage) -> Unit) {
        // The login ends in an address and in the name of a file.
        if (!LOGIN.matches(login)) return
        val key = "$host/${login.lowercase()}"
        val picture = pictures.computeIfAbsent(key) { scope.async(few) { runCatching { read(host, login) }.getOrNull() } }
        scope.launch {
            val read = picture.await()
            // Without the network now, the next one that asks tries again.
            if (read == null) pictures.remove(key, picture) else done(read)
        }
    }

    private fun read(host: String, login: String): BufferedImage? {
        val file = folder.resolve("$host-${login.lowercase()}.png")
        val kept = runCatching { Files.readAllBytes(file) }.getOrNull()?.let(::decode)
        val recent = kept != null && System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < TimeUnit.DAYS.toMillis(DAYS)
        if (recent) return kept
        val bytes = runCatching { download(host, login) }.getOrNull() ?: return kept
        val picture = decode(bytes) ?: return kept
        // Whole or not at all: two IDEs may share the folder.
        runCatching {
            Files.createDirectories(folder)
            val part = Files.createTempFile(folder, "avatar", ".part")
            Files.write(part, bytes)
            Files.move(part, file, StandardCopyOption.REPLACE_EXISTING)
        }
        return picture
    }

    private fun decode(bytes: ByteArray): BufferedImage? = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()

    companion object {
        private const val AT_ONCE = 4
        private const val DAYS = 7L
        private val LOGIN = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,99}")

        fun getInstance(): AvatarPictures = service()
    }
}
