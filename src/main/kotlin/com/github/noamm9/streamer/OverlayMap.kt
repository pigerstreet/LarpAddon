package com.github.noamm9.streamer

import com.github.noamm9.features.FeatureManager
import com.github.noamm9.features.impl.dungeon.map.MapConfig
import com.github.noamm9.utils.ColorUtils.lerp
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.map.core.DoorTile
import com.github.noamm9.utils.dungeons.map.core.RoomState
import com.github.noamm9.utils.dungeons.map.core.RoomTile
import com.github.noamm9.utils.dungeons.map.core.Unknown
import com.github.noamm9.utils.dungeons.map.handlers.DungeonScanner
import com.github.noamm9.utils.dungeons.map.handlers.DungeonTree
import com.github.noamm9.utils.dungeons.map.handlers.HotbarMapScanner
import com.github.noamm9.utils.dungeons.map.handlers.MapUpdater.animatedPos
import com.github.noamm9.utils.dungeons.map.handlers.ScoreTracker
import com.github.noamm9.utils.dungeons.map.utils.MapUtils
import com.github.noamm9.utils.location.LocationUtils
import java.awt.Color

/**
 * Builds the dungeon-map layer the overlay keeps drawing while the game window shows the legit map.
 *
 * Runs on the render thread (the map model is only safe to read there) and emits [OverlayOp]s already in framebuffer
 * pixels. This is the same appearance the Cheater Map draws: every room of the layout, unopened rooms tinted and
 * named, the mimic-room highlight and the class-split outline.
 */
object OverlayMap {
    fun build(hudScale: Float): List<OverlayOp> {
        if (! MapConfig.dungeonMapCheater.value) return emptyList()
        if (! MapConfig.mapEnabled.value) return emptyList()
        if (! LocationUtils.inDungeon) return emptyList()
        if (LocationUtils.inBoss && MapConfig.mapHideInBoss.value) return emptyList()

        val hud = FeatureManager.getHudByName("Dungeon Map") ?: return emptyList()
        if (! hud.toggle || ! hud.shouldDraw) return emptyList()

        val ops = ArrayList<OverlayOp>(256)
        val scale = hud.scale * hudScale
        val startX = if (MapUtils.startCorner.first == 5) 6f else 5f
        val startY = if (MapUtils.startCorner.second == 5) 6f else 5f
        val originX = hud.x * hudScale
        val originY = hud.y * hudScale

        fun px(localX: Float) = originX + (startX + localX) * scale
        fun py(localY: Float) = originY + (startY + localY) * scale

        // Element-origin space: MapRenderer draws the background, border, player heads and extra info outside the
        // start-corner translate, so they must not get the start offset applied twice.
        fun bx(localX: Float) = originX + localX * scale
        fun by(localY: Float) = originY + localY * scale

        fun rect(localX: Float, localY: Float, localW: Float, localH: Float, color: Color) {
            ops.add(RectOp(px(localX), py(localY), localW * scale, localH * scale, argb(color)))
        }

        fun bgRect(localX: Float, localY: Float, localW: Float, localH: Float, color: Color) {
            ops.add(RectOp(bx(localX), by(localY), localW * scale, localH * scale, argb(color)))
        }

        fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Color, width: Float) {
            ops.add(LineOp(px(x1), py(y1), px(x2), py(y2), argb(color), (width * scale).coerceAtLeast(1f)))
        }

        val height = if (MapConfig.mapExtraInfo.value) 140f else 128f
        val roomSize = MapUtils.mapRoomSize
        val connector = HotbarMapScanner.quarterRoom.takeUnless { it == - 1 } ?: 4
        val fullCell = roomSize + connector
        val halfRoom = HotbarMapScanner.halfRoom
        val doorWidth = MapConfig.doorHeightSize.value

        bgRect(0f, 0f, 128f, height, MapConfig.mapBackground.value)

