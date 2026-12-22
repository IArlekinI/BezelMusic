package ru.bezelmusic.wear

import android.Manifest
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import android.util.Log

/**
 * Средняя кнопка (Quick button).
 *
 * Обычным приложениям Samsung ее нажатия не передает. Вместо этого часы запускают сервис,
 * записанный в системной настройке setting_action_button_press. Пока приложение на экране,
 * подставляем туда свой сервис, а при выходе возвращаем то, что было.
 *
 * Нужно один раз выдать разрешение с компьютера, команда есть в README.md.
 */
object QuickButton {
    private const val TAG = "BezelMusic"
    private const val KEY = "setting_action_button_press"
    private const val PREFS = "quick_button"
    private const val SAVED = "original"

    /** Не null, только пока приложение на экране */
    @Volatile
    var onPress: (() -> Unit)? = null

    private fun ours(ctx: Context) =
        ComponentName(ctx, QuickButtonService::class.java).flattenToString()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /** true, если средняя кнопка теперь наша */
    fun capture(ctx: Context): Boolean {
        if (!hasPermission(ctx)) return false
        return try {
            val resolver = ctx.contentResolver
            val current = Settings.Global.getString(resolver, KEY)
            if (current != ours(ctx)) {
                // commit, а не apply: исходное значение должно быть записано до подмены
                prefs(ctx).edit().putString(SAVED, current).commit()
                Settings.Global.putString(resolver, KEY, ours(ctx))
            }
            Settings.Global.getString(resolver, KEY) == ours(ctx)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не удалось занять среднюю кнопку", e)
            false
        }
    }

    fun release(ctx: Context) {
        if (!hasPermission(ctx)) return
        try {
            val resolver = ctx.contentResolver
            if (Settings.Global.getString(resolver, KEY) == ours(ctx)) {
                Settings.Global.putString(resolver, KEY, original(ctx))
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не удалось вернуть среднюю кнопку", e)
        }
    }

    fun original(ctx: Context): String? = prefs(ctx).getString(SAVED, null)
}

/** Часы запускают этот сервис на каждое событие средней кнопки */
class QuickButtonService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val press = QuickButton.onPress
        if (press != null) {
            // 0 - кнопку нажали. Остальное (отпустили, долгое нажатие) не нужно
            if (intent?.getIntExtra("ACTION_KEY_EVENT", -1) == 0) press()
        } else if (intent != null) {
            // Приложение закрылось аварийно и не вернуло кнопку: возвращаем сейчас
            // и передаем нажатие туда, куда оно должно было попасть
            QuickButton.release(this)
            val target = QuickButton.original(this)?.let(ComponentName::unflattenFromString)
            if (target != null) {
                try {
                    startService(Intent(intent).setComponent(target))
                } catch (e: RuntimeException) {
                    Log.w("BezelMusic", "Не удалось передать нажатие", e)
                }
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
