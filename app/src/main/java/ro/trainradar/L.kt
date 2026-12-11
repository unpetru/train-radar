package ro.trainradar

import android.app.LocaleManager
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes

/**
 * Texts outside Compose (service, notifications, widget, messages) in the app's current language.
 * English is the default (res/values), Romanian is in res/values-ro.
 */
object L {
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** Text in the app's language (Android resources follow the per-app language). */
    fun s(@StringRes id: Int, vararg args: Any): String =
        if (::app.isInitialized) app.getString(id, *args)
        else "#$id " + args.joinToString(" ") // plain JVM unit tests have no resources

}

/** App language: "system" (follow the phone), "ro" or "en". Android keeps the choice (13+). */
object AppLanguage {
    fun get(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return "system"
        val list = context.getSystemService(LocaleManager::class.java).applicationLocales
        return if (list.isEmpty) "system" else list[0].language
    }

    fun set(context: Context, lang: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            if (lang == "system") LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(lang)
    }
}

/** Light / dark: "system", "light" or "dark", kept by Android for this app (12+). */
object NightMode {
    fun apply(context: Context, theme: String) {
        context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (theme) {
                "light" -> UiModeManager.MODE_NIGHT_NO
                "dark" -> UiModeManager.MODE_NIGHT_YES
                else -> UiModeManager.MODE_NIGHT_AUTO
            }
        )
    }
}
