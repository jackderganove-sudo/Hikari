package dev.emil.hikari.core.data.cache

import androidx.room.Room
import androidx.room.RoomDatabase

/** Room builder for iOS; [directory] comes from [dev.emil.hikari.core.data.platform.IosPaths.appSupport]. */
fun iosDatabaseBuilder(directory: String): RoomDatabase.Builder<HikariDatabase> =
    Room.databaseBuilder<HikariDatabase>(name = "$directory/hikari-cache.db")
