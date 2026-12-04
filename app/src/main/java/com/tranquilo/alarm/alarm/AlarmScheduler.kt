package com.tranquilo.alarm.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.tranquilo.alarm.data.AlarmSettings
import com.tranquilo.alarm.data.Journal
import com.tranquilo.alarm.data.JournalEvent
import com.tranquilo.alarm.data.SettingsStore
import com.tranquilo.alarm.data.SleepNorm
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Утро, на которое стоит будильник: крайний срок и длина окна. */
data class Plan(val deadlineMs: Long, val windowMinutes: Int, val oneOff: Boolean) {
    val windowStartMs: Long get() = deadlineMs - windowMinutes * 60_000L

    /** Когда включается датчик, чтобы успеть измерить фон ночи. */
    val monitorStartMs: Long get() = windowStartMs - AlarmSettings.BASELINE_MINUTES * 60_000L
}

object AlarmScheduler {

    const val ACTION_START_MONITOR = "com.tranquilo.alarm.START_MONITOR"
    const val ACTION_RING = "com.tranquilo.alarm.RING"

    private const val RC_MONITOR = 1001
    private const val RC_RING = 1002

    /** Обычный будильник позже разового меньше чем на 12 часов — то же утро, пропускаем. */
    private const val SAME_MORNING_MS = 12 * 60 * 60_000L

    /** Ставит два будильника: включение датчика и запасной звонок в конце окна. */
    fun schedule(context: Context, settings: AlarmSettings) {
        val journal = Journal(context)
        // Сначала отмечаем сбои прошедших утр — пока «ожидаемое утро» ещё прежнее.
        journal.checkProblems()

        cancelAll(context)
        val plan = nextPlan(context, settings)
        if (plan == null) {
            // Выключили посреди утра — помечаем, чтобы журнал не записал это в сбои.
            val expected = journal.expectedDeadline()
            if (expected > 0 && journal.mornings().any { it.deadlineMs == expected }) {
                journal.log(expected, journal.expectedWindow(), JournalEvent.DISABLED)
            }
            journal.clearExpected()
            return
        }

        val now = System.currentTimeMillis()
        // Если мы уже внутри периода мониторинга — стартуем прямо сейчас.
        val startAt = if (plan.monitorStartMs <= now) now + 1_000L else plan.monitorStartMs

        setExact(context, startAt, pendingIntent(context, ACTION_START_MONITOR, RC_MONITOR))
        setExact(context, plan.deadlineMs, pendingIntent(context, ACTION_RING, RC_RING))
        journal.setExpected(plan.deadlineMs, plan.windowMinutes)
    }

    /**
     * Ближайшее утро, на которое должен прозвонить будильник; null — будильник выключен
     * и разового нет. Разовый («По норме сна») важнее обычного и заменяет его на одно утро.
     */
    fun nextPlan(
        context: Context,
        settings: AlarmSettings,
        now: Long = System.currentTimeMillis()
    ): Plan? {
        val store = SettingsStore(context)
        val handled = store.loadHandledDeadline()

        val oneOff = store.loadOneOff()
        if (oneOff > 0) {
            if (oneOff > now && oneOff != handled) {
                return Plan(oneOff, SleepNorm.WINDOW_MINUTES, oneOff = true)
            }
            // Разовое утро прошло — дальше обычное расписание.
            store.finishOneOff(oneOff)
        }
        if (!settings.enabled) return null

        var endMs = nextOccurrence(settings.windowEnd, now)

        // На этот срок уже прозвонили (например, разбудил по движению в 08:10 при сроке 08:30)
        // или это утро уже разбудил разовый будильник — переносим на следующие сутки.
        val finishedOneOff = store.loadFinishedOneOff()
        val sameMorningAsOneOff = finishedOneOff > 0 && endMs - finishedOneOff in 0 until SAME_MORNING_MS
        if (endMs == handled || sameMorningAsOneOff) {
            endMs = nextOccurrence(settings.windowEnd, endMs)
        }
        return Plan(endMs, settings.windowMinutes, oneOff = false)
    }

    fun cancelBackupRing(context: Context) {
        alarmManager(context).cancel(pendingIntent(context, ACTION_RING, RC_RING))
    }

    fun cancelAll(context: Context) {
        val am = alarmManager(context)
        am.cancel(pendingIntent(context, ACTION_START_MONITOR, RC_MONITOR))
        am.cancel(pendingIntent(context, ACTION_RING, RC_RING))
    }

    /**
     * Ближайшее наступление указанного времени суток строго после момента [afterMs].
     * Корректно работает через полночь.
     */
    private fun nextOccurrence(time: LocalTime, afterMs: Long): Long {
        val after = Instant.ofEpochMilli(afterMs).atZone(ZoneId.systemDefault())
        var target = after.withHour(time.hour).withMinute(time.minute).withSecond(0).withNano(0)
        if (!target.isAfter(after)) target = target.plusDays(1)
        return target.toInstant().toEpochMilli()
    }

    private fun setExact(context: Context, atMillis: Long, pi: PendingIntent) {
        val am = alarmManager(context)
        // На Android 12+ точные будильники требуют разрешения. Если его нет —
        // ставим неточный, он сработает с опозданием в несколько минут, но не упадёт.
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (canExact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    private fun alarmManager(context: Context) =
        context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
