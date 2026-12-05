package com.github.noamm9.features.impl.misc

import com.github.noamm9.compat.isKeyDown
import com.github.noamm9.event.impl.PlayerKeyInputEvent
import com.github.noamm9.event.priority.EventPriority
import com.github.noamm9.features.Feature
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.world.entity.player.Input
import org.lwjgl.glfw.GLFW

object SnappyTappy: Feature("Prevents standing still when pressing opposing direction keys.") {
    private val pressTimes = mutableMapOf<KeyMapping, Long>()
    private val physicallyDown = mutableSetOf<KeyMapping>()

    override fun init() {
        register<PlayerKeyInputEvent>(priority = EventPriority.HIGH) {
            event.input = resolveInput(event.input)
        }
    }

    override fun onDisable() {
        super.onDisable()
        physicallyDown.clear()
        pressTimes.clear()
    }

    private fun resolveInput(input: Input): Input {
        if (mc.gui.screen() != null) {
            physicallyDown.clear()
            pressTimes.clear()
            return input
        }

        val left = mc.options.keyLeft
        val right = mc.options.keyRight
        val forward = mc.options.keyUp
        val backward = mc.options.keyDown
        val keys = listOf(left, right, forward, backward)

        keys.forEach { key ->
            if (isPhysicallyDown(key)) {
                if (physicallyDown.add(key)) pressTimes[key] = System.nanoTime()
            }
            else {
                physicallyDown.remove(key)
                pressTimes.remove(key)
            }
        }

        var resolvedForward = input.forward()
        var resolvedBackward = input.backward()
        var resolvedLeft = input.left()
        var resolvedRight = input.right()

        if (forward in physicallyDown && backward in physicallyDown) {
            if (isNewer(forward, backward)) resolvedBackward = false else resolvedForward = false
        }
        if (left in physicallyDown && right in physicallyDown) {
            if (isNewer(left, right)) resolvedRight = false else resolvedLeft = false
        }

        return Input(
            resolvedForward,
            resolvedBackward,
            resolvedLeft,
            resolvedRight,
            input.jump(),
            input.shift(),
            input.sprint(),
        )
    }

    private fun isNewer(a: KeyMapping, b: KeyMapping) = (pressTimes[a] ?: 0L) >= (pressTimes[b] ?: 0L)
    /// fork: an unbound (-1) or mouse-bound movement key went to glfwGetKey, an invalid key there - a GLFW error every tick
    private fun isPhysicallyDown(key: KeyMapping): Boolean {
        val bound = KeyMappingHelper.getBoundKeyOf(key)
        return when {
            bound.value == InputConstants.UNKNOWN.value -> false
            bound.type == InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(mc.window.handle(), bound.value) == GLFW.GLFW_PRESS
            else -> InputConstants.isKeyDown(mc.window, bound.value)
        }
    }
}