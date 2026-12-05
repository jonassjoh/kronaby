package io.github.jonassjoh.kronaby.android.persistence

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** Android preference interfaces are proxied so this test needs no device or mocking library. */
internal class TestPreferences {
    val values = mutableMapOf<String, Any?>()
    var edits = 0
    var applies = 0
    var commits = 0
    var failCommit = false
    val instance = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
    ) { _, method, arguments ->
        val args = arguments.orEmpty()
        when (method.name) {
            "edit" -> {
                edits++
                editor()
            }

            "contains" -> values.containsKey(args[0])

            "getAll" -> values.toMap()

            "getString", "getStringSet", "getBoolean", "getInt" -> values[args[0]] ?: args[1]

            else -> error("Unexpected preference operation: ${method.name}")
        }
    } as SharedPreferences

    private fun editor(): SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        var clear = false
        return Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, arguments ->
            val args = arguments.orEmpty()
            when (method.name) {
                "clear" -> {
                    clear = true
                    proxy
                }

                "putStringSet", "putString", "putBoolean", "putInt" -> {
                    pending[args[0] as String] = args[1]
                    proxy
                }

                "remove" -> {
                    pending[args[0] as String] = null
                    proxy
                }

                "apply", "commit" -> {
                    if (method.name == "commit" && failCommit) return@newProxyInstance false
                    if (clear) values.clear()
                    pending.forEach { (key, value) ->
                        if (value ==
                            null
                        ) {
                            values.remove(key)
                        } else {
                            values[key] = value
                        }
                    }
                    if (method.name == "commit") {
                        commits++
                        true
                    } else {
                        applies++
                        null
                    }
                }

                else -> error("Unexpected editor operation: ${method.name}")
            }
        } as SharedPreferences.Editor
    }
}
