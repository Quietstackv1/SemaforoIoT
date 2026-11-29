package cl.inacap.semaforoiot

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object Sincronizador {

    private const val COLECCION = "eventos"
    private const val DISPOSITIVO = "semaforo-01"
    private const val TIMEOUT_SUBIDA_MS = 10_000L

    private val candado = Mutex()

    suspend fun sincronizar(context: Context): Int = candado.withLock {
        val usuario = FirebaseAuth.getInstance().currentUser ?: return@withLock 0
        val db = EventoDb.get(context)
        val pendientes = withContext(Dispatchers.IO) { db.pendientes(usuario.uid) }
        var subidos = 0
        for (evento in pendientes) {
            val ok = subir(evento)
            if (!ok) break
            withContext(Dispatchers.IO) { db.marcarSincronizado(evento.id) }
            subidos++
        }
        subidos
    }

    private suspend fun subir(evento: Evento): Boolean {
        val documento = mapOf(
            "uid" to evento.uid,
            "accion" to evento.accion,
            "valor" to evento.valor,
            "origen" to evento.origen,
            "dispositivo" to DISPOSITIVO,
            "fechaLocal" to evento.fecha,
            "fechaServidor" to FieldValue.serverTimestamp()
        )
        val idDocumento = "${evento.uid}_${evento.id}_${evento.fecha}"
        val tarea = FirebaseFirestore.getInstance()
            .collection(COLECCION)
            .document(idDocumento)
            .set(documento)
        return withTimeoutOrNull(TIMEOUT_SUBIDA_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                tarea.addOnSuccessListener { if (cont.isActive) cont.resume(true) }
                tarea.addOnFailureListener { if (cont.isActive) cont.resume(false) }
            }
        } ?: false
    }
}
