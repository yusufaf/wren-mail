package dev.yusufaf.wren.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** Cached inbox envelope; [position] preserves server order (newest first). */
@Entity(tableName = "envelopes")
data class CachedEnvelope(
    @PrimaryKey val uid: String,
    val sender: String,
    val subject: String,
    val date: String,
    val unread: Boolean,
    val flagged: Boolean,
    val position: Int,
)

/**
 * A triage action waiting to reach the server. Applied optimistically to the
 * cache when created; removed once the IMAP operation succeeds. [value] is the
 * target state for the flag ops, unused for ARCHIVE/DELETE. [notBeforeMs] holds
 * an ARCHIVE op out of [PendingOpDao.due] until its undo window closes; zero
 * for every other op type, meaning "due immediately". [attempts] counts the
 * times the server rejected the op; at [MAX_ATTEMPTS] it is parked: never sent
 * again, and kept only so the UI can say the action failed.
 */
@Entity(tableName = "pending_ops")
data class PendingOp(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uid: String,
    val type: String,
    val value: Boolean = false,
    val notBeforeMs: Long = 0,
    val attempts: Int = 0,
) {
    val isParked: Boolean get() = attempts >= MAX_ATTEMPTS

    /**
     * Whether queueing this op makes [earlier], a queued op for the same
     * message, pointless. Flag changes survive an archive or delete, so the
     * message arrives in the other folder with them.
     */
    fun supersedes(earlier: PendingOp): Boolean =
        type == earlier.type || (leavesInbox && earlier.leavesInbox)

    private val leavesInbox: Boolean get() = type == ARCHIVE || type == DELETE

    companion object {
        const val MAX_ATTEMPTS = 3

        const val ARCHIVE = "archive"
        const val DELETE = "delete"
        const val SET_FLAGGED = "set_flagged"
        const val SET_SEEN = "set_seen"
    }
}

@Dao
interface InboxDao {
    @Query("SELECT * FROM envelopes ORDER BY position")
    fun envelopes(): Flow<List<CachedEnvelope>>

    @Transaction
    suspend fun replaceAll(items: List<CachedEnvelope>) {
        clear()
        insertAll(items)
    }

    @Query("DELETE FROM envelopes")
    suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<CachedEnvelope>)

    @Query("UPDATE envelopes SET unread = :unread WHERE uid = :uid")
    suspend fun setUnread(uid: String, unread: Boolean)

    @Query("UPDATE envelopes SET flagged = :flagged WHERE uid = :uid")
    suspend fun setFlagged(uid: String, flagged: Boolean)

    @Query("DELETE FROM envelopes WHERE uid = :uid")
    suspend fun remove(uid: String)
}

@Dao
interface PendingOpDao {
    /** Ops ready to send now — excludes parked ops and an ARCHIVE still inside its undo window. */
    @Query(
        "SELECT * FROM pending_ops WHERE notBeforeMs <= :now " +
            "AND attempts < ${PendingOp.MAX_ATTEMPTS} ORDER BY id",
    )
    suspend fun due(now: Long): List<PendingOp>

    @Query("SELECT * FROM pending_ops WHERE attempts >= ${PendingOp.MAX_ATTEMPTS} ORDER BY id")
    fun parked(): Flow<List<PendingOp>>

    @Query("SELECT * FROM pending_ops WHERE uid = :uid ORDER BY id")
    suspend fun forUid(uid: String): List<PendingOp>

    @Query("UPDATE pending_ops SET attempts = attempts + 1 WHERE id = :id")
    suspend fun recordRejection(id: Long)

    @Insert
    suspend fun insert(op: PendingOp)

    @Query("DELETE FROM pending_ops WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM pending_ops WHERE uid = :uid")
    suspend fun deleteByUid(uid: String)

    @Query("DELETE FROM pending_ops")
    suspend fun clear()
}

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending_ops ADD COLUMN notBeforeMs INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE pending_ops ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(entities = [CachedEnvelope::class, PendingOp::class], version = 3)
abstract class WrenDatabase : RoomDatabase() {
    abstract fun inboxDao(): InboxDao
    abstract fun pendingOpDao(): PendingOpDao

    companion object {
        fun create(context: Context): WrenDatabase {
            return Room.databaseBuilder(context, WrenDatabase::class.java, "wren.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
        }
    }
}
