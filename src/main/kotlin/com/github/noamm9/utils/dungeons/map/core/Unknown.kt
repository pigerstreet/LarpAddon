package com.github.noamm9.utils.dungeons.map.core

import java.awt.Color

class Unknown(override val x: Int, override val z: Int): Tile {
    override var state: RoomState = RoomState.UNDISCOVERED
    override fun getColor(reveal: Boolean) = Color(0, 0, 0, 0)
}