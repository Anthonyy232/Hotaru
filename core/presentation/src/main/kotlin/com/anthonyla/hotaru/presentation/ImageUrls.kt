package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageSpec
import jakarta.inject.Inject

class ImageUrls @Inject constructor(private val sessions: SessionManager) {
    fun url(ref: ImageRef, spec: ImageSpec): String? = sessions.active.value?.connection?.images?.url(ref, spec)
}
