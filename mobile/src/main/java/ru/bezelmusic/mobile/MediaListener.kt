package ru.bezelmusic.mobile

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService

/**
 * Работает, когда включен доступ к уведомлениям.
 * Следит за плеером и отправляет на часы обложку, название трека и "играет/пауза".
 */
class MediaListener : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var current: MediaController? = null

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = push()
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            push()
            pushCover()
        }
        override fun onSessionDestroyed() {
            current = null
            push()
            pushCover()
        }
    }

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> rebind(list ?: emptyList()) }

    override fun onListenerConnected() {
        val msm = getSystemService(MediaSessionManager::class.java)
        val cn = ComponentName(this, MediaListener::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, cn, handler)
            rebind(msm.getActiveSessions(cn))
        } catch (_: SecurityException) {
        }
    }

    override fun onListenerDisconnected() {
        getSystemService(MediaSessionManager::class.java)
            .removeOnActiveSessionsChangedListener(sessionsListener)
        current?.unregisterCallback(callback)
        current = null
    }

    private fun rebind(list: List<MediaController>) {
        val c = MediaHelper.pick(list)
        if (c?.sessionToken != current?.sessionToken) {
            current?.unregisterCallback(callback)
            current = c
            c?.registerCallback(callback, handler)
        }
        push()
        pushCover()
    }

    private fun push() = MediaHelper.sendState(this, MediaHelper.describe(current))

    private fun pushCover() = MediaHelper.sendCover(this, current)
}
