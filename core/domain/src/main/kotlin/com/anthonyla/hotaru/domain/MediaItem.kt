package com.anthonyla.hotaru.domain

enum class ItemKind {
    Movie,
    Series,
    Season,
    Episode,
    Video,
    BoxSet,
    Playlist,
    Folder,
    CollectionFolder,
    Unknown;

    companion object {
        val playableKinds: Set<ItemKind> = setOf(Movie, Episode, Video)
        val searchKinds: Set<ItemKind> = playableKinds + setOf(Series, BoxSet)
    }
}

enum class CollectionType {
    Movies,
    TvShows,
    Playlists,
    BoxSets,
    HomeVideos,
    MusicVideos,
    Mixed;

    val isVideo: Boolean
        get() = this == Movies || this == TvShows || this == HomeVideos || this == MusicVideos

    val browseKinds: Set<ItemKind>
        get() =
            when (this) {
                Movies -> setOf(ItemKind.Movie)
                TvShows -> setOf(ItemKind.Series)
                Playlists,
                BoxSets,
                HomeVideos,
                MusicVideos,
                Mixed -> emptySet()
            }
}

data class LibraryView(
    val id: ItemId,
    val name: String,
    val collectionType: CollectionType,
)

data class Person(val name: String, val role: String?)

data class UserData(
    val isPlayed: Boolean = false,
    val isFavorite: Boolean = false,
    val resumePosition: Ticks? = null,
    val unplayedItemCount: Int? = null,
)

sealed interface MediaItem {
    val id: ItemId
    val kind: ItemKind
    val name: String
    val overview: String?
    val images: ImageSet
    val userData: UserData?
    val runtime: Ticks?
    val productionYear: Int?
    val communityRating: Float?
    val officialRating: String?
    val genres: List<String>
    val people: List<Person>
    val isFolder: Boolean

    val isPlayable: Boolean
        get() = !isFolder && kind in ItemKind.playableKinds

    val isFavorite: Boolean
        get() = userData?.isFavorite == true

    val isPlayed: Boolean
        get() = userData?.isPlayed == true
}

data class Movie(
    override val id: ItemId,
    override val name: String,
    override val overview: String? = null,
    override val images: ImageSet = ImageSet(),
    override val userData: UserData? = null,
    override val runtime: Ticks? = null,
    override val productionYear: Int? = null,
    override val communityRating: Float? = null,
    override val officialRating: String? = null,
    override val genres: List<String> = emptyList(),
    override val people: List<Person> = emptyList(),
    val taglines: List<String> = emptyList(),
    val video3DFormat: Video3DFormat? = null,
) : MediaItem {
    override val kind: ItemKind
        get() = ItemKind.Movie

    override val isFolder: Boolean
        get() = false
}

data class Series(
    override val id: ItemId,
    override val name: String,
    override val overview: String? = null,
    override val images: ImageSet = ImageSet(),
    override val userData: UserData? = null,
    override val runtime: Ticks? = null,
    override val productionYear: Int? = null,
    override val communityRating: Float? = null,
    override val officialRating: String? = null,
    override val genres: List<String> = emptyList(),
    override val people: List<Person> = emptyList(),
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
) : MediaItem {
    override val kind: ItemKind
        get() = ItemKind.Series

    override val isFolder: Boolean
        get() = true
}

data class Season(
    override val id: ItemId,
    override val name: String,
    override val overview: String? = null,
    override val images: ImageSet = ImageSet(),
    override val userData: UserData? = null,
    override val runtime: Ticks? = null,
    override val productionYear: Int? = null,
    override val communityRating: Float? = null,
    override val officialRating: String? = null,
    override val genres: List<String> = emptyList(),
    override val people: List<Person> = emptyList(),
) : MediaItem {
    override val kind: ItemKind
        get() = ItemKind.Season

    override val isFolder: Boolean
        get() = true
}

data class Episode(
    override val id: ItemId,
    override val name: String,
    override val overview: String? = null,
    override val images: ImageSet = ImageSet(),
    override val userData: UserData? = null,
    override val runtime: Ticks? = null,
    override val productionYear: Int? = null,
    override val communityRating: Float? = null,
    override val officialRating: String? = null,
    override val genres: List<String> = emptyList(),
    override val people: List<Person> = emptyList(),
    val seriesId: ItemId? = null,
    val seriesName: String? = null,
    val seasonId: ItemId? = null,
    val indexNumber: Int? = null,
    val indexNumberEnd: Int? = null,
    val parentIndexNumber: Int? = null,
) : MediaItem {
    override val kind: ItemKind
        get() = ItemKind.Episode

    override val isFolder: Boolean
        get() = false
}

data class GenericItem(
    override val id: ItemId,
    override val kind: ItemKind,
    override val name: String,
    override val overview: String? = null,
    override val images: ImageSet = ImageSet(),
    override val userData: UserData? = null,
    override val runtime: Ticks? = null,
    override val productionYear: Int? = null,
    override val communityRating: Float? = null,
    override val officialRating: String? = null,
    override val genres: List<String> = emptyList(),
    override val people: List<Person> = emptyList(),
    override val isFolder: Boolean = false,
) : MediaItem

fun MediaItem.withUserData(data: UserData): MediaItem =
    when (this) {
        is Movie -> copy(userData = data)
        is Episode -> copy(userData = data)
        is Series -> copy(userData = data)
        is Season -> copy(userData = data)
        is GenericItem -> copy(userData = data)
    }

fun List<Episode>.nextUp(): Episode? =
    firstOrNull { it.parentIndexNumber != 0 && !it.isPlayed }
        ?: firstOrNull { !it.isPlayed }
        ?: firstOrNull { it.parentIndexNumber != 0 }
        ?: firstOrNull()
