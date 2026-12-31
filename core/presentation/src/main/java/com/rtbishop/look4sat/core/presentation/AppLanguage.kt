package com.rtbishop.look4sat.core.presentation

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

object AppLanguage {
    private const val KEY = "app_language"

    fun selected(context: Context): String = if (Build.VERSION.SDK_INT >= 33) {
        requireNotNull(context.getSystemService(LocaleManager::class.java)).applicationLocales.toLanguageTags().substringBefore(',')
    } else {
        context.getSharedPreferences(KEY, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
    }

    fun select(activity: Activity, tag: String) {
        if (selected(activity) == tag) return
        if (Build.VERSION.SDK_INT >= 33) {
            requireNotNull(activity.getSystemService(LocaleManager::class.java)).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences(KEY, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
            applyLegacy(activity.applicationContext)
            activity.recreate()
        }
    }

    // Older Android versions do not propagate activity overrides to services and notifications.
    @Suppress("DEPRECATION")
    fun applyLegacy(context: Context) {
        if (Build.VERSION.SDK_INT >= 33) return
        val tag = selected(context)
        val locales = if (tag.isEmpty()) Resources.getSystem().configuration.locales else LocaleList.forLanguageTags(tag)
        val resources = context.resources
        if (resources.configuration.locales != locales) {
            resources.updateConfiguration(Configuration(resources.configuration).apply { setLocales(locales) }, resources.displayMetrics)
        }
        LocaleList.setDefault(locales)
    }

    fun activityContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = selected(base)
        if (tag.isEmpty()) return base
        return base.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(tag)) })
    }
}
