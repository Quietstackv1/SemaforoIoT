package cl.inacap.semaforoiot

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class PanelActivity : AppCompatActivity() {

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val cliente by lazy {
        ArduinoClient(
            BuildConfig.ARDUINO_IP,
            BuildConfig.ARDUINO_TOKEN,
            getSystemService(ConnectivityManager::class.java)
        )
    }
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private lateinit var uid: String
    private lateinit var tvConexion: TextView
    private lateinit var tvUsuario: TextView
    private lateinit var tvModo: TextView
    private lateinit var tvDistancia: TextView
    private lateinit var tvPendientes: TextView
    private lateinit var luzRoja: View
    private lateinit var luzAmarilla: View
    private lateinit var luzVerde: View
    private lateinit var botonesComando: List<Button>

    private var ultimoEstado: ArduinoClient.Estado? = null
    private var callbackRed: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val usuario = auth.currentUser
        if (usuario == null) {
            volverAlLogin()
            return
        }
        uid = usuario.uid
        setContentView(R.layout.activity_panel)

        tvConexion = findViewById(R.id.tvConexion)
        tvUsuario = findViewById(R.id.tvUsuario)
        tvModo = findViewById(R.id.tvModo)
        tvDistancia = findViewById(R.id.tvDistancia)
        tvPendientes = findViewById(R.id.tvPendientes)
        luzRoja = findViewById(R.id.luzRoja)
        luzAmarilla = findViewById(R.id.luzAmarilla)
        luzVerde = findViewById(R.id.luzVerde)

        tvUsuario.text = getString(R.string.sesion_de, usuario.email ?: "")

        val btnRojo = findViewById<Button>(R.id.btnRojo)
        val btnVerde = findViewById<Button>(R.id.btnVerde)
        val btnAuto = findViewById<Button>(R.id.btnAuto)
        val btnLectura = findViewById<Button>(R.id.btnLectura)
        botonesComando = listOf(btnRojo, btnVerde, btnAuto, btnLectura)

        btnRojo.setOnClickListener { enviarComando("/mode/red", "app_rojo") }
        btnVerde.setOnClickListener { enviarComando("/mode/green", "app_verde") }
        btnAuto.setOnClickListener { enviarComando("/mode/sequence", "app_auto") }
        btnLectura.setOnClickListener { registrarLectura() }
        findViewById<Button>(R.id.btnHistorial).setOnClickListener {
            startActivity(Intent(this, HistorialActivity::class.java))
        }
        findViewById<Button>(R.id.btnSalir).setOnClickListener { cerrarSesion() }

        mostrarDesconectado(0)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                cicloDeMonitoreo()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registrarMonitorDeRed()
        sincronizarAhora()
    }

    override fun onStop() {
        super.onStop()
        callbackRed?.let {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
        }
        callbackRed = null
    }

    private suspend fun cicloDeMonitoreo(): Nothing {
        var fallos = 0
        while (true) {
            try {
                val estado = cliente.estado()
                fallos = 0
                mostrarEstado(estado)
                try {
                    traerEventosDelArduino(estado.ultimoEvento)
                } catch (e: IOException) {
                    tvConexion.text = getString(R.string.conexion_integridad)
                }
            } catch (e: ArduinoClient.NoAutorizadoException) {
                fallos++
                tvConexion.text = getString(R.string.conexion_token)
                pintarConexion(R.color.estado_error)
            } catch (e: ArduinoClient.IntegridadException) {
                tvConexion.text = getString(R.string.conexion_integridad)
            } catch (e: IOException) {
                fallos++
                mostrarDesconectado(fallos)
            }
            delay(esperaSegunFallos(fallos))
        }
    }

    private fun esperaSegunFallos(fallos: Int): Long =
        if (fallos == 0) INTERVALO_MS else minOf(INTERVALO_MS shl minOf(fallos, 3), MAX_ESPERA_MS)

    private suspend fun traerEventosDelArduino(ultimoEnArduino: Long) {
        var ultimoLeido = prefs.getLong(KEY_ULTIMO_EVENTO, 0L)
        if (ultimoEnArduino < ultimoLeido) {
            ultimoLeido = 0L
        }
        if (ultimoEnArduino == ultimoLeido) {
            prefs.edit().putLong(KEY_ULTIMO_EVENTO, ultimoLeido).apply()
            return
        }
        val eventos = cliente.eventosDesde(ultimoLeido)
        withContext(Dispatchers.IO) {
            val db = EventoDb.get(this@PanelActivity)
            eventos.filterNot { it.tipo.startsWith("app_") }.forEach {
                db.insertar(uid, it.tipo, "arduino_id=${it.id};seg=${it.segundos}", ORIGEN_ARDUINO)
            }
        }
        val maximo = eventos.maxOfOrNull { it.id } ?: ultimoEnArduino
        prefs.edit().putLong(KEY_ULTIMO_EVENTO, maximo).apply()
        sincronizarAhora()
    }

    private fun enviarComando(ruta: String, accion: String) {
        botonesComando.forEach { it.isEnabled = false }
        lifecycleScope.launch {
            try {
                val estado = cliente.cambiarModo(ruta)
                mostrarEstado(estado)
                guardarEvento(accion, "luz=${estado.luz}")
                Toast.makeText(this@PanelActivity, R.string.comando_ok, Toast.LENGTH_SHORT).show()
            } catch (e: ArduinoClient.NoAutorizadoException) {
                Toast.makeText(this@PanelActivity, R.string.conexion_token, Toast.LENGTH_LONG).show()
            } catch (e: IOException) {
                Toast.makeText(this@PanelActivity, R.string.comando_fallo, Toast.LENGTH_LONG).show()
            } finally {
                botonesComando.forEach { it.isEnabled = true }
            }
        }
    }

    private fun registrarLectura() {
        val estado = ultimoEstado
        if (estado == null) {
            Toast.makeText(this, R.string.sin_lectura, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            guardarEvento("lectura", "luz=${estado.luz};dist=${estado.distancia}")
            Toast.makeText(this@PanelActivity, R.string.lectura_guardada, Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun guardarEvento(accion: String, valor: String) {
        withContext(Dispatchers.IO) {
            EventoDb.get(this@PanelActivity).insertar(uid, accion, valor, ORIGEN_APP)
        }
        sincronizarAhora()
    }

    private fun sincronizarAhora() {
        lifecycleScope.launch {
            Sincronizador.sincronizar(this@PanelActivity)
            actualizarPendientes()
        }
    }

    private suspend fun actualizarPendientes() {
        val pendientes = withContext(Dispatchers.IO) {
            EventoDb.get(this@PanelActivity).contarPendientes(uid)
        }
        tvPendientes.text = if (pendientes == 0) {
            getString(R.string.todo_sincronizado)
        } else {
            getString(R.string.pendientes, pendientes)
        }
    }

    private fun registrarMonitorDeRed() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { sincronizarAhora() }
            }

            override fun onLost(network: Network) {
                runOnUiThread { mostrarDesconectado(1) }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        callbackRed = callback
    }

    private fun mostrarEstado(estado: ArduinoClient.Estado) {
        ultimoEstado = estado
        tvConexion.text = getString(R.string.conectado, BuildConfig.ARDUINO_IP)
        pintarConexion(R.color.estado_ok)
        tvModo.text = getString(
            when (estado.modo) {
                1 -> R.string.modo_fijo_rojo
                2 -> R.string.modo_fijo_verde
                else -> R.string.modo_auto
            }
        )
        tvDistancia.text = if (estado.distancia < 0) {
            getString(R.string.distancia_sin_dato)
        } else {
            getString(R.string.distancia, estado.distancia)
        }
        encender(luzRoja, estado.luz == "rojo", R.color.luz_roja)
        encender(luzAmarilla, estado.luz == "amarillo", R.color.luz_amarilla)
        encender(luzVerde, estado.luz == "verde", R.color.luz_verde)
    }

    private fun mostrarDesconectado(intento: Int) {
        tvConexion.text = if (intento == 0) {
            getString(R.string.conectando)
        } else {
            getString(R.string.reconectando, intento)
        }
        pintarConexion(R.color.estado_error)
        listOf(luzRoja, luzAmarilla, luzVerde).forEach { encender(it, false, R.color.luz_apagada) }
    }

    private fun pintarConexion(color: Int) {
        tvConexion.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, color))
    }

    private fun encender(luz: View, encendida: Boolean, color: Int) {
        val colorFinal = if (encendida) color else R.color.luz_apagada
        luz.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, colorFinal))
    }

    private fun cerrarSesion() {
        auth.signOut()
        volverAlLogin()
    }

    private fun volverAlLogin() {
        startActivity(Intent(this, LoginActivity::class.java))
        finishAffinity()
    }

    companion object {
        private const val PREFS = "semaforo_prefs"
        private const val KEY_ULTIMO_EVENTO = "ultimo_evento_arduino"
        private const val INTERVALO_MS = 2_000L
        private const val MAX_ESPERA_MS = 15_000L
        const val ORIGEN_APP = "app"
        const val ORIGEN_ARDUINO = "arduino"
    }
}
