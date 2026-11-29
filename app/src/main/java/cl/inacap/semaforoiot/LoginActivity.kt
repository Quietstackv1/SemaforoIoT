package cl.inacap.semaforoiot

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Patterns
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException

class LoginActivity : AppCompatActivity() {

    private val auth by lazy { FirebaseAuth.getInstance() }

    private lateinit var etCorreo: EditText
    private lateinit var etClave: EditText
    private lateinit var btnIngresar: Button
    private lateinit var btnRegistrar: Button
    private lateinit var progreso: ProgressBar
    private lateinit var tvMensaje: TextView

    private var intentosFallidos = 0
    private var bloqueadoHasta = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (auth.currentUser != null) {
            irAlPanel()
            return
        }
        setContentView(R.layout.activity_login)

        etCorreo = findViewById(R.id.etCorreo)
        etClave = findViewById(R.id.etClave)
        btnIngresar = findViewById(R.id.btnIngresar)
        btnRegistrar = findViewById(R.id.btnRegistrar)
        progreso = findViewById(R.id.progreso)
        tvMensaje = findViewById(R.id.tvMensaje)

        btnIngresar.setOnClickListener { ingresar() }
        btnRegistrar.setOnClickListener { registrar() }
    }

    private fun validarCampos(): Pair<String, String>? {
        val correo = etCorreo.text.toString().trim()
        val clave = etClave.text.toString()
        if (!Patterns.EMAIL_ADDRESS.matcher(correo).matches()) {
            etCorreo.error = getString(R.string.error_correo)
            return null
        }
        if (clave.length < MIN_CLAVE) {
            etClave.error = getString(R.string.error_clave_corta)
            return null
        }
        return correo to clave
    }

    private fun bloqueado(): Boolean {
        val restante = bloqueadoHasta - SystemClock.elapsedRealtime()
        if (restante > 0) {
            tvMensaje.text = getString(R.string.error_bloqueado, (restante / 1000) + 1)
            return true
        }
        return false
    }

    private fun ingresar() {
        if (bloqueado()) return
        val (correo, clave) = validarCampos() ?: return
        cargando(true)
        auth.signInWithEmailAndPassword(correo, clave).addOnCompleteListener(this) { resultado ->
            cargando(false)
            if (resultado.isSuccessful) {
                intentosFallidos = 0
                irAlPanel()
            } else {
                intentosFallidos++
                etClave.text.clear()
                if (intentosFallidos >= MAX_INTENTOS) {
                    bloqueadoHasta = SystemClock.elapsedRealtime() + BLOQUEO_MS
                    intentosFallidos = 0
                    bloqueado()
                } else {
                    tvMensaje.text = getString(R.string.error_credenciales)
                }
            }
        }
    }

    private fun registrar() {
        if (bloqueado()) return
        val (correo, clave) = validarCampos() ?: return
        cargando(true)
        auth.createUserWithEmailAndPassword(correo, clave).addOnCompleteListener(this) { resultado ->
            cargando(false)
            if (resultado.isSuccessful) {
                irAlPanel()
            } else {
                tvMensaje.text = when (resultado.exception) {
                    is FirebaseAuthUserCollisionException -> getString(R.string.error_correo_usado)
                    is FirebaseAuthWeakPasswordException -> getString(R.string.error_clave_debil)
                    else -> getString(R.string.error_registro)
                }
            }
        }
    }

    private fun cargando(activo: Boolean) {
        progreso.visibility = if (activo) View.VISIBLE else View.GONE
        btnIngresar.isEnabled = !activo
        btnRegistrar.isEnabled = !activo
        if (activo) tvMensaje.text = ""
    }

    private fun irAlPanel() {
        startActivity(Intent(this, PanelActivity::class.java))
        finish()
    }

    companion object {
        private const val MIN_CLAVE = 6
        private const val MAX_INTENTOS = 5
        private const val BLOQUEO_MS = 30_000L
    }
}
