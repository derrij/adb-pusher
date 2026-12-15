package com.adbpusher.app

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.StringRes

/**
 * Доступ к локализованным строкам для слоёв без Context (adb/, net/).
 *
 * Контекст обновляет MainActivity в onCreate: берётся конфигурация Activity,
 * потому что на Android < 13 язык приложения (AppCompat per-app locales)
 * применяется только к Activity, а не к Application.
 */
// Контекст создаётся из applicationContext — Activity не удерживается.
@SuppressLint("StaticFieldLeak")
object L10n {
    @Volatile
    private var context: Context? = null

    fun update(activity: Context) {
        context = activity.applicationContext.createConfigurationContext(activity.resources.configuration)
    }

    fun str(@StringRes id: Int, vararg args: Any): String {
        val ctx = context ?: error("L10n is not initialized")
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }
}
