package com.anthonyla.hotaru.domain

enum class ImageType {
    Primary,
    Backdrop,
    Thumb,
}

data class ImageRef(
    val itemId: ItemId,
    val type: ImageType,
    val tag: String,
)

data class ImageSet(
    val primary: ImageRef? = null,
    val backdrop: ImageRef? = null,
    val thumb: ImageRef? = null,
)

data class ImageSpec(val fillWidth: Int?, val fillHeight: Int?)
