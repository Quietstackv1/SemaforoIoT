package cl.inacap.semaforoiot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Evento(
    val id: Long,
    val uid: String,
    val accion: String,
    val valor: String,
    val origen: String,
    val fecha: Long,
    val sincronizado: Boolean
)

class EventoDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NOMBRE, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE eventos (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uid TEXT NOT NULL,
                accion TEXT NOT NULL,
                valor TEXT NOT NULL,
                origen TEXT NOT NULL,
                fecha INTEGER NOT NULL,
                sincronizado INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_eventos_pendientes ON eventos(uid, sincronizado)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS eventos")
        onCreate(db)
    }

    fun insertar(uid: String, accion: String, valor: String, origen: String): Long {
        val valores = ContentValues().apply {
            put("uid", uid)
            put("accion", accion.take(MAX_ACCION))
            put("valor", valor.take(MAX_VALOR))
            put("origen", origen)
            put("fecha", System.currentTimeMillis())
            put("sincronizado", 0)
        }
        return writableDatabase.insert("eventos", null, valores)
    }

    fun pendientes(uid: String): List<Evento> =
        consultar("uid = ? AND sincronizado = 0", arrayOf(uid), "id ASC", null)

    fun ultimos(uid: String, limite: Int = 100): List<Evento> =
        consultar("uid = ?", arrayOf(uid), "id DESC", limite.toString())

    fun contarPendientes(uid: String): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM eventos WHERE uid = ? AND sincronizado = 0",
            arrayOf(uid)
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun marcarSincronizado(id: Long) {
        val valores = ContentValues().apply { put("sincronizado", 1) }
        writableDatabase.update("eventos", valores, "id = ?", arrayOf(id.toString()))
    }

    private fun consultar(
        where: String,
        args: Array<String>,
        orden: String,
        limite: String?
    ): List<Evento> {
        val lista = mutableListOf<Evento>()
        readableDatabase.query("eventos", null, where, args, null, null, orden, limite).use { c ->
            while (c.moveToNext()) {
                lista.add(
                    Evento(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        uid = c.getString(c.getColumnIndexOrThrow("uid")),
                        accion = c.getString(c.getColumnIndexOrThrow("accion")),
                        valor = c.getString(c.getColumnIndexOrThrow("valor")),
                        origen = c.getString(c.getColumnIndexOrThrow("origen")),
                        fecha = c.getLong(c.getColumnIndexOrThrow("fecha")),
                        sincronizado = c.getInt(c.getColumnIndexOrThrow("sincronizado")) == 1
                    )
                )
            }
        }
        return lista
    }

    companion object {
        private const val NOMBRE = "semaforo.db"
        private const val VERSION = 1
        const val MAX_ACCION = 20
        const val MAX_VALOR = 100

        @Volatile
        private var instancia: EventoDb? = null

        fun get(context: Context): EventoDb =
            instancia ?: synchronized(this) {
                instancia ?: EventoDb(context).also { instancia = it }
            }
    }
}
