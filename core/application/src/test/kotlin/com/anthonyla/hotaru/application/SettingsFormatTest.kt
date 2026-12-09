package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.Settings
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsFormatTest {
    @Test
    fun `library sorts keep the names already stored on devices`() {
        val stored = mapOf("Name" to LibrarySort.Name, "DateAdded" to LibrarySort.NewestAddedFirst, "ReleaseDate" to LibrarySort.NewestReleaseFirst)
        stored.forEach { (name, sort) ->
            assertEquals(sort, Json.decodeFromString(Settings.serializer(), """{"librarySort":"$name"}""").librarySort)
        }
    }
}
