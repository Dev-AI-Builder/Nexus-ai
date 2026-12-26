package com.nexusai.server.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class ConversationSummary(
    val id: Long,
    val title: String,
    val updatedAt: Long
)

data class StoredMessage(
    val id: Long,
    val conversationId: Long,
    val role: String,
    val content: String,
    val timestamp: Long
)

class NexusDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE conversations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                conversation_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_messages_conv ON messages(conversation_id, timestamp)")

        // FTS4 is universally supported across Android's built-in SQLite builds
        db.execSQL(
            """
            CREATE VIRTUAL TABLE messages_fts USING fts4(
                content="messages",
                content
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER messages_ai AFTER INSERT ON messages BEGIN
                INSERT INTO messages_fts(docid, content) VALUES (new.id, new.content);
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER messages_ad AFTER DELETE ON messages BEGIN
                DELETE FROM messages_fts WHERE docid = old.id;
            END
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TRIGGER IF EXISTS messages_ai")
        db.execSQL("DROP TRIGGER IF EXISTS messages_ad")
        db.execSQL("DROP TABLE IF EXISTS messages_fts")
        db.execSQL("DROP TABLE IF EXISTS messages")
        db.execSQL("DROP TABLE IF EXISTS conversations")
        onCreate(db)
    }

    fun createConversation(title: String): Long {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title.take(60))
            put("created_at", now)
            put("updated_at", now)
        }
        return writableDatabase.insert("conversations", null, values)
    }

    fun listConversations(): List<ConversationSummary> {
        val list = mutableListOf<ConversationSummary>()
        readableDatabase.rawQuery(
            "SELECT id, title, updated_at FROM conversations ORDER BY updated_at DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    ConversationSummary(
                        id = cursor.getLong(0),
                        title = cursor.getString(1),
                        updatedAt = cursor.getLong(2)
                    )
                )
            }
        }
        return list
    }

    fun insertMessage(conversationId: Long, role: String, content: String): Long {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("role", role)
            put("content", content)
            put("timestamp", now)
        }
        val msgId = db.insert("messages", null, values)
        val convUpdate = ContentValues().apply { put("updated_at", now) }
        db.update("conversations", convUpdate, "id = ?", arrayOf(conversationId.toString()))
        return msgId
    }

    fun updateConversationTitleIfDefault(conversationId: Long, firstUserPrompt: String) {
        val cleanTitle = firstUserPrompt.trim().replace("\n", " ").take(42)
        if (cleanTitle.isEmpty()) return
        val values = ContentValues().apply { put("title", cleanTitle) }
        writableDatabase.update(
            "conversations",
            values,
            "id = ? AND title = ?",
            arrayOf(conversationId.toString(), "New Chat")
        )
    }

    fun getMessages(conversationId: Long): List<StoredMessage> {
        val list = mutableListOf<StoredMessage>()
        readableDatabase.rawQuery(
            "SELECT id, conversation_id, role, content, timestamp FROM messages WHERE conversation_id = ? ORDER BY id ASC",
            arrayOf(conversationId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    StoredMessage(
                        id = cursor.getLong(0),
                        conversationId = cursor.getLong(1),
                        role = cursor.getString(2),
                        content = cursor.getString(3),
                        timestamp = cursor.getLong(4)
                    )
                )
            }
        }
        return list
    }

    fun searchMessages(query: String): List<StoredMessage> {
        val sanitized = query.trim().replace("\"", "")
        if (sanitized.isEmpty()) return emptyList()
        val results = mutableListOf<StoredMessage>()
        try {
            readableDatabase.rawQuery(
                """
                SELECT m.id, m.conversation_id, m.role, m.content, m.timestamp
                FROM messages m
                JOIN messages_fts f ON m.id = f.docid
                WHERE messages_fts MATCH ?
                ORDER BY m.timestamp DESC
                LIMIT 30
                """.trimIndent(),
                arrayOf("$sanitized*")
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    results.add(
                        StoredMessage(
                            id = cursor.getLong(0),
                            conversationId = cursor.getLong(1),
                            role = cursor.getString(2),
                            content = cursor.getString(3),
                            timestamp = cursor.getLong(4)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            readableDatabase.rawQuery(
                """
                SELECT id, conversation_id, role, content, timestamp
                FROM messages
                WHERE content LIKE ?
                ORDER BY timestamp DESC
                LIMIT 30
                """.trimIndent(),
                arrayOf("%$sanitized%")
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    results.add(
                        StoredMessage(
                            id = cursor.getLong(0),
                            conversationId = cursor.getLong(1),
                            role = cursor.getString(2),
                            content = cursor.getString(3),
                            timestamp = cursor.getLong(4)
                        )
                    )
                }
            }
        }
        return results
    }

    fun deleteConversation(conversationId: Long) {
        writableDatabase.delete("conversations", "id = ?", arrayOf(conversationId.toString()))
    }

    fun clearAllHistory() {
        writableDatabase.execSQL("DELETE FROM conversations")
    }

    companion object {
        private const val DB_NAME = "nexus_local.db"
        private const val DB_VERSION = 2
    }
}
