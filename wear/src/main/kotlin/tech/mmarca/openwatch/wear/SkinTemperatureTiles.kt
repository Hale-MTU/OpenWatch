package tech.mmarca.openwatch.wear

import android.content.Context
import java.time.Instant
import java.time.ZoneId

/*
 * Skin temperature as watch makers' own health apps show it on the wrist: last night's
 * variation from the wearer's own baseline ([SkinVariation]), as a tile with the last week's
 * nights and as a complication. Both show only the phone's figures ([PhoneDays]), so they work
 * on any watch whose nights the phone writes, whatever the watch's skin source.
 */

/** The variation now, from the days the phone last sent. */
internal fun Context.readSkinVariation(nowMillis: Long, zone: ZoneId): SkinVariation.Status =
    SkinVariation.status(PhoneDays(this).days.value, Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate())

/** The figure both show: the signed variation, or a dash and why there is none. */
internal fun Context.skinVariationFigure(status: SkinVariation.Status): TileFigure = when (status) {
    SkinVariation.Status.NoNight -> getString(R.string.tile_skin_no_night).let { TileFigure(TILE_NO_VALUE, it, it) }
    is SkinVariation.Status.Building -> resources.getQuantityString(R.plurals.tile_skin_building, status.nightsNeeded, status.nightsNeeded)
        .let { TileFigure(TILE_NO_VALUE, it, it) }
    is SkinVariation.Status.Delta -> {
        val value = SkinVariation.formatDelta(status.celsius, WearSettings.unitSystem(this))
        val caption = getString(R.string.tile_skin_caption)
        TileFigure(value, caption, getString(R.string.tile_skin_spoken, value))
    }
}

/** Last night's variation, and the week's nights as bars around the baseline. */
class SkinTemperatureTileService : MetricTileService() {

    /** `SkinTemperatureColor`. */
    override val accent: Int = 0xFFD98A4E.toInt()

    override val titleRes: Int = R.string.tile_skin_label

    override fun read(day: TileDay, chart: TileChart, store: MetricStore): MetricTileContent {
        val status = readSkinVariation(day.nowMillis, ZoneId.systemDefault())
        val figure = skinVariationFigure(status)
        val title = getString(titleRes)
        val week = (status as? SkinVariation.Status.Delta)?.let { delta -> chart.deltas(delta.week.map { it.second }) }
        return MetricTileContent(
            title = title,
            value = figure.value,
            caption = figure.caption,
            accent = accent,
            description = "$title: ${figure.spoken}",
            chart = week,
            detail = week?.let { getString(R.string.tile_skin_week) },
        )
    }
}

/** Last night's variation as a short text: "+0.3°", or a dash until there is one. */
class SkinTemperatureComplicationService : MetricComplicationService() {

    override val iconRes: Int = R.drawable.ic_metric_skin_temperature

    override val unitRes: Int = R.string.complication_skin_title

    override fun read(store: MetricStore, nowMillis: Long): Reading =
        skinVariationFigure(readSkinVariation(nowMillis, ZoneId.systemDefault())).let { Reading(it.value, it.spoken) }

    override fun preview(): Reading =
        SkinVariation.formatDelta(PREVIEW_DELTA, WearSettings.unitSystem(this)).let { Reading(it, getString(R.string.tile_skin_spoken, it)) }

    private companion object {
        const val PREVIEW_DELTA = 0.3
    }
}
