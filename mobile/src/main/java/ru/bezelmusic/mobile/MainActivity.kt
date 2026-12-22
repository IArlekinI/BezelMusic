package ru.bezelmusic.mobile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Экран на телефоне нужен только один раз: чтобы выдать доступ к уведомлениям */
class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
        }
        layout.addView(TextView(this).apply {
            text = "Безель музыка"
            textSize = 26f
        })
        status = TextView(this).apply {
            textSize = 17f
            setPadding(0, pad, 0, pad)
        }
        layout.addView(status)
        layout.addView(Button(this).apply {
            text = "Открыть доступ к уведомлениям"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        })
        layout.addView(TextView(this).apply {
            textSize = 14f
            setPadding(0, pad, 0, 0)
            text = "Доступ нужен, чтобы управлять именно Яндекс Музыкой и показывать " +
                "название трека на часах. Сами уведомления приложение не читает и никуда не отправляет.\n\n" +
                "После этого приложение на телефоне можно закрыть: часы будут будить его сами."
        })
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        status.text = if (MediaHelper.hasAccess(this))
            "Доступ есть. Все готово."
        else
            "Нет доступа к уведомлениям. Переключение может работать и так, " +
                "но на часах не будет названия трека."
    }
}
