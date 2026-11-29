package cl.inacap.semaforoiot

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistorialActivity : AppCompatActivity() {

    private lateinit var lista: ListView
    private lateinit var tvVacio: TextView
    private val formato = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirebaseAuth.getInstance().currentUser == null) {
            finish()
            return
        }
        setContentView(R.layout.activity_historial)
        lista = findViewById(R.id.listaEventos)
        tvVacio = findViewById(R.id.tvVacio)
        findViewById<Button>(R.id.btnVolver).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnSincronizar).setOnClickListener { sincronizarYRecargar() }
    }

    override fun onResume() {
        super.onResume()
        cargar()
    }

    private fun sincronizarYRecargar() {
        lifecycleScope.launch {
            Sincronizador.sincronizar(this@HistorialActivity)
            cargar()
        }
    }

    private fun cargar() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        lifecycleScope.launch {
            val eventos = withContext(Dispatchers.IO) {
                EventoDb.get(this@HistorialActivity).ultimos(uid)
            }
            val filas = eventos.map { e ->
                val estado = getString(if (e.sincronizado) R.string.estado_sync else R.string.estado_pendiente)
                "${formato.format(Date(e.fecha))}  ·  ${e.accion} (${e.origen})\n${e.valor}  ·  $estado"
            }
            lista.adapter = ArrayAdapter(
                this@HistorialActivity,
                android.R.layout.simple_list_item_1,
                filas
            )
            tvVacio.visibility = if (filas.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
    }
}
