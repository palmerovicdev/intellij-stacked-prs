package com.upstack.flow

import com.upstack.ui.kit.AvatarPictures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

/** The pictures of the users: each one is downloaded once, and kept on disk. */
class AvatarPicturesFlowTest : FlowTestCase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = AtomicInteger()
    private val shown = AtomicInteger()
    private val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
    private val folder: Path by lazy { repoDir.resolve("avatars") }

    override fun tearDown() {
        try { scope.cancel() } finally { super.tearDown() }
    }

    private fun pictures(answer: () -> ByteArray = { png }) = AvatarPictures(scope).also {
        it.folder = folder
        it.download = { _, _ -> downloads.incrementAndGet(); answer() }
    }

    private fun AvatarPictures.show(login: String = "alice") = ask("github.com", login) { shown.incrementAndGet() }

    fun `test the same picture asked twice is one download`() {
        val gate = CountDownLatch(1)
        val pictures = pictures { gate.await(); png }
        pictures.show()
        pictures.show("Alice")
        gate.countDown()
        waitUntil("both have it") { shown.get() == 2 }
        pictures.show()
        waitUntil("a later one has it too") { shown.get() == 3 }
        assertEquals(1, downloads.get())
    }

    fun `test it stays on disk, and an old one is asked again but still serves without network`() {
        pictures().show()
        waitUntil("it is downloaded") { shown.get() == 1 }
        pictures().show()
        waitUntil("another IDE session takes it from disk") { shown.get() == 2 }
        assertEquals(1, downloads.get())
        val file = Files.list(folder).use { it.toList() }.single()
        Files.setLastModifiedTime(file, FileTime.fromMillis(0))
        pictures { error("no network") }.show()
        waitUntil("the old one is shown") { shown.get() == 3 }
        assertEquals(2, downloads.get())
    }

    fun `test one that could not be read is tried again, and a strange login asks nothing`() {
        var works = false
        val pictures = pictures { if (works) png else error("no network") }
        pictures.show()
        waitUntil("it fails") { downloads.get() == 1 }
        works = true
        waitUntil("it is tried again") { pictures.show(); shown.get() > 0 }
        val before = downloads.get()
        pictures.show("../../etc")
        Thread.sleep(200)
        assertEquals(before, downloads.get())
    }
}
