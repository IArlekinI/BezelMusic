package ru.bezelmusic.wear

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlin.random.Random

class WatchActivity : Activity(), MessageClient.OnMessageReceivedListener {

    companion object {
        // ===== Настройки, которые можно менять =====

        /** Пауза между переключениями, мс. Защита от рукава и от "проскока" нескольких треков */
        const val COOLDOWN_MS = 700L

        /** true, если вправо/влево перепутаны */
        const val INVERT_DIRECTION = false

        /** Выйти, если музыка на паузе столько времени */
        const val AUTO_EXIT_PAUSED_MS = 5 * 60_000L

        /** Выйти, если про плеер ничего не известно и безель не трогали столько времени */
        const val AUTO_EXIT_UNKNOWN_MS = 30 * 60_000L

        /**
         * Через сколько экран станет черным, если ничего не трогать.
         * Часы при этом не засыпают, поэтому безель и кнопки продолжают работать.
         */
        const val DARK_AFTER_MS = 20_000L

        /** Показывать обложку трека */
        const val SHOW_COVER = true

        /** Яркость обложки от 0 до 100. Меньше - экономнее для батареи, больше - красивее */
        const val COVER_BRIGHTNESS = 50

        // ===========================================

        const val PATH_NEXT = "/media/next"
        const val PATH_PREV = "/media/prev"
        const val PATH_HELLO = "/media/hello"
        const val PATH_BYE = "/media/bye"
        const val PATH_VOLUME_UP = "/media/volume_up"
        const val PATH_VOLUME_DOWN = "/media/volume_down"
        const val PATH_STATE = "/state"
        const val PATH_COVER = "/cover"
    }

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var coverView: ImageView
    private lateinit var box: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView

