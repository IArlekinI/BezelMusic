package ru.bezelmusic.mobile

import android.media.AudioManager
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Система сама запускает этот сервис, когда часы присылают команду */
class PhoneMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        MediaHelper.setWatchOpen(this, event.path != MediaHelper.PATH_BYE)
        when (event.path) {
            MediaHelper.PATH_NEXT -> MediaHelper.next(this)
            MediaHelper.PATH_PREV -> MediaHelper.prev(this)
            MediaHelper.PATH_VOLUME_UP -> MediaHelper.volume(this, AudioManager.ADJUST_RAISE)
            MediaHelper.PATH_VOLUME_DOWN -> MediaHelper.volume(this, AudioManager.ADJUST_LOWER)
            MediaHelper.PATH_HELLO -> {
                MediaHelper.sendState(this, MediaHelper.describe(this), force = true)
                val player = MediaHelper.sessions(this)?.let(MediaHelper::pick)
                MediaHelper.sendCover(this, player, force = true)
            }
        }
    }
}
