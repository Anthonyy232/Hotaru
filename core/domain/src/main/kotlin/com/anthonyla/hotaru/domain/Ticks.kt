package com.anthonyla.hotaru.domain

import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

private const val NANOS_PER_TICK: Long = 100L
private const val TICKS_PER_MILLISECOND: Long = 1_000_000L / NANOS_PER_TICK

/** Jellyfin time unit: 1 tick = 100 ns. All tick conversions live here. */
@JvmInline
value class Ticks(val value: Long) : Comparable<Ticks> {

    fun toDuration(): Duration = (value * NANOS_PER_TICK).nanoseconds

    val milliseconds: Long get() = value / TICKS_PER_MILLISECOND
    val ceilingMilliseconds: Long get() = milliseconds + if (value % TICKS_PER_MILLISECOND > 0) 1 else 0

    operator fun plus(other: Ticks): Ticks = Ticks(value + other.value)
    operator fun minus(other: Ticks): Ticks = Ticks(value - other.value)
    operator fun plus(duration: Duration): Ticks = this + duration.ticks
    operator fun times(factor: Float): Ticks = Ticks((value * factor.toDouble()).toLong())

    override fun compareTo(other: Ticks): Int = value.compareTo(other.value)

    fun fractionOf(total: Ticks): Double =
        if (total.value <= 0L) 0.0 else (value.toDouble() / total.value).coerceIn(0.0, 1.0)

    companion object {
        val ZERO: Ticks = Ticks(0L)

        fun ofMillis(millis: Long): Ticks = Ticks(millis * TICKS_PER_MILLISECOND)
    }
}

val Duration.ticks: Ticks get() = Ticks(inWholeNanoseconds / NANOS_PER_TICK)
