package com.tranquilo.alarm.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import com.tranquilo.alarm.alarm.AlarmScheduler
import com.tranquilo.alarm.alarm.Plan
import com.tranquilo.alarm.core.SleepOnsetDetector
import com.tranquilo.alarm.service.BedtimeService
import com.tranquilo.alarm.service.SleepMonitorService
import com.tranquilo.alarm.data.AlarmSettings
import com.tranquilo.alarm.data.BedtimeResult
import com.tranquilo.alarm.data.Journal
import com.tranquilo.alarm.data.Morning
import com.tranquilo.alarm.data.NightReport
import com.tranquilo.alarm.data.SettingsStore
import com.tranquilo.alarm.data.SleepNorm
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SettingsStore(app)

    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<AlarmSettings> = _settings.asStateFlow()

    private val _report = MutableStateFlow(store.loadReport())
    val report: StateFlow<NightReport?> = _report.asStateFlow()

    private val _bedtime = MutableStateFlow(loadBedtime())
    val bedtime: StateFlow<BedtimeUi> = _bedtime.asStateFlow()

    private val journal = Journal(app)

    private val _mornings = MutableStateFlow(journal.mornings())
    val mornings: StateFlow<List<Morning>> = _mornings.asStateFlow()

    /** Ближайшее утро с будильником: обычное или «По норме сна». null — будильника нет. */
    private val _plan = MutableStateFlow(AlarmScheduler.nextPlan(app, store.load()))
    val plan: StateFlow<Plan?> = _plan.asStateFlow()

    fun refresh() {
        val settings = store.load()
        // Страховка: при каждом открытии приложения заново ставим будильник.
        // Если расписание где-то потерялось — восстановится. Заодно журнал отметит сбои.
        AlarmScheduler.schedule(getApplication<Application>(), settings)
        _settings.value = settings
        _report.value = store.loadReport()
        _bedtime.value = loadBedtime()
        _mornings.value = journal.mornings()
        _plan.value = AlarmScheduler.nextPlan(getApplication<Application>(), settings)
    }

    /** Сколько засыпаешь — для «По норме сна»: обычное по «Лёг спать» или 15 минут. */
    fun latencyForSleepNorm(): Int = _bedtime.value.typicalMin ?: SleepNorm.DEFAULT_LATENCY_MIN

    /**
     * «По норме сна»: первое нажатие заводит разовый будильник на ближайшее утро, повторное — отменяет.
     * Работает и при выключенном «Будильнике».
     */
    fun toggleSleepNorm(nowMs: Long = System.currentTimeMillis()) {
        val app = getApplication<Application>()
        if (_plan.value?.oneOff == true) {
            store.cancelOneOff()
        } else {
            store.saveOneOff(SleepNorm.deadline(nowMs, latencyForSleepNorm()))
        }
        // Датчик мог уже следить за прежним утром — останавливаем, планировщик запустит заново.
        app.stopService(Intent(app, SleepMonitorService::class.java))
        AlarmScheduler.schedule(app, _settings.value)
        _plan.value = AlarmScheduler.nextPlan(app, _settings.value)
        _mornings.value = journal.mornings()
    }

    /** «Лёг спать»: первое нажатие начинает поиск засыпания, повторное — отменяет. */
    fun toggleBedtime() {
        val app = getApplication<Application>()
        if (_bedtime.value.activeSinceMs != null) {
            store.cancelBedtime()
            BedtimeService.cancel(app)
        } else {
            store.startBedtime(System.currentTimeMillis())
            BedtimeService.start(app)
        }
        _bedtime.value = loadBedtime()
    }

    private fun loadBedtime(): BedtimeUi {
        val since = store.bedtimeActiveSince()
        // Сервис мог быть убит системой и не успеть снять отметку — считаем её устаревшей.
        val alive = since > 0 &&
            System.currentTimeMillis() - since < SleepOnsetDetector.MAX_SEARCH_MS + 10 * 60_000L
        return BedtimeUi(
            activeSinceMs = since.takeIf { alive },
            last = store.lastBedtime(),
            typicalMin = store.typicalLatencyMin(),
            nights = store.latencyHistory().size
        )
    }

    fun toggleEnabled() = update { it.copy(enabled = !it.enabled) }

    fun setWindowEnd(hour: Int, minute: Int) =
        update { it.copy(windowEndHour = hour, windowEndMinute = minute) }

    fun cycleWindowLength() = update {
        val next = when (it.windowMinutes) {
            15 -> 30
            30 -> 45
            else -> 15
        }
        it.copy(windowMinutes = next)
    }

    fun setSensitivity(value: Int) = update { it.copy(sensitivity = value.coerceIn(1, 5)) }

    fun toggleSound() = update { it.copy(soundEnabled = !it.soundEnabled) }

    private fun update(transform: (AlarmSettings) -> AlarmSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        store.save(updated)
        val app = getApplication<Application>()
        AlarmScheduler.schedule(app, updated)
        val next = AlarmScheduler.nextPlan(app, updated)
        _plan.value = next
        // Будильника больше нет, а датчик уже работает, — останавливаем и его.
        // Разовый «По норме сна» при этом остаётся: он не зависит от обычного будильника.
        if (next == null) {
            app.stopService(Intent(app, SleepMonitorService::class.java))
        }
    }
}

/**
 * Состояние «Лёг спать» для экрана: идёт ли поиск засыпания, чем закончился прошлый
 * и сколько обычно засыпаешь (медиана, когда накопилось хотя бы 3 ночи).
 */
data class BedtimeUi(
    val activeSinceMs: Long?,
    val last: BedtimeResult?,
    val typicalMin: Int?,
    val nights: Int
)
