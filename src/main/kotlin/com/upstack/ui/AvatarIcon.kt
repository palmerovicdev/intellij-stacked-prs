package com.upstack.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.TexturePaint
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.swing.Icon
import kotlin.math.ceil

/**
 * The round avatar of a GitHub user. It starts as a colored disc with the initial and, on github.com, swaps in
 * the real picture (`https://github.com/<login>.png`) once it has been read; [onLoaded] asks the UI to repaint.
 */
internal class AvatarIcon(private val login: String, loadFrom: String?, private val size: Int = 16, private val onLoaded: () -> Unit) : Icon {
    /** Only a test sets it from outside. */
    @Volatile internal var picture: BufferedImage? = null

    /** [picture] already round and of the size it is painted at, in the pixels of the screen. */
    private var ready: BufferedImage? = null
    private var readyOf: BufferedImage? = null

    init {
        if (loadFrom != null && !ApplicationManager.getApplication().isUnitTestMode) {
            ApplicationManager.getApplication().executeOnPooledThread {
                picture = runCatching {
                    val connection = URI("https://$loadFrom/${login}.png?size=48").toURL().openConnection().apply {
                        connectTimeout = 3_000
                        readTimeout = 5_000
                    }
                    connection.getInputStream().use(ImageIO::read)
                }.getOrNull()
                if (picture != null) ApplicationManager.getApplication().invokeLater(onLoaded)
            }
        }
    }

    override fun getIconWidth(): Int = JBUI.scale(size)
    override fun getIconHeight(): Int = JBUI.scale(size)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val size = iconWidth
            val image = picture
            if (image != null) {
                g2.drawImage(readyFor(image, size, g2.transform), x, y, size, size, null)
            } else {
                g2.color = Color.getHSBColor((login.lowercase().hashCode().mod(360)) / 360f, 0.45f, 0.6f)
                g2.fillOval(x, y, size, size)
                g2.color = Color.WHITE
                g2.font = g2.font.deriveFont(Font.BOLD, size * 0.62f)
                val initial = login.take(1).uppercase()
                val metrics = g2.fontMetrics
                g2.drawString(initial, x + (size - metrics.stringWidth(initial)) / 2, y + (size + metrics.ascent - metrics.descent) / 2)
            }
        } finally {
            g2.dispose()
        }
    }

    /**
     * Cutting and scaling the picture in each paint made the screen wait for the graphics card once for each avatar:
     * with a page of conversations open, the whole IDE was slow. It is done once, and then it is a copy of pixels.
     */
    private fun readyFor(image: BufferedImage, size: Int, screen: AffineTransform): BufferedImage {
        val pixels = ceil(size * screen.scaleX.coerceIn(1.0, MAX_SCALE)).toInt()
        ready?.takeIf { it.width == pixels && readyOf === image }?.let { return it }
        // A plain image on purpose: its size is in pixels of the screen, and the copy above puts it in its place.
        @Suppress("UndesirableClassUsage")
        val made = BufferedImage(pixels, pixels, BufferedImage.TYPE_INT_ARGB_PRE)
        val g = made.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            // Through a paint and not a clip, whose edge has no half tones.
            g.paint = TexturePaint(scaled(image, pixels), Rectangle(0, 0, pixels, pixels))
            g.fill(Ellipse2D.Float(0f, 0f, pixels.toFloat(), pixels.toFloat()))
        } finally {
            g.dispose()
        }
        ready = made
        readyOf = image
        return made
    }

    private fun scaled(image: BufferedImage, pixels: Int): BufferedImage {
        @Suppress("UndesirableClassUsage")
        val scaled = BufferedImage(pixels, pixels, BufferedImage.TYPE_INT_ARGB)
        val g = scaled.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.drawImage(image, 0, 0, pixels, pixels, null)
        } finally {
            g.dispose()
        }
        return scaled
    }

    private companion object {
        const val MAX_SCALE = 4.0
    }
}

/** One [AvatarIcon] per login, made on first use. */
internal class AvatarCache(private val size: Int = 16, private val onLoaded: () -> Unit) {
    private val icons = ConcurrentHashMap<String, AvatarIcon>()

    /** [host] is the GitHub host the list comes from; only github.com avatars are fetched. */
    fun of(login: String, host: String?): AvatarIcon =
        icons.getOrPut(login.lowercase()) { AvatarIcon(login, host?.takeIf { it == "github.com" }, size, onLoaded) }
}
