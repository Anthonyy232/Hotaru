package com.anthonyla.hotaru.domain

enum class ImageType { Primary, Backdrop, Thumb }

/** The tag is part of the cache key: a new tag means new bytes. */
data class ImageRef(
    val itemId: ItemId,
    val type: ImageType,
    val tag: String,
)

data class ImageSet(
    val primary: ImageRef? = null,
    /** The item's own, else its parent's (e.g. the series backdrop for an episode). */
    val backdrop: ImageRef? = null,
    /** The item's own, else its parent's or its series'. */
    val thumb: ImageRef? = null,
)

/** Pixels; the server never upscales past the source. */
data class ImageSpec(val fillWidth: Int?, val fillHeight: Int?)
