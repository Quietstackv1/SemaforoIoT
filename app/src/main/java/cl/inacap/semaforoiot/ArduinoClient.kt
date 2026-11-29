package cl.inacap.semaforoiot

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

class ArduinoClient(
    private val ip: String,
    private val token: String,
    private val conectividad: ConnectivityManager?
) {

    data class Estado(val modo: Int, val luz: String, val distancia: Int, val ultimoEvento: Long)

    data class EventoArduino(val id: Long, val segundos: Long, val tipo: String)

    class IntegridadException(mensaje: String) : IOException(mensaje)

    class NoAutorizadoException : IOException("El semáforo rechazó el token de acceso")

    suspend fun estado(): Estado = withContext(Dispatchers.IO) {
        parseEstado(pedir("/estado"))
    }

    suspend fun cambiarModo(ruta: String): Estado = withContext(Dispatchers.IO) {
        parseEstado(pedir(ruta).removePrefix("ok;"))
    }

    suspend fun eventosDesde(id: Long): List<EventoArduino> = withContext(Dispatchers.IO) {
        parseEventos(pedir("/eventos", "&desde=$id"))
    }

    private fun pedir(ruta: String, extra: String = ""): String {
        val tokenSeguro = URLEncoder.encode(token, "UTF-8")
        val url = URI("http://$ip$ruta?k=$tokenSeguro$extra").toURL()
        val wifi = redWifi()
        val conexion = (wifi?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
        conexion.requestMethod = "GET"
        conexion.connectTimeout = TIMEOUT_MS
        conexion.readTimeout = TIMEOUT_MS
        conexion.useCaches = false
        try {
            val codigo = conexion.responseCode
            val stream = if (codigo in 200..299) conexion.inputStream else conexion.errorStream
            val cuerpo = stream?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
            if (codigo == 401) throw NoAutorizadoException()
            if (codigo != 200) throw IOException("El semáforo respondió HTTP $codigo")
            return verificar(cuerpo)
        } finally {
            conexion.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun redWifi(): Network? {
        val cm = conectividad ?: return null
        return cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    companion object {
        const val TIMEOUT_MS = 3000

        fun checksum(payload: String): String {
            val suma = payload.toByteArray(Charsets.US_ASCII).sumOf { it.toInt() and 0xFF } and 0xFF
            return "%02X".format(suma)
        }

        fun verificar(cuerpo: String): String {
            val separador = cuerpo.lastIndexOf('|')
            if (separador < 0) throw IntegridadException("Respuesta sin checksum")
            val payload = cuerpo.substring(0, separador)
            val recibido = cuerpo.substring(separador + 1)
            if (!checksum(payload).equals(recibido, ignoreCase = true)) {
                throw IntegridadException("Checksum no coincide, dato descartado")
            }
            return payload
        }

        fun parseEstado(payload: String): Estado {
            val campos = payload.split(';').mapNotNull {
                val partes = it.split('=', limit = 2)
                if (partes.size == 2) partes[0] to partes[1] else null
            }.toMap()
            val luz = campos["luz"] ?: throw IntegridadException("Estado incompleto")
            return Estado(
                modo = campos["modo"]?.toIntOrNull() ?: 0,
                luz = luz,
                distancia = campos["dist"]?.toIntOrNull() ?: -1,
                ultimoEvento = campos["ev"]?.toLongOrNull() ?: 0L
            )
        }

        fun parseEventos(payload: String): List<EventoArduino> {
            val lista = payload.removePrefix("eventos=")
            if (lista.isBlank()) return emptyList()
            return lista.split(',').mapNotNull {
                val partes = it.split(':')
                if (partes.size != 3) return@mapNotNull null
                val id = partes[0].toLongOrNull() ?: return@mapNotNull null
                val segundos = partes[1].toLongOrNull() ?: return@mapNotNull null
                EventoArduino(id, segundos, partes[2])
            }
        }
    }
}
