package com.anthonyla.hotaru.application.stage

import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class ViewerPresence @Inject constructor() {
    private var isHeadsetWorn = true
    private var isWindowShown = false
    private var isCinemaShown = false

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
        _isWatching.value = isHeadsetWorn && (isWindowShown || isCinemaShown)
    }
}
