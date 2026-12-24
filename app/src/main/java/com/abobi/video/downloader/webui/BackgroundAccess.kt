package com.abobi.video.downloader.webui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Liberações para a fila andar com o app fechado. A economia de bateria vale para todo Android;
 * a Xiaomi (MIUI/HyperOS) ainda exige "Início automático", que não tem consulta pública: por
 * isso só é pedido uma vez.
 */
object BackgroundAccess {
    private const val PREFS = "background_access"
    private const val AUTOSTART_SHOWN = "autostart_shown"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isXiaomi(manufacturer: String?): Boolean =
        manufacturer.orEmpty().lowercase() in setOf("xiaomi", "redmi", "poco")

    fun next(batteryFree: Boolean, xiaomi: Boolean, autostartShown: Boolean): String = when {
        !batteryFree -> "battery"
        xiaomi && !autostartShown -> "autostart"
        else -> ""
    }

    fun pending(context: Context): String = next(
        batteryFree = context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) ?: true,
        xiaomi = isXiaomi(Build.MANUFACTURER),
        autostartShown = prefs(context).getBoolean(AUTOSTART_SHOWN, false),
    )

    @SuppressLint("BatteryLife")
    fun request(activity: Activity) {
        val app = Uri.parse("package:${activity.packageName}")
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        val options = when (pending(activity)) {
            "battery" -> listOf(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                details,
            )
            "autostart" -> {
                prefs(activity).edit().putBoolean(AUTOSTART_SHOWN, true).apply()
                listOf(
                    Intent().setComponent(
                        ComponentName(
                            "com.miui.securitycenter",
                            "com.miui.permcenter.autostart.AutoStartManagementActivity",
                        ),
                    ),
                    details,
                )
            }
            else -> return
        }
        options.firstOrNull { runCatching { activity.startActivity(it) }.isSuccess }
    }
}
