package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.NoammAddons
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.utils.ColorUtils.withAlpha
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import com.mojang.blaze3d.textures.GpuTextureView
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.state.gui.GuiElementRenderState
import net.minecraft.resources.Identifier
import org.joml.Matrix3x2f
import java.awt.Color
import kotlin.math.ceil
import kotlin.math.floor

/**
 * fork: osu!'s own skin textures (see the CREDITS file in the same asset directory) drawn over the terminal solver
 * instead of hand-built rings. Everything here is draw-only: it reads no solver state and writes none.
 *
 * Skins live in `assets/noammaddons/textures/gui/osu/<skin>/`; a file a skin does not ship falls back to `default/`.
 * The quads use an explicit linear sampler, because the GUI pipeline samples a plain texture nearest-neighbour and a
 * 256px osu circle drawn into a 16px slot would alias badly. Colour is per-vertex, so the caller's alpha fades work.
 */
object OsuSkin {
    const val DEFAULT = "default"

    /** Dropdown labels; index is what the setting stores, and the asset directory is the lowercase name. */
    val names = listOf("Default", "Rafis")

    private const val DIR = "textures/gui/osu"

    private val linear by lazy { RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR) }
    private val skinDirs = names.map { it.lowercase() }
    private val paths = Array(names.size) { HashMap<String, Identifier>() }
    private val digitIds = Array(names.size) { HashMap<String, Array<Identifier?>>() }
    private val widths = FloatArray(32)

    private fun skinIdx(skin: Int) = if (skin in names.indices) skin else 0

    private fun skinDir(skin: Int) = skinDirs[skinIdx(skin)]

    private fun path(skin: String, name: String) = Identifier.fromNamespaceAndPath(NoammAddons.MOD_ID, "$DIR/$skin/$name.png")

    /** The skin's own file when it ships one, else the default's. Cached: the answer cannot change while the game runs. */
    private fun texture(skin: Int, name: String): Identifier {
        val dir = skinDir(skin)
        return paths[skinIdx(skin)].getOrPut(name) {
            val specific = path(dir, name)
            if (dir == DEFAULT || mc.resourceManager.getResourceStack(specific).isEmpty()) path(DEFAULT, name) else specific
        }
    }

    private val OUTLINE_DIRS = floatArrayOf(-1f, 0f, 1f, 0f, 0f, -1f, 0f, 1f, -0.7f, -0.7f, 0.7f, -0.7f, -0.7f, 0.7f, 0.7f, 0.7f)

    private val shipped = Array(names.size) { HashMap<String, Boolean>() }

    /** True when the skin has its own [name] (the default skin always does). Used where falling back would be wrong, e.g. a skin with no cursor centre. */
    private fun ships(skin: Int, name: String): Boolean {
        val dir = skinDir(skin)
        return shipped[skinIdx(skin)].getOrPut(name) { dir == DEFAULT || mc.resourceManager.getResourceStack(path(dir, name)).isNotEmpty() }
    }

    private fun view(texture: Identifier): GpuTextureView? = mc.textureManager.getTexture(texture).getTextureView()

    /** The whole texture stretched into a [width] x [height] box centred on [cx],[cy], tinted by [color] (alpha honoured). */
    fun GuiGraphicsExtractor.osuSprite(texture: Identifier, cx: Float, cy: Float, width: Float, height: Float, color: Color) {
        if (width <= 0f || height <= 0f || color.alpha <= 0) return
        val textureView = view(texture) ?: return
        val rgb = color.rgb
        val pose = Matrix3x2f(pose())
        val x0 = cx - width / 2f
        val y0 = cy - height / 2f
        val x1 = x0 + width
        val y1 = y0 + height

        guiRenderState.addGuiElement(object: GuiElementRenderState {
            override fun buildVertices(buffer: VertexConsumer) {
                buffer.addVertexWith2DPose(pose, x0, y0).setUv(0f, 0f).setColor(rgb)
                buffer.addVertexWith2DPose(pose, x0, y1).setUv(0f, 1f).setColor(rgb)
                buffer.addVertexWith2DPose(pose, x1, y1).setUv(1f, 1f).setColor(rgb)
                buffer.addVertexWith2DPose(pose, x1, y0).setUv(1f, 0f).setColor(rgb)
            }

            override fun pipeline() = RenderPipelines.GUI_TEXTURED
            override fun textureSetup() = TextureSetup.singleTexture(textureView, linear)
            override fun scissorArea() = null
            override fun bounds() = ScreenRectangle(
                floor(x0).toInt() - 1, floor(y0).toInt() - 1,
                ceil(width).toInt() + 2, ceil(height).toInt() + 2
            ).transformMaxBounds(pose)
        })
    }

    /** A hit circle: the tinted disc plus the skin's white rim overlay on top. */
    fun GuiGraphicsExtractor.osuHitCircle(skin: Int, cx: Float, cy: Float, r: Float, fill: Color) {
        osuSprite(texture(skin, "hitcircle"), cx, cy, r * 2f, r * 2f, fill)
        osuSprite(texture(skin, "hitcircleoverlay"), cx, cy, r * 2f, r * 2f, Color.WHITE)
    }

    /** The skin's approach ring at radius [r]; it closes in as the value shrinks. */
    fun GuiGraphicsExtractor.osuApproach(skin: Int, cx: Float, cy: Float, r: Float, color: Color) {
        osuSprite(texture(skin, "approachcircle"), cx, cy, r * 2f, r * 2f, color)
    }

    /** The hit flash osu! plays on the circle when it is clicked. */
    fun GuiGraphicsExtractor.osuLighting(skin: Int, cx: Float, cy: Float, r: Float, alpha: Int) {
        osuSprite(texture(skin, "lighting"), cx, cy, r * 4f, r * 4f, Color.WHITE.withAlpha(alpha))
    }

    /** A judgement ("hit300", "hit100", "hit50", "hit0"), sized by its height; its own aspect is kept. A skin's 1x1 "hidden" file is replaced by the default's. */
    fun GuiGraphicsExtractor.osuJudgement(skin: Int, name: String, cx: Float, cy: Float, height: Float, alpha: Int) {
        var texture = texture(skin, name)
        var textureView = view(texture)
        // a skin hides a judgement with a 1x1 file (Rafis does for 300); the owner wants every judgement shown, so use the default's
        if (textureView != null && textureView.getWidth(0) <= 1) {
            texture = texture(0, name)
            textureView = view(texture)
        }
        val ratio = if (textureView == null || textureView.getHeight(0) <= 0) 1f
        else textureView.getWidth(0).toFloat() / textureView.getHeight(0)
        osuSprite(texture, cx, cy, height * ratio, height, Color.WHITE.withAlpha(alpha))
    }

    /**
     * [text] drawn with the skin's digit sprites ("<prefix>-0".."<prefix>-9", "<prefix>-x"), [height] tall.
     * [outline] is the black outline thickness in GUI units (0 = none). [align] is 0 = text starts at [x], 0.5 = centred on it, 1 = text ends at it. Characters the skin has no sprite for are skipped.
     */
    fun GuiGraphicsExtractor.osuDigits(skin: Int, prefix: String, text: String, x: Float, cy: Float, height: Float, align: Float, outline: Float = 0f) {
        if (text.length > widths.size) return
        var total = 0f
        for (i in text.indices) {
            widths[i] = digitWidth(skin, prefix, text[i], height)
            total += widths[i]
        }
        var cx = x - total * align
        for (i in text.indices) {
            val w = widths[i]
            if (w > 0f) {
                val tex = digit(skin, prefix, text[i])
                // black copies on the eight surrounding offsets make the outline; the digit sprites are plain white
                if (outline > 0f) for (d in OUTLINE_DIRS.indices step 2) osuSprite(tex, cx + w / 2f + OUTLINE_DIRS[d] * outline, cy + OUTLINE_DIRS[d + 1] * outline, w, height, Color.BLACK)
                osuSprite(tex, cx + w / 2f, cy, w, height, Color.WHITE)
            }
            cx += w
        }
    }

    /** Width [text] takes in [osuDigits] at [height]. */
    fun osuDigitsWidth(skin: Int, prefix: String, text: String, height: Float): Float {
        var total = 0f
        for (c in text) total += digitWidth(skin, prefix, c, height)
        return total
    }

    /** Cached per skin and prefix: indices 0-9 are the digits, 10 is "x". Only called for characters digitWidth accepted. */
    private fun digit(skin: Int, prefix: String, c: Char): Identifier {
        val cache = digitIds[skinIdx(skin)].getOrPut(prefix) { arrayOfNulls(11) }
        val i = if (c == 'x') 10 else c - '0'
        // Rafis ships a fully transparent score-x (it hides the "x"), so the "x" always comes from the default skin
        return cache[i] ?: texture(if (c == 'x') 0 else skin, "$prefix-$c").also { cache[i] = it }
    }

    private fun digitWidth(skin: Int, prefix: String, c: Char, height: Float): Float {
        if (! (c in '0'..'9' || c == 'x')) return 0f
        val v = view(digit(skin, prefix, c)) ?: return 0f
        return if (v.getHeight(0) <= 0) 0f else height * v.getWidth(0) / v.getHeight(0)
    }

    /** Cursor-trail stamp size: the skin's own trail-to-cursor proportion at a [cursor] wide cursor, scaled down and floored so a tiny default dot still shows. */
    fun osuTrailSize(skin: Int, cursor: Float = 17f): Float {
        val c = view(texture(skin, "cursor")) ?: return 3f
        val t = view(texture(skin, "cursortrail")) ?: return 3f
        if (c.getWidth(0) <= 0) return 3f
        return maxOf(3f, 0.6f * cursor * t.getWidth(0) / c.getWidth(0))
    }

    /** osu!'s cursor, [size] across its full texture (the visible circle is a fraction of that, per skin). */
    fun GuiGraphicsExtractor.osuCursor(skin: Int, x: Float, y: Float, size: Float = 17f) {
        osuSprite(texture(skin, "cursor"), x, y, size, size, Color.WHITE.withAlpha(235))
        // osu! draws the cursor's centre dot over it; a skin without one (Rafis) must not borrow the default's
        if (ships(skin, "cursormiddle")) osuSprite(texture(skin, "cursormiddle"), x, y, size * 60f / 152f, size * 60f / 152f, Color.WHITE.withAlpha(235))
    }

    /** One stamp of osu!'s cursor trail. */
    fun GuiGraphicsExtractor.osuTrail(skin: Int, x: Float, y: Float, size: Float, alpha: Int) {
        osuSprite(texture(skin, "cursortrail"), x, y, size, size, Color.WHITE.withAlpha(alpha))
    }
}