        for (y in 0 .. 10) for (x in 0 .. 10) {
            val tile = DungeonScanner.dungeonList[y * 11 + x].takeUnless { it is Unknown } ?: continue
            val xOffset = (x shr 1) * fullCell
            val yOffset = (y shr 1) * fullCell
            val xEven = x and 1 == 0
            val yEven = y and 1 == 0

            var color = tile.getColor(reveal = true)
            if (tile.state == RoomState.UNDISCOVERED || tile.state == RoomState.UNOPENED) {
                color = color.lerp(MapConfig.colorUndiscovered.value, MapConfig.undiscoveredTint.value / 100f)
            }
            val room = tile as? RoomTile
            if (MapConfig.highlightMimicRoom.value && room?.uniqueRoom?.hasMimic == true) {
                color = color.lerp(MapConfig.colorMimic.value, 0.2f)
            }

            when {
                xEven && yEven -> if (tile is RoomTile) rect(xOffset.toFloat(), yOffset.toFloat(), roomSize.toFloat(), roomSize.toFloat(), color)

                ! xEven && ! yEven -> rect(xOffset.toFloat(), yOffset.toFloat(), (roomSize + connector).toFloat(), (roomSize + connector).toFloat(), color)

                else -> {
                    val doorway = tile is DoorTile
                    val vertical = ! xEven
                    val offset = if (doorway) (roomSize - doorWidth) / 2 else 0
                    val x1 = if (vertical) xOffset + roomSize else xOffset
                    val y1 = if (vertical) yOffset else yOffset + roomSize
                    val dx = if (vertical) connector else if (doorway) doorWidth else roomSize
                    val dy = if (vertical) (if (doorway) doorWidth else roomSize) else connector
                    rect(
                        (x1 + (if (vertical) 0 else offset)).toFloat(),
                        (y1 + (if (vertical) offset else 0)).toFloat(),
                        dx.toFloat(),
                        dy.toFloat(),
                        color
                    )
                }
            }
        }

        drawRoomText(ops, ::px, ::py, scale, fullCell, halfRoom, roomSize)
        drawClassSplit(ops, ::rect, ::line)
        drawPlayers(ops, ::bx, ::by, scale)
        drawExtraInfo(ops, ::bx, ::by, scale)

        val borderWidth = MapConfig.mapBorderWidth.value.toFloat().coerceAtLeast(1f)
        val borderColor = MapConfig.mapBorderColor.value
        bgRect(0f, 0f, 128f, borderWidth, borderColor)
        bgRect(0f, height - borderWidth, 128f, borderWidth, borderColor)
        bgRect(0f, 0f, borderWidth, height, borderColor)
        bgRect(128f - borderWidth, 0f, borderWidth, height, borderColor)

