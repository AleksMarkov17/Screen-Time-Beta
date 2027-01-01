package io.github.romanfabio.screentime.data.repo

import androidx.room.InvalidationTracker
import io.github.romanfabio.screentime.data.AppPrefs
import io.github.romanfabio.screentime.data.db.AppDatabase
import io.github.romanfabio.screentime.data.db.DailyAppOverrideEntity
import io.github.romanfabio.screentime.data.db.ExcludedAppEntity
import io.github.romanfabio.screentime.data.db.HourlyAppUsageEntity
import io.github.romanfabio.screentime.domain.AppDetailBuilder
import io.github.romanfabio.screentime.domain.AppDetailData
import io.github.romanfabio.screentime.domain.AppMeta
import io.github.romanfabio.screentime.domain.Exporter
import io.github.romanfabio.screentime.domain.IngestUseCase
import io.github.romanfabio.screentime.domain.DailyRow
import io.github.romanfabio.screentime.domain.DashboardBuilder
import io.github.romanfabio.screentime.domain.DashboardData
import io.github.romanfabio.screentime.domain.DashboardRange
import io.github.romanfabio.screentime.domain.HourlyRow
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

data class EditorApp(
    val packageName: String,
    val label: String,
    val foregroundMs: Long,
    val overrideMs: Long?,
    val excluded: Boolean,
)

