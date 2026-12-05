package io.github.jonassjoh.kronaby.core.actions

import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture

data class TallyCounter(val value: Int = 0, val active: Boolean = false) {
    init {
        require(value in MIN_VALUE..MAX_VALUE)
    }

    val hourDegrees: Int get() = value / COUNTS_PER_REVOLUTION * DEGREES_PER_MINUTE
    val minuteDegrees: Int get() = value % COUNTS_PER_REVOLUTION * DEGREES_PER_MINUTE

    fun handles(event: WatchButtonEvent): Boolean = active && control(event) != null

    fun onEvent(event: WatchButtonEvent): TallyCounter {
        if (!active) return this
        val control = control(event) ?: return this
        return when (control.operation) {
            TallyOperation.ADJUST -> adjust(control.delta)
            TallyOperation.RESET -> copy(value = 0)
            TallyOperation.EXIT -> copy(active = false)
        }
    }

    fun adjust(delta: Int): TallyCounter = if (active) {
        copy(value = (value.toLong() + delta).coerceIn(MIN_VALUE.toLong(), MAX_VALUE.toLong()).toInt())
    } else {
        this
    }

    private fun control(event: WatchButtonEvent): TallyControl? = controls.firstOrNull {
        it.button == event.button && it.gesture == event.gesture
    }

    companion object {
        const val MIN_VALUE = 0
        const val MAX_VALUE = 3599
        private const val COUNTS_PER_REVOLUTION = 60
        private const val DEGREES_PER_MINUTE = 6
        private const val LONG_PRESS_STEP = 10

        /** Shared by event handling and the module's visible button guide. */
        val controls: List<TallyControl> = buildList {
            for (button in WatchButton.entries) {
                for (gesture in WatchGesture.entries) {
                    if (gesture == WatchGesture.LONG_PRESS_RELEASE) continue
                    if (button == WatchButton.CROWN) {
                        add(
                            TallyControl(
                                button,
                                gesture,
                                if (gesture ==
                                    WatchGesture.PRESS
                                ) {
                                    TallyOperation.EXIT
                                } else {
                                    TallyOperation.RESET
                                },
                            ),
                        )
                        continue
                    }
                    val step = when (gesture) {
                        WatchGesture.PRESS -> 1

                        WatchGesture.DOUBLE_PRESS -> 2

                        WatchGesture.TRIPLE_PRESS -> 3

                        WatchGesture.QUADRUPLE_PRESS -> 4

                        WatchGesture.LONG_PRESS, WatchGesture.DOUBLE_LONG_PRESS,
                        WatchGesture.TRIPLE_LONG_PRESS, WatchGesture.QUADRUPLE_LONG_PRESS,
                        -> LONG_PRESS_STEP

                        else -> continue
                    }
                    add(
                        TallyControl(
                            button,
                            gesture,
                            TallyOperation.ADJUST,
                            if (button ==
                                WatchButton.TOP
                            ) {
                                step
                            } else {
                                -step
                            },
                        ),
                    )
                }
            }
        }
    }
}

enum class TallyOperation { ADJUST, RESET, EXIT }

data class TallyControl(
    val button: WatchButton,
    val gesture: WatchGesture,
    val operation: TallyOperation,
    val delta: Int = 0,
)
