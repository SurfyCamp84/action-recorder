package com.surfy.actionrecorder.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        LectureEntity::class,
        SegmentEntity::class,
        SubjectEntity::class,
        CacheEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun lectureDao(): LectureDao
    abstract fun segmentDao(): SegmentDao
    abstract fun subjectDao(): SubjectDao
    abstract fun cacheDao(): CacheDao
}