class DashboardRepository(
    private val db: AppDatabase,
    private val prefs: AppPrefs,
    private val ownPackage: String,
) {
    /** Emits whenever raw aggregates or display adjustments change, and once on collection. */
    fun changes(): Flow<Unit> = merge(
        db.invalidationTracker.createFlow(
            "daily_device", "hourly_app_usage", "app_info", "daily_app_override", "excluded_app",
        ).map { },
        prefs.showHiddenAppsFlow.map { },
    )

    suspend fun loadAppDetail(packageName: String, range: DashboardRange, endDate: LocalDate): AppDetailData {
        val dao = db.usageDao()
        val start = DashboardBuilder.periodStart(range, endDate)
        val prevEnd = start.minusDays(1)
        val prevStart = DashboardBuilder.periodStart(range, prevEnd)
        val from = prevStart.toString()
        val rows = dao.hourlyForPackage(packageName, from, endDate.toString()).map(::toRow)
        val overrides = dao.overridesBetween(from, endDate.toString()).associate { it.packageName to it.foregroundMs }
        val excluded = dao.excludedPackages().toSet()
        val adjusted = applyDisplayAdjustments(rows, overrides, excluded, endDate)
        val label = dao.allAppInfo().firstOrNull { it.packageName == packageName }?.label ?: packageName
        val history = dao.earliestDailyDate()?.let(LocalDate::parse)
        return AppDetailBuilder.build(packageName, label, range, endDate, adjusted, history)
    }

    suspend fun editorApps(date: LocalDate = LocalDate.now()): List<EditorApp> {
        val dao = db.usageDao()
        val dateText = date.toString()
        val raw = dao.hourlyBetween(dateText, dateText).map(::toRow)
        val overrides = dao.overridesForDate(dateText).associate { it.packageName to it.foregroundMs }
        val excluded = dao.excludedPackages().toSet()
        val adjusted = applyDisplayAdjustments(raw, overrides, excluded, date)
        val totals = adjusted.groupBy { it.packageName }.mapValues { (_, rows) -> rows.sumOf { it.foregroundMs } }
        val info = dao.allAppInfo().associateBy { it.packageName }
        val packages = (info.keys + overrides.keys + excluded).toSet()
        return packages.map { pkg ->
            EditorApp(
                packageName = pkg,
                label = info[pkg]?.label ?: pkg,
                foregroundMs = totals[pkg] ?: 0L,
                overrideMs = overrides[pkg],
                excluded = pkg in excluded,
            )
        }.sortedWith(compareBy<EditorApp> { it.label.lowercase() }.thenBy { it.packageName })
    }

    suspend fun setDailyOverride(packageName: String, date: LocalDate, foregroundMs: Long?) {
        val dao = db.usageDao()
        if (foregroundMs == null) {
            dao.deleteDailyOverride(packageName, date.toString())
        } else {
            dao.putDailyOverride(DailyAppOverrideEntity(packageName, date.toString(), foregroundMs.coerceAtLeast(0L)))
        }
    }

    suspend fun setExcluded(packageName: String, excluded: Boolean) {
        val dao = db.usageDao()
        if (excluded) dao.addExcludedApp(ExcludedAppEntity(packageName))
        else dao.removeExcludedApp(packageName)
    }

    suspend fun exportCsv(): String {
        val dao = db.usageDao()
        val raw = dao.hourlyBetween(ALL_FROM, ALL_TO).map(::toRow)
        val adjusted = applyDisplayAdjustments(
            raw,
            dao.overridesBetween(ALL_FROM, ALL_TO).groupBy { it.date }.flatMap { (_, rows) ->
                rows.map { (it.date to it.packageName) to it.foregroundMs }
            }.toMapByPackageDate(),
            dao.excludedPackages().toSet(),
            LocalDate.now(),
        )
        return Exporter.csv(adjusted, appMeta())
    }

    suspend fun exportJson(nowMs: Long): String {
        val dao = db.usageDao()
        val daily = dao.dailyBetween(ALL_FROM, ALL_TO).map {
            DailyRow(LocalDate.parse(it.date), it.screenOnMs, it.unlockedMs, it.unlocks, it.firstPickupMs, it.lastUseMs)
        }
        val raw = dao.hourlyBetween(ALL_FROM, ALL_TO).map(::toRow)
        val overrideRows = dao.overridesBetween(ALL_FROM, ALL_TO)
        val adjusted = applyDisplayAdjustmentsByDate(raw, overrideRows, dao.excludedPackages().toSet())
        return Exporter.json(daily, adjusted, appMeta(), nowMs)
    }

    suspend fun lastSyncMs(): Long? = db.usageDao().getState(IngestUseCase.LAST_SYNC)?.toLongOrNull()

    private suspend fun appMeta(): Map<String, AppMeta> = db.usageDao().allAppInfo().associate {
        it.packageName to AppMeta(it.label, it.isSystem, it.isLauncher, it.hasLauncherIcon)
    }

    private fun toRow(it: HourlyAppUsageEntity) =
        HourlyRow(LocalDate.parse(it.date), it.hour, it.packageName, it.foregroundMs, it.opens, it.notifications)

    suspend fun load(range: DashboardRange, endDate: LocalDate): DashboardData {
        val dao = db.usageDao()
        val start = DashboardBuilder.periodStart(range, endDate)
        val prevStart = DashboardBuilder.periodStart(range, start.minusDays(1))
        val from = prevStart.toString()
        val to = endDate.toString()

        val daily = dao.dailyBetween(from, to).map {
            DailyRow(LocalDate.parse(it.date), it.screenOnMs, it.unlockedMs, it.unlocks, it.firstPickupMs, it.lastUseMs)
        }
        val rawHourly = dao.hourlyBetween(from, to).map(::toRow)
        val overrides = dao.overridesBetween(from, to)
        val hourly = applyDisplayAdjustmentsByDate(rawHourly, overrides, dao.excludedPackages().toSet())
        val apps = dao.allAppInfo().associate {
            it.packageName to AppMeta(it.label, it.isSystem, it.isLauncher, it.hasLauncherIcon)
        }
        return DashboardBuilder.build(range, endDate, daily, hourly, apps, ownPackage, prefs.showHiddenApps)
    }

    /**
     * Replaces the per-app daily total without changing opens/notifications. Existing hourly buckets are
     * scaled proportionally, so the hourly chart still sums to the same edited total. Exclusions mask
     * foreground time before any dashboard or detail builder sees the rows.
     */
    private fun applyDisplayAdjustmentsByDate(
        rows: List<HourlyRow>,
        overrides: List<DailyAppOverrideEntity>,
        excluded: Set<String>,
    ): List<HourlyRow> {
        val byDate = overrides.groupBy { it.date }
        return rows.groupBy { it.date }.toSortedMap().values.flatMap { dayRows ->
            val day = dayRows.first().date
            val dayOverrides = byDate[day.toString()].orEmpty().associate { it.packageName to it.foregroundMs }
            applyDisplayAdjustments(dayRows, dayOverrides, excluded, day)
        }
    }

    private fun applyDisplayAdjustments(
        rows: List<HourlyRow>,
        overrides: Map<String, Long>,
        excluded: Set<String>,
        date: LocalDate,
    ): List<HourlyRow> {
        val result = rows.map { row ->
            if (row.packageName in excluded) row.copy(foregroundMs = 0L) else row
        }.toMutableList()

        for ((pkg, targetRaw) in overrides) {
            if (pkg in excluded) continue
            val target = targetRaw.coerceAtLeast(0L)
            val indexes = result.indices.filter { result[it].packageName == pkg && result[it].date == date }
            if (indexes.isEmpty()) {
                if (target > 0L) {
                    result += HourlyRow(date, java.time.LocalTime.now().hour, pkg, target, 0, 0)
                }
                continue
            }
            val original = indexes.sumOf { result[it].foregroundMs.coerceAtLeast(0L) }
            if (original == 0L) {
                result[indexes.first()] = result[indexes.first()].copy(foregroundMs = target)
                indexes.drop(1).forEach { index -> result[index] = result[index].copy(foregroundMs = 0L) }
            } else {
                var assigned = 0L
                indexes.forEachIndexed { position, index ->
                    val value = if (position == indexes.lastIndex) target - assigned
                    else (target.toDouble() * result[index].foregroundMs.coerceAtLeast(0L) / original).toLong()
                    result[index] = result[index].copy(foregroundMs = value)
                    assigned += value
                }
            }
        }
        return result
    }

    private fun List<Pair<Pair<String, String>, Long>>.toMapByPackageDate(): Map<String, Long> =
        associate { (key, value) -> key.second to value }

    private companion object {
        const val ALL_FROM = "0000-00-00"
        const val ALL_TO = "9999-99-99"
    }
}
