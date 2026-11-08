package com.github.noamm9.utils

import com.github.noamm9.NoammAddons
import com.github.noamm9.init.ModCompatibility
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.Vec3

object WorldUtils {
    fun getStateAt(pos: BlockPos) = getLoadedChunk(pos.x shr 4, pos.z shr 4)?.getBlockState(pos) ?: Blocks.AIR.defaultBlockState()
    fun getStateAt(x: Int, y: Int, z: Int) = this.getStateAt(BlockPos(x, y, z))
    fun getBlockAt(pos: BlockPos) = getStateAt(pos).block
    fun getBlockAt(vec3: Vec3) = getBlockAt(BlockPos.containing(vec3))
    // fork: containing() floors; toInt() truncated toward zero, one block off for a fractional negative coordinate (dungeons are at negative x and z)
    fun getBlockAt(x: Number, y: Number, z: Number) = getBlockAt(BlockPos.containing(x.toDouble(), y.toDouble(), z.toDouble()))

    fun setBlockAt(pos: BlockPos, state: BlockState) = NoammAddons.mc.level?.setBlock(pos, state, 19)

    fun isChunkLoaded(x: Number, z: Number) = getLoadedChunk(Math.floorDiv(Math.floor(x.toDouble()).toInt(), 16), Math.floorDiv(Math.floor(z.toDouble()).toInt(), 16)) != null

    fun getBlockEntityList(): List<BlockPos> {
        val player = NoammAddons.mc.player ?: return emptyList()
        val renderDistance = NoammAddons.mc.options.renderDistance().get()
        val pX = player.chunkPosition().x
        val pZ = player.chunkPosition().z

        return buildList {
            for (x in (pX - renderDistance) .. (pX + renderDistance)) {
                for (z in (pZ - renderDistance) .. (pZ + renderDistance)) {
                    val chunk = getLoadedChunk(x, z) ?: continue
                    addAll(chunk.blockEntitiesPos)
                }
            }
        }
    }

    /// fork: exposed so a caller that walks a whole column of blocks can resolve the chunk once and
    /// query it directly. Going through [getStateAt] re-resolves the chunk and re-runs the bobby
    /// class-name comparison for every single block, which the dungeon scanners did hundreds of
    /// times per tile. Still the same lookup, just hoisted out of those loops.
    fun getLoadedChunk(chunkX: Int, chunkZ: Int) = NoammAddons.mc.level
        ?.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false)
        ?.takeUnless { it.javaClass.name == ModCompatibility.bobby_chunk && ! ModCompatibility.bobbyManagesWorlds }
}