package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        VmEntity::class,
        IsoImageEntity::class,
        VmLogEntity::class,
        VmSnapshotEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AvrestDatabase : RoomDatabase() {
    abstract fun vmDao(): VmDao

    companion object {
        @Volatile
        private var INSTANCE: AvrestDatabase? = null

        fun getInstance(context: Context): AvrestDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AvrestDatabase::class.java,
                    "avrest_vm_database.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
