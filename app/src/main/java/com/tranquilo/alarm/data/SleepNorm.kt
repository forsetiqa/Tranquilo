package com.tranquilo.alarm.data

import kotlin.math.roundToLong

/**
 * «По норме сна»: разовый будильник, чтобы поспать 7,5–8 часов.
 * Окно пробуждения = сейчас + время засыпания + от 7,5 до 8 часов,
 * то есть сама норма сна и есть умное окно.
 */
object SleepNorm {
    const val MIN_SLEEP_MIN = 450
    const val MAX_SLEEP_MIN = 480
    const val WINDOW_MINUTES = MAX_SLEEP_MIN - MIN_SLEEP_MIN

    /** Время засыпания, пока «Лёг спать» не накопил своих ночей. */
    const val DEFAULT_LATENCY_MIN = 15

    private const val ROUND_MS = 5 * 60_000L

    /** Крайний срок, если лечь сейчас. Округлён до 5 минут. */
    fun deadline(nowMs: Long, latencyMin: Int): Long {
        val raw = nowMs + (latencyMin + MAX_SLEEP_MIN) * 60_000L
        return (raw.toDouble() / ROUND_MS).roundToLong() * ROUND_MS
    }
}
