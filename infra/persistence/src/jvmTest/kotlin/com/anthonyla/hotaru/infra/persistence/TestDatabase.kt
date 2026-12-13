package com.anthonyla.hotaru.infra.persistence

import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

internal fun openDatabase(builder: RoomDatabase.Builder<HotaruDatabase>): HotaruDatabase =
    builder.setDriver(BundledSQLiteDriver()).build()