        return ops
    }

    private fun drawRoomText(
        ops: MutableList<OverlayOp>,
        px: (Float) -> Float,
        py: (Float) -> Float,
        scale: Float,
        fullCell: Int,
        halfRoom: Int,
        roomSize: Int
    ) {
        val textPx = (8f * MapConfig.textScale.value.toFloat() * scale).coerceIn(5f, 24f)
        for (room in DungeonScanner.uniqueRooms.values) {
            if (room.data.isUnknown()) continue
            if (MapConfig.hideBloodroomOverlay.value && room.data.type == com.github.noamm9.utils.dungeons.map.core.RoomType.BLOOD) continue
            if (room.data.type == com.github.noamm9.utils.dungeons.map.core.RoomType.ENTRANCE) continue
            if (room.data.type == com.github.noamm9.utils.dungeons.map.core.RoomType.FAIRY) continue

            val (column, row) = room.getCheckmarkPosition()
            val cx = (column / 2f) * fullCell + halfRoom
            val cy = (row / 2f) * fullCell + halfRoom

            val color = when (room.mainRoom.state) {
                RoomState.GREEN -> Color(85, 255, 85)
                RoomState.FAILED -> Color(255, 0, 0)
                RoomState.CLEARED -> Color(255, 255, 255)
                else -> Color(170, 170, 170)
            }

            val name = room.name
            val hasSecrets = room.mainRoom.data.secrets > 0
            val y = if (hasSecrets) cy - textPx / scale / 2f else cy - textPx / scale / 4f
            ops.add(TextOp(px(cx), py(y), name, argb(color), textPx, centered = true))
            if (hasSecrets) {
                ops.add(
                    TextOp(
                        px(cx),
                        py(cy + textPx / scale / 2f),
                        "${room.foundSecrets}/${room.mainRoom.data.secrets}",
                        argb(color),
                        textPx * 0.9f,
                        centered = true
                    )
                )
            }
        }
    }

    private fun drawClassSplit(
        ops: MutableList<OverlayOp>,
        rect: (Float, Float, Float, Float, Color) -> Unit,
        line: (Float, Float, Float, Float, Color, Float) -> Unit
    ) {
        if (! MapConfig.classSplitHighlight.value) return
        val cls = DungeonListener.thePlayer?.clazz ?: return
        val split = DungeonTree.classSplit(cls, DungeonTree.bloodOpened()) ?: return
        val room = MapUtils.mapRoomSize
        val connector = HotbarMapScanner.quarterRoom.takeUnless { it == - 1 } ?: 4
        val color = cls.color

        fun inSplit(x: Int, y: Int) = x in 0 .. 10 && y in 0 .. 10 && split[y * 11 + x]
        fun start(i: Int) = (i shr 1) * (room + connector) + if (i and 1 == 1) room else 0
        fun size(i: Int) = if (i and 1 == 1) connector else room

        for (y in 0 .. 10) for (x in 0 .. 10) {
            if (! inSplit(x, y)) continue
            val px0 = start(x).toFloat()
            val py0 = start(y).toFloat()
            val w = size(x).toFloat()
            val h = size(y).toFloat()
            if (! inSplit(x, y - 1)) rect(px0, py0, w, 1f, color)
            if (! inSplit(x, y + 1)) rect(px0, py0 + h - 1f, w, 1f, color)
            if (! inSplit(x - 1, y)) rect(px0, py0, 1f, h, color)
            if (! inSplit(x + 1, y)) rect(px0 + w - 1f, py0, 1f, h, color)
        }
    }

    private fun drawPlayers(ops: MutableList<OverlayOp>, px: (Float) -> Float, py: (Float) -> Float, scale: Float) {
        val radius = (3.2f * MapConfig.playerHeadScale.value.toFloat() * scale).coerceAtLeast(1.5f)

        fun head(player: com.github.noamm9.utils.dungeons.DungeonPlayer) {
            if (player.isDead) return
            val (x, z) = player.animatedPos()
            val color = player.clazz.color
            ops.add(CircleOp(px(x), py(z), radius, radius, argb(color)))
            ops.add(CircleOp(px(x), py(z), radius * 0.45f, radius * 0.45f, argb(Color(20, 20, 20, 220))))
        }

        DungeonListener.dungeonTeammatesNoSelf.forEach(::head)
        DungeonListener.thePlayer?.let(::head)
    }

    private fun drawExtraInfo(ops: MutableList<OverlayOp>, px: (Float) -> Float, py: (Float) -> Float, scale: Float) {
        if (! MapConfig.mapExtraInfo.value) return

        val secrets = "§6Secrets: §b${ScoreTracker.foundSecrets}§f/§b${ScoreTracker.secretsUntil300}§f/§e${DungeonScanner.secretCount}"
        val crypts = "§7C${ScoreTracker.cryptsCount}"
        val bats = "§aB${ScoreTracker.batCount}"
        val score = "§eScore: ${ScoreTracker.score}"
        val deaths = "§cDeaths: ${ScoreTracker.deathCount}"
        val bonus = "§aM§f|" + (if (ScoreTracker.princeKilled) "§aP" else "§cP")

        val size = (7f * MapConfig.textScale.value.toFloat() * scale).coerceIn(4f, 18f)
        ops.add(TextOp(px(64f), py(124f), "$secrets   $crypts §f| $bats", 0xFFFFFFFF.toInt(), size, centered = true))
        ops.add(TextOp(px(64f), py(130f), "$score   $deaths   $bonus", 0xFFFFFFFF.toInt(), size, centered = true))
    }

    private fun argb(color: Color): Int = (color.alpha shl 24) or color.rgb
}
