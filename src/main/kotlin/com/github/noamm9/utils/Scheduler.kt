package com.github.noamm9.utils

import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.RenderWorldEvent
import com.github.noamm9.event.impl.TickEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.init.types.ISelfInit
import java.util.concurrent.*

object Scheduler: ISelfInit {
    private val tasks = CopyOnWriteArrayList<Task>()
    private var currentTicks = 0L

    /**
     * Schedules a task to run only after both [msDelay] and [tickDelay] have passed.
     */
    fun schedule(msDelay: Int, tickDelay: Int = msDelay / 50, action: Runnable) {
        tasks.add(Task(
            System.currentTimeMillis() + msDelay,
            currentTicks + tickDelay,
            action
        ))
    }

    override fun init() {
        EventBus.register<TickEvent.Server> {
            currentTicks ++
            process(runActions = true) { task ->
                task.ticksPassed = currentTicks >= task.targetTicks
            }
        }

        EventBus.register<RenderWorldEvent> {
            // fork: the render pass only latches the ms gate. It used to run the action as well, so whenever a frame
            // beat the next server tick - the usual case at 60+ fps - client-thread work (container clicks,
            // closeContainer) ran on the render thread, racing the client thread's own menu state
            process(runActions = false) { task ->
                task.msPassed = System.currentTimeMillis() >= task.targetMs
            }
        }

        // fork: a task from the previous world can capture a menu or an entity that no longer exists; nothing
        // re-checked it, so it ran against whatever was open after the world change
        EventBus.register<WorldChangeEvent> { tasks.clear() }
    }

    private inline fun process(runActions: Boolean, updateState: (Task) -> Unit) {
        if (tasks.isEmpty()) return

        for (task in tasks) {
            updateState(task)

            if (runActions && task.msPassed && task.ticksPassed && ! task.executed) {
                synchronized(task) {
                    if (! task.executed) {
                        task.executed = true
                        // finally: a task whose action throws is already marked executed, so left in the list it
                        // would never run again and never leave, walked every frame and tick for the session
                        try { task.action.run() } finally { tasks.remove(task) }
                    }
                }
            }
        }
    }

    private class Task(val targetMs: Long, val targetTicks: Long, val action: Runnable) {
        @Volatile var msPassed = false
        @Volatile var ticksPassed = false
        @Volatile var executed = false
    }
}