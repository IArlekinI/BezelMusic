package ru.bezelmusic.mobile

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.view.KeyEvent
import com.google.android.gms.wearable.Wearable
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

object MediaHelper {
    const val YANDEX_MUSIC = "ru.yandex.music"

    const val PATH_NEXT = "/media/next"
    const val PATH_PREV = "/media/prev"
    const val PATH_HELLO = "/media/hello"
    const val PATH_BYE = "/media/bye"
    const val PATH_VOLUME_UP = "/media/volume_up"
    const val PATH_VOLUME_DOWN = "/media/volume_down"
    const val PATH_STATE = "/state"
    const val PATH_COVER = "/cover"

    /** Размер обложки для часов, пикселей */
    private const val COVER_SIZE = 400

    /** Одно сообщение на часы не может быть больше примерно 100 КБ */
    private const val MAX_COVER_BYTES = 90_000

    private const val SEP = "\u0000"
    private var lastSent: String? = null
    private val worker = Executors.newSingleThreadExecutor()
    private var lastCoverHash: Int? = null // используется только внутри worker

    private val PLAYING_STATES = setOf(
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
    )

    private fun listenerComponent(ctx: Context) = ComponentName(ctx, MediaListener::class.java)

    fun hasAccess(ctx: Context): Boolean =
        ctx.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(listenerComponent(ctx))

    /** null - нет доступа к уведомлениям */
    fun sessions(ctx: Context): List<MediaController>? = try {
        ctx.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(listenerComponent(ctx))
    } catch (e: SecurityException) {
        null
    }

    /** Сначала то, что играет, потом Яндекс Музыка, потом любой плеер */
    fun pick(list: List<MediaController>): MediaController? =
        list.firstOrNull { it.playbackState?.state in PLAYING_STATES }
            ?: list.firstOrNull { it.packageName == YANDEX_MUSIC }
            ?: list.firstOrNull()

    fun next(ctx: Context) {
        val c = sessions(ctx)?.let(::pick)
        if (c != null) c.transportControls.skipToNext()
        else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    fun prev(ctx: Context) {
        val c = sessions(ctx)?.let(::pick)
        if (c != null) c.transportControls.skipToPrevious()
        else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    /** direction: AudioManager.ADJUST_RAISE или ADJUST_LOWER */
    fun volume(ctx: Context, direction: Int) {
        val c = sessions(ctx)?.let(::pick)
        if (c?.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            c.adjustVolume(direction, 0) // музыка играет на колонке по сети
            return
        }
        try {
            ctx.getSystemService(AudioManager::class.java)
                .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        } catch (_: SecurityException) {
            // телефон запретил менять громкость (например, режим "Не беспокоить")
        }
    }

    /** Запасной путь без доступа к уведомлениям: как кнопка на наушниках */
    private fun mediaKey(ctx: Context, code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun describe(ctx: Context): String {
        val list = sessions(ctx) ?: return "?${SEP}Дайте доступ к уведомлениям на телефоне$SEP"
        return describe(pick(list))
    }

    /** Формат: "1|0|?" + SEP + название + SEP + исполнитель */
    fun describe(c: MediaController?): String {
        if (c == null) return "0${SEP}Ничего не играет$SEP"
        val playing = c.playbackState?.state in PLAYING_STATES
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        return (if (playing) "1" else "0") + SEP + title + SEP + artist
    }

    fun sendState(ctx: Context, state: String, force: Boolean = false) {
        if (!isWatchOpen(ctx)) return
        if (!force && state == lastSent) return
        lastSent = state
        broadcast(ctx.applicationContext, PATH_STATE, state.toByteArray(Charsets.UTF_8))
    }

    private fun broadcast(app: Context, path: String, bytes: ByteArray) {
        Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
            val client = Wearable.getMessageClient(app)
            nodes.forEach { client.sendMessage(it.id, path, bytes) }
        }
    }

    // ----- Открыто ли приложение на часах. Если нет, ничего не шлем и бережем батарею -----

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("watch", Context.MODE_PRIVATE)

    fun setWatchOpen(ctx: Context, open: Boolean) {
        if (isWatchOpen(ctx) != open) prefs(ctx).edit().putBoolean("open", open).apply()
    }

    private fun isWatchOpen(ctx: Context) = prefs(ctx).getBoolean("open", false)

    // ----- Обложка -----

    /** Пустое сообщение означает "обложки нет" */
    fun sendCover(ctx: Context, c: MediaController?, force: Boolean = false) {
        if (!isWatchOpen(ctx)) return
        val app = ctx.applicationContext
        worker.execute {
            val bytes = try {
                loadCover(app, c)?.let(::toJpeg)
            } catch (e: Exception) {
                null
            } ?: ByteArray(0)
            val hash = bytes.contentHashCode()
            if (force || hash != lastCoverHash) {
                lastCoverHash = hash
                broadcast(app, PATH_COVER, bytes)
            }
        }
    }

    private fun loadCover(ctx: Context, c: MediaController?): Bitmap? {
        val md = c?.metadata ?: return null
        val direct = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (direct != null) return direct

        // Некоторые плееры дают не саму картинку, а ссылку на нее внутри телефона
        val uri = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI,
        ).firstNotNullOfOrNull { key ->
            md.getString(key)?.takeIf { it.startsWith("content://") }
        } ?: return null
        return ctx.contentResolver.openInputStream(Uri.parse(uri))
            ?.use { BitmapFactory.decodeStream(it) }
    }

    /** Вырезает квадрат по центру, уменьшает и сжимает */
    private fun toJpeg(source: Bitmap): ByteArray? {
        val src = source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val side = minOf(src.width, src.height)
        val square =
            Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val size = minOf(side, COVER_SIZE)
        val scaled = Bitmap.createScaledBitmap(square, size, size, true)
        for (quality in intArrayOf(80, 60, 40, 20)) {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_COVER_BYTES) return out.toByteArray()
        }
        return null
    }
}