    private var volumeButtons = false // удалось ли занять среднюю кнопку
    private var lastAction = 0L
    private var lastActivity = SystemClock.elapsedRealtime()
    private var playing: Boolean? = null // null - неизвестно
    private var phoneNodes: List<String> = emptyList()

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= 31)
            getSystemService(VibratorManager::class.java).defaultVibrator
        else
            @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
    }

    private val darkener = Runnable { goDark() }

    private val ticker = object : Runnable {
        override fun run() {
            // Чуть сдвигаем текст, чтобы на AMOLED не выгорал след
            box.translationX = Random.nextInt(-6, 7).toFloat()
            box.translationY = Random.nextInt(-6, 7).toFloat()
            coverView.translationX = Random.nextInt(-6, 7).toFloat()
            coverView.translationY = Random.nextInt(-6, 7).toFloat()

            val now = SystemClock.elapsedRealtime()
            if (playing == true) lastActivity = now
            val limit = when (playing) {
                true -> Long.MAX_VALUE
                false -> AUTO_EXIT_PAUSED_MS
                null -> AUTO_EXIT_UNKNOWN_MS
            }
            if (now - lastActivity > limit) {
                finish()
                return
            }
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Часы не засыпают, только пока это приложение на экране, иначе безель перестанет работать.
        // Батарею бережет черный экран, см. goDark()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(36, 36, 36, 36)
        }
        titleView = text(16f, 0xFF7A7A7A.toInt()).apply {
            maxLines = 2
            text = "Подключение..."
        }
        artistView = text(13f, 0xFF505050.toInt()).apply { maxLines = 1 }
        box.addView(titleView)
        box.addView(artistView)

        coverView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            // Чуть крупнее экрана, чтобы при сдвиге не было видно краев
            scaleX = 1.05f
            scaleY = 1.05f
            val v = COVER_BRIGHTNESS.coerceIn(0, 100) * 255 / 100
            setColorFilter(Color.rgb(v, v, v), PorterDuff.Mode.MULTIPLY)
        }
        val full = FrameLayout.LayoutParams.MATCH_PARENT
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(coverView, FrameLayout.LayoutParams(full, full))
        root.addView(box, FrameLayout.LayoutParams(full, full))
        setContentView(root)
    }

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
    }

    /** Пустые данные - обложки нет, остается черный экран */
    private fun showCover(data: ByteArray) {
        val bmp = if (SHOW_COVER && data.isNotEmpty())
            BitmapFactory.decodeByteArray(data, 0, data.size) else null
        coverView.setImageBitmap(bmp)

        // Поверх картинки текст делаем светлее и с тенью, иначе он не читается
        val onCover = bmp != null
        titleView.setTextColor(if (onCover) 0xFFE6E6E6.toInt() else 0xFF7A7A7A.toInt())
        artistView.setTextColor(if (onCover) 0xFFC4C4C4.toInt() else 0xFF505050.toInt())
        listOf(titleView, artistView).forEach {
            it.setShadowLayer(if (onCover) 8f else 0f, 0f, 0f, Color.BLACK)
        }
    }

    // ----- Черный экран для экономии батареи -----

    /** На AMOLED черные пиксели выключены и почти не тратят заряд */
    private fun goDark() {
        coverView.visibility = View.INVISIBLE
        box.visibility = View.INVISIBLE
        setBrightness(0.01f) // не 0: на части устройств ноль полностью выключает экран
    }

    /** Показать обложку и заново начать отсчет до черного экрана */
    private fun lightUp() {
        if (box.visibility != View.VISIBLE) {
            coverView.visibility = View.VISIBLE
            box.visibility = View.VISIBLE
            setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }
        handler.removeCallbacks(darkener)
        handler.postDelayed(darkener, DARK_AFTER_MS)
    }

    private fun setBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) lightUp()
        return super.dispatchTouchEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        lightUp()
        lastActivity = SystemClock.elapsedRealtime()
        Wearable.getMessageClient(this).addListener(this)
        QuickButton.onPress = { runOnUiThread { volume(PATH_VOLUME_UP) } }
        volumeButtons = QuickButton.capture(this)
        send(PATH_HELLO, quiet = true) // попросить у телефона название и обложку
        handler.postDelayed(ticker, 30_000L)
    }

    override fun onPause() {
        super.onPause()
        // Вернуть средней кнопке ее обычное действие
        QuickButton.release(this)
        QuickButton.onPress = null
        volumeButtons = false
        // Сказать телефону, что обложки больше не нужны
        if (phoneNodes.isNotEmpty()) sendToNodes(PATH_BYE, quiet = true)
        Wearable.getMessageClient(this).removeListener(this)
        handler.removeCallbacksAndMessages(null)
    }

    // ----- Безель -----

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_SCROLL &&
            ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
            val delta = ev.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta != 0f) onBezel(delta)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun onBezel(delta: Float) {
        lightUp()
        val now = SystemClock.elapsedRealtime()
        if (now - lastAction < COOLDOWN_MS) return
        lastAction = now
        lastActivity = now

        var clockwise = delta < 0
        if (INVERT_DIRECTION) clockwise = !clockwise

        if (clockwise) {
            buzz(longArrayOf(0, 40))              // одна короткая вибрация
            send(PATH_NEXT)
        } else {
            buzz(longArrayOf(0, 40, 90, 40))      // две короткие вибрации
            send(PATH_PREV)
        }
    }

    // ----- Кнопки: средняя - громче, нижняя - тише. Верхняя (Home) сворачивает сама -----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Без средней кнопки нижняя работает как обычно, иначе звук можно было бы только убавлять
        if (event.keyCode == KeyEvent.KEYCODE_BACK && volumeButtons) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                volume(PATH_VOLUME_DOWN)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun volume(path: String) {
        lightUp()
        lastActivity = SystemClock.elapsedRealtime()
        buzz(longArrayOf(0, 20))
        send(path)
    }

    private fun buzz(pattern: LongArray) {
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }

    // ----- Связь с телефоном -----

    private fun send(path: String, quiet: Boolean = false) {
        if (phoneNodes.isNotEmpty()) {
            sendToNodes(path, quiet)
            return
        }
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                phoneNodes = nodes.map { it.id }
                if (phoneNodes.isEmpty()) {
                    if (!quiet) noConnection()
                } else {
                    sendToNodes(path, quiet)
                }
            }
            .addOnFailureListener { if (!quiet) noConnection() }
    }

    private fun sendToNodes(path: String, quiet: Boolean) {
        val client = Wearable.getMessageClient(this)
        phoneNodes.forEach { id ->
            client.sendMessage(id, path, ByteArray(0)).addOnFailureListener {
                phoneNodes = emptyList()
                if (!quiet) noConnection()
            }
        }
    }

    private fun noConnection() {
        buzz(longArrayOf(0, 300))
        titleView.text = "Нет связи с телефоном"
        artistView.text = ""
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == PATH_COVER) {
            val data = event.data
            runOnUiThread { showCover(data) }
            return
        }
        if (event.path != PATH_STATE) return
        val parts = String(event.data, Charsets.UTF_8).split('\u0000')
        runOnUiThread {
            playing = when (parts.getOrNull(0)) {
                "1" -> true
                "0" -> false
                else -> null
            }
            if (playing == true) lastActivity = SystemClock.elapsedRealtime()
            titleView.text = parts.getOrNull(1).orEmpty()
            artistView.text = parts.getOrNull(2).orEmpty()
        }
    }
}
