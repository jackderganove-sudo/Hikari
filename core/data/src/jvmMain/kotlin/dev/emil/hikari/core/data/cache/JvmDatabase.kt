package dev.emil.hikari.core.data.cache

import androidx.room.Room
import androidx.room.RoomDatabase

fun inMemoryDatabaseBuilder(): RoomDatabase.Builder<HikariDatabase> = Room.inMemoryDatabaseBuilder<HikariDatabase>()
