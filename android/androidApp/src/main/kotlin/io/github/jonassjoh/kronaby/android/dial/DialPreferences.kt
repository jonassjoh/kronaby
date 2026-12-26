package io.github.jonassjoh.kronaby.android.dial

import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.dial.DialAccess
import io.github.jonassjoh.kronaby.core.dial.DialConfiguration
import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.RainPeriod
import io.github.jonassjoh.kronaby.core.dial.TemperatureScale
import io.github.jonassjoh.kronaby.core.dial.TemperatureUnit
import io.github.jonassjoh.kronaby.core.dial.UvPeriod
import io.github.jonassjoh.kronaby.core.dial.WatchFaceMode
import java.time.ZoneId

internal object DialSettingsCodec {
    fun encode(value: DialSettings): String = listOf(
        value.content.name,
        value.zone,
        value.homeTime,
        value.homeZone,
        value.feelsLike,
        value.unit.name,
        value.scale.name,
        value.rainPeriod.name,
        value.uvPeriod.name,
        value.twentyFourHour,
        // "|" separates the fields; control characters would break the lines a watch profile is saved in.
        value.haEntity.filter { it != '|' && it >= ' ' },
        value.haMin,
        value.haMax,
    ).joinToString("|")

    fun decode(text: String): DialSettings? = runCatching {
        val parts = text.split('|')
        require(parts.size in 8..13)
        DialSettings(
            DialContent.valueOf(parts[0]),
            ZoneId.of(parts[1]).id,
            parts[2].toBooleanStrict(),
            ZoneId.of(parts[3]).id,
            parts[4].toBooleanStrict(),
            TemperatureUnit.valueOf(parts[5]),
            TemperatureScale.valueOf(parts[6]),
            RainPeriod.valueOf(parts[7]),
            parts.getOrNull(8)?.let(UvPeriod::valueOf) ?: UvPeriod.CURRENT_HOUR,
            parts.getOrNull(9)?.toBooleanStrict() ?: false,
            parts.getOrNull(10).orEmpty(),
            parts.getOrNull(11)?.toIntOrNull() ?: 0,
            parts.getOrNull(12)?.toIntOrNull() ?: 100,
        )
    }.getOrNull()
}

internal class DialPreferences(private val store: ModulePreferences) {
    fun load(): DialConfiguration {
        val zone = ZoneId.systemDefault().id
        val dials = (0..2).map { DialSettingsCodec.decode(store.string("dial.$it")) }
        val selectedZone = runCatching { ZoneId.of(store.string("dial.timezone", zone)).id }.getOrDefault(zone)
        return DialConfiguration(
            configured = store.boolean("dial.configured") && dials.all { it != null },
            followPhone = store.boolean("dial.follow_phone", true),
            restoreSetsTime = store.boolean("dial.restore_time", true),
            timeZone = selectedZone,
            dials = dials.map { it ?: DialSettings(zone = zone, homeZone = zone) },
            mode = mode(),
            access = DialAccess.entries.firstOrNull { it.name == store.string(ACCESS) } ?: DialAccess.ALL,
        )
    }

    fun save(value: DialConfiguration) = store.edit(
        durable = true,
        write = ModuleConfiguration { writer ->
            writer.boolean("dial.configured", value.configured)
            writer.boolean("dial.follow_phone", value.followPhone)
            writer.boolean("dial.restore_time", value.restoreSetsTime)
            writer.string(MODE, value.mode.name)
            writer.string("dial.timezone", value.timeZone)
            writer.string(ACCESS, value.access.name)
            value.dials.forEachIndexed { index, dial -> writer.string("dial.$index", DialSettingsCodec.encode(dial)) }
        },
    )

    /**
     * Migrates the old "Control time and dials" switch: on → Managed, off → Off. A watch without a saved face
     * starts in Restore only. The old key is left in place but no longer read once a mode is saved.
     */
    private fun mode(): WatchFaceMode {
        WatchFaceMode.entries.firstOrNull { it.name == store.string(MODE) }?.let { return it }
        if (!store.boolean("dial.configured")) return WatchFaceMode.RESTORE_ONLY
        return if (store.boolean(LEGACY_CONTROLLED, true)) WatchFaceMode.MANAGED else WatchFaceMode.OFF
    }

    fun location(): WeatherLocation? = runCatching {
        val latitude = store.string("dial.weather.latitude").toDouble()
        val longitude = store.string("dial.weather.longitude").toDouble()
        WeatherLocation(store.string("dial.weather.name"), latitude, longitude, store.string("dial.weather.zone"))
    }.getOrNull()

    fun saveLocation(location: WeatherLocation) = store.edit(
        durable = true,
        write = ModuleConfiguration { writer ->
            writer.string("dial.weather.name", location.name)
            writer.string("dial.weather.latitude", location.latitude.toString())
            writer.string("dial.weather.longitude", location.longitude.toString())
            writer.string("dial.weather.zone", location.zone)
        },
    )

    /** The face last written to this watch, for the home-screen preview. A display cache, not a setting. */
    fun shown(): ShownFace? = ShownFaceCodec.decode(store.string(SHOWN))

    fun saveShown(value: ShownFace) = store.edit(
        write = ModuleConfiguration { writer -> writer.string(SHOWN, ShownFaceCodec.encode(value)) },
    )

    /**
     * Whether a temporary face or main hands of this app may be on the watch without their restore. Saved durably
     * before such a display's first write, like the tally's marker; cleared lazily, which at worst repeats a restore.
     */
    fun displayPending(): Boolean = store.boolean(DISPLAY_PENDING)

    fun saveDisplayPending(pending: Boolean) = store.edit(
        durable = pending,
        write = ModuleConfiguration { writer -> writer.boolean(DISPLAY_PENDING, pending) },
    )

    private companion object {
        const val ACCESS = "dial.access"
        const val MODE = "dial.mode"
        const val LEGACY_CONTROLLED = "dial.controlled"
        const val SHOWN = "dial.shown"

        // Under the shown face's key: it describes this watch, so copying another watch's settings keeps it too.
        const val DISPLAY_PENDING = "dial.shown.pending"
    }
}
