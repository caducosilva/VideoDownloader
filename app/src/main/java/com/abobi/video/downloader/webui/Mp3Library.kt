package com.abobi.video.downloader.webui

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

internal class Mp3Library(context: Context) :
    SQLiteOpenHelper(context, "downloads.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE mp3 (source TEXT PRIMARY KEY, path TEXT NOT NULL UNIQUE, bytes INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun existing(key: String): File? = readableDatabase.rawQuery(
        "SELECT path,bytes FROM mp3 WHERE source=?", arrayOf(key)
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        File(cursor.getString(0)).takeIf {
            it.isFile && it.extension.equals("mp3", true) && it.length() > 0 && it.length() == cursor.getLong(1)
        }
    }

    fun record(key: String, file: File) {
        require(file.isFile && file.extension.equals("mp3", true) && file.length() > 0)
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO mp3(source,path,bytes) VALUES(?,?,?)",
            arrayOf<Any>(key, file.absolutePath, file.length())
        )
    }
}
