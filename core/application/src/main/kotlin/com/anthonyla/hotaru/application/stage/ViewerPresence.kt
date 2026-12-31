package com.anthonyla.hotaru.application.stage

import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@Singleton
class ViewerPresence @Inject constructor(private val scope: CoroutineScope) {
    private var isHeadsetWorn = true
    private var isWindowShown = false
    private var isCinemaShown = false
    private var leaving: Job? = null

    private val _isWatching = MutableStateFlow(false)
    val isWatching: StateFlow<Boolean> = _isWatching.asStateFlow()

    fun headsetWorn(isWorn: Boolean) {
        isHeadsetWorn = isWorn
        publish()
    }

    fun windowShown(isShown: Boolean) {
        isWindowShown = isShown
        if (isShown) isHeadsetWorn = true
        publish()
    }

    fun cinemaShown(isShown: Boolean) {
        isCinemaShown = isShown
        if (isShown) isHeadsetWorn = true
        publish()
    }

    private fun publish() {
        val isSeen = isWindowShown || isCinemaShown
        if (isHeadsetWorn && !isSeen) {
            if (_isWatching.value && leaving == null)
                leaving = scope.launch {
                    delay(HAND_OFF)
                    _isWatching.value = false
                }
            return
        }
        leaving?.cancel()
        leaving = null
        _isWatching.value = isHeadsetWorn
    }

    companion object {
        val HAND_OFF = 3.seconds
    }
}
