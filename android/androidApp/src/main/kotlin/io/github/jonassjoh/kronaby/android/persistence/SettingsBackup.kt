package io.github.jonassjoh.kronaby.android.persistence

import android.content.Context
import io.github.jonassjoh.kronaby.android.automation.AutomationPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Export/import of every setting this app keeps (all SharedPreferences files), as one JSON document.
 * Includes saved watches, assignments, module settings, webhook URLs, MQTT logins and the automation token, so the
 * file is sensitive. Caches (command maps) are not included; they are rebuilt on the next connection.
 */
object SettingsBackup {
    /** [automationHeldOff]: the file has Automation on, and the import left it off for the user to switch on. */
    class Imported(val files: Int, val automationHeldOff: Boolean)

    private const val FORMAT = "kronaby-unofficial-settings"
    private const val VERSION = 1

    fun export(context: Context): String {
        val files = JSONObject()
        for (name in preferenceFiles(context)) {
            val entries = JSONObject()
            context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                val typed = when (value) {
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value)
                    is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                    else -> null
                }
                if (typed != null) entries.put(key, typed)
            }
            files.put(name, entries)
        }
        return JSONObject().put("format", FORMAT).put("version", VERSION).put("preferences", files).toString(2)
    }

    /**
     * Replaces all settings with the file's content, except that it never switches Automation on (see
     * [AutomationPreferences.importable]).
     */
    fun import(context: Context, text: String): Imported {
        val root = JSONObject(text)
        require(root.optString("format") == FORMAT) { "Not a Kronaby Unofficial settings file" }
        require(root.optInt("version") in 1..VERSION) { "Unsupported settings version" }
        val files = root.getJSONObject("preferences")
        // Validate everything before touching the current settings.
        val parsed = files.keys().asSequence().associateWith { name ->
            require(name.matches(Regex("[A-Za-z0-9._-]{1,120}"))) { "Invalid preference file name" }
            val entries = files.getJSONObject(name)
            entries.keys().asSequence().associateWith { key ->
                val typed = entries.getJSONObject(key)
                val value = typed.get("v")
                when (typed.getString("t")) {
                    "b" -> value as Boolean

                    "i" -> (value as Number).toInt()

                    "l" -> (value as Number).toLong()

                    "f" -> (value as Number).toFloat()

                    "s" -> value as String

                    "set" -> (value as JSONArray).let { array ->
                        (0 until array.length()).map(array::getString).toSet()
                    }

                    else -> error("Unknown value type")
                }
            }
        }
        val automation = parsed[AutomationPreferences.FILE]
        val automationStored = automation?.let { imported ->
            val current = context.getSharedPreferences(AutomationPreferences.FILE, Context.MODE_PRIVATE).all
            AutomationPreferences.importable(imported, current)
        }
        val stored = if (automationStored == null) parsed else parsed + (AutomationPreferences.FILE to automationStored)

        for (name in preferenceFiles(context) - stored.keys) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        stored.forEach { (name, entries) ->
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            entries.forEach { (key, value) ->
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value as Set<String>)
                }
            }
            check(editor.commit()) { "Could not write $name" }
        }
        return Imported(stored.size, automationHeldOff = automationStored != automation)
    }

    private fun preferenceFiles(context: Context): Set<String> =
        File(context.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty()
            .map { it.name }.filter { it.endsWith(".xml") }.map { it.removeSuffix(".xml") }
            .filterNot { it.startsWith("WebView") || it.startsWith("androidx.") }
            .toSet()
}
