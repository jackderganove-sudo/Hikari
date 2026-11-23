package dev.emil.hikari.core.data.cache

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase

fun androidDatabaseBuilder(context: Context): RoomDatabase.Builder<HikariDatabase> {
    val app = context.applicationContext
    return Room.databaseBuilder<HikariDatabase>(app, app.getDatabasePath("hikari-cache.db").absolutePath)
}
