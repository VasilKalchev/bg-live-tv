package io.github.vasilkalchev.bglivetv

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** The app's language: Bulgarian unless the viewer picks another in the menu, whatever the TV is set to. */
enum class AppLanguage(private val code: String, /** In the language itself. */ val label: String) {
    BULGARIAN("bg", "Български"),
    ENGLISH("en", "English");

    companion object {
        private const val PREFS = "language"
        private const val PREF_CODE = "code"

        fun current(context: Context): AppLanguage {
            val code = prefs(context).getString(PREF_CODE, null)
            return values().firstOrNull { it.code == code } ?: BULGARIAN
        }

        /** Screens that are already open keep their language until they are recreated. */
        fun set(context: Context, language: AppLanguage) =
            prefs(context).edit().putString(PREF_CODE, language.code).apply()

        /** [context] with its texts in the chosen language. */
        fun wrap(context: Context): Context = context.createConfigurationContext(
            Configuration().apply {
                fontScale = 0f // only override the language
                setLocale(Locale.forLanguageTag(current(context).code))
            }
        )

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
