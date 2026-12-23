package com.scout.notifier.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        WatcherEntity::class,
        AlertEntity::class,
        SeenItemEntity::class,
        CheckLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class ScoutDatabase : RoomDatabase() {

    abstract fun watcherDao(): WatcherDao
    abstract fun alertDao(): AlertDao
    abstract fun seenItemDao(): SeenItemDao
    abstract fun checkLogDao(): CheckLogDao

    companion object {
        private const val DB_NAME = "scout_notifier.db"

        @Volatile
        private var INSTANCE: ScoutDatabase? = null

        fun getInstance(context: Context): ScoutDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ScoutDatabase::class.java,
                    DB_NAME
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
