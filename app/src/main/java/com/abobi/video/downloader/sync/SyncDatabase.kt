package com.abobi.video.downloader.sync

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Fonte de verdade da fila de envio. Fica num banco próprio (`sync_queue.db`), separado do
 * banco do app, para não exigir migração do histórico existente. Gravação em WAL: cada
 * mudança de estado é uma transação confirmada antes do passo seguinte.
 */
@Entity(
    tableName = "sync_items",
    indices = [Index(value = ["localPath"], unique = true), Index(value = ["state"])],
)
data class SyncItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Caminho absoluto ou URI `content://` do arquivo no celular. */
    val localPath: String,
    val fileName: String,
    /** Nome a gravar no servidor (já sanitizado, eventualmente com sufixo de conflito). */
    val remoteName: String,
    /** [SyncCategory.serverName]. */
    val category: String,
    val sizeBytes: Long,
    val mtimeMs: Long,
    val state: String = SyncState.PENDING,
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0,
    val leaseUntil: Long = 0,
    val lastError: String? = null,
    val lastHttp: Int = 0,
    val localSha256: String? = null,
    val serverSha256: String? = null,
    val serverRel: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val verifiedAt: Long = 0,
    val localDeletedAt: Long = 0,
)

/** Pedido de download ainda não concluído. Sobrevive a app fechado e celular reiniciado. */
@Entity(tableName = "download_requests")
data class DownloadRequest(
    @PrimaryKey val id: String,
    val position: Long,
    /** Item da fila em JSON. */
    val payload: String,
)

@Dao
interface DownloadRequestDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun save(requests: List<DownloadRequest>)

    @Query("SELECT * FROM download_requests ORDER BY position")
    fun all(): List<DownloadRequest>

    @Query("DELETE FROM download_requests WHERE id = :id")
    fun delete(id: String)
}

@Dao
abstract class SyncDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIgnore(item: SyncItem): Long

    @Update
    abstract suspend fun update(item: SyncItem)

    @Query("SELECT * FROM sync_items WHERE id = :id")
    abstract suspend fun get(id: Long): SyncItem?

    @Query("SELECT * FROM sync_items WHERE localPath = :path")
    abstract suspend fun getByPath(path: String): SyncItem?

    @Query("SELECT * FROM sync_items ORDER BY updatedAt DESC LIMIT :limit")
    abstract suspend fun recent(limit: Int): List<SyncItem>

    @Query("SELECT state, COUNT(*) AS n FROM sync_items GROUP BY state")
    abstract suspend fun countsByState(): List<StateCount>

    /** Primeiro item pronto: PENDING vencido, UPLOADING com lease expirado ou VERIFIED. */
    @Query(
        """SELECT * FROM sync_items
           WHERE (state = 'PENDING' AND nextAttemptAt <= :now)
              OR (state = 'UPLOADING' AND leaseUntil <= :now)
              OR (state = 'VERIFIED' AND nextAttemptAt <= :now)
           ORDER BY CASE state WHEN 'VERIFIED' THEN 0 ELSE 1 END, createdAt ASC
           LIMIT 1"""
    )
    abstract suspend fun nextReady(now: Long): SyncItem?

    @Query(
        """SELECT MIN(nextAttemptAt) FROM sync_items WHERE state = 'PENDING' AND nextAttemptAt > :now"""
    )
    abstract suspend fun earliestFutureAttempt(now: Long): Long?

    @Query("SELECT COUNT(*) FROM sync_items WHERE state IN ('PENDING','UPLOADING','VERIFIED')")
    abstract suspend fun activeCount(): Int

    @Query("UPDATE sync_items SET state = 'PENDING', nextAttemptAt = 0, attempts = 0, lastError = NULL, updatedAt = :now WHERE state IN (:states)")
    abstract suspend fun requeueStates(states: List<String>, now: Long): Int

    /** Chamado na partida do processo: nenhum envio sobrevive a ela, então todo UPLOADING é interrompido. */
    @Query("UPDATE sync_items SET state = 'PENDING', leaseUntil = 0, nextAttemptAt = 0, updatedAt = :now WHERE state = 'UPLOADING'")
    abstract suspend fun recoverInterrupted(now: Long): Int

    @Query("DELETE FROM sync_items WHERE state = 'DONE' AND localDeletedAt > 0 AND localDeletedAt < :before")
    abstract suspend fun purgeDoneBefore(before: Long): Int

    @Transaction
    open suspend fun claimNext(now: Long, leaseMs: Long): SyncItem? {
        val next = nextReady(now) ?: return null
        if (next.state == SyncState.VERIFIED) return next
        val claimed = next.copy(state = SyncState.UPLOADING, leaseUntil = now + leaseMs, updatedAt = now)
        update(claimed)
        return claimed
    }
}

data class StateCount(val state: String, val n: Int)

@Database(entities = [SyncItem::class, DownloadRequest::class], version = 2, exportSchema = true)
abstract class SyncDatabase : RoomDatabase() {
    abstract fun dao(): SyncDao
    abstract fun requests(): DownloadRequestDao

    companion object {
        /** Acrescenta a fila de downloads sem tocar na fila de envio existente. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `download_requests` (`id` TEXT NOT NULL, `position` INTEGER NOT NULL, `payload` TEXT NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        @Volatile
        private var instance: SyncDatabase? = null

        fun get(context: Context): SyncDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                SyncDatabase::class.java,
                "sync_queue.db",
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
