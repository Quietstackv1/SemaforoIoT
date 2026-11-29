# Semáforo IoT · TI3V42 Aplicaciones Móviles para IoT

Proyecto de la Evaluación 13 (Unidades 2 y 3). Es una app Android en Kotlin que controla y monitorea un semáforo inteligente hecho con un Arduino UNO R4 WiFi. El teléfono y el Arduino se comunican por WiFi local, y los eventos quedan guardados en Firebase.

**Integrantes:** _(completar)_ · **Grupo:** B · **Sección:** _(completar)_

## Problema que resolvemos

En un cruce peatonal el semáforo funciona con tiempos fijos, aunque no haya peatones esperando o haya autos detenidos sin nadie cruzando. Nuestro prototipo:

- Tiene un **botón peatonal**: si alguien lo aprieta con el semáforo en verde, se acorta el verde.
- Tiene un **sensor ultrasónico HC-SR04** que detecta si hay un auto esperando en rojo y adelanta el cambio a verde.
- Se controla desde una **app Android**: un operador con sesión iniciada puede fijar rojo o verde (por ejemplo, ante una emergencia o un corte de tránsito) y ver en vivo la luz y la distancia que mide el sensor.
- Guarda cada evento en **Cloud Firestore**. Si no hay internet, los guarda primero en el teléfono (SQLite) y los sube cuando vuelve la conexión.

## Estructura del repo

```
SemaforoIoT/
├── app/                         App Android (Kotlin + XML)
│   └── src/main/java/cl/inacap/semaforoiot/
│       ├── LoginActivity.kt     Login y registro con Firebase Auth
│       ├── PanelActivity.kt     Panel en vivo, comandos y reconexión
│       ├── HistorialActivity.kt Historial local (SQLite)
│       ├── ArduinoClient.kt     Cliente HTTP: token, checksum y parseo
│       ├── EventoDb.kt          Almacenamiento temporal en SQLite
│       └── Sincronizador.kt     Sube los pendientes a Firestore
├── arduino/semaforo_inteligente/
│   ├── semaforo_inteligente.ino
│   └── arduino_secrets.example.h
├── firebase/firestore.rules
└── secrets.example.properties
```

## Hardware y conexiones

| Pieza | Pin del Arduino |
|---|---|
| Módulo semáforo R / Y / G | D2 / D3 / D4 |
| Módulo semáforo GND | GND |
| HC-SR04 Trig / Echo | D9 / D10 |
| HC-SR04 Vcc / Gnd | 5V / GND |
| Botón pulsador | D7 y GND (usa `INPUT_PULLUP`) |

## Cómo levantarlo

1. **Firebase:** crear el proyecto, agregar una app Android con el paquete `cl.inacap.semaforoiot`, activar Authentication con correo/contraseña y crear Firestore. Copiar `google-services.json` en `app/` y publicar las reglas de `firebase/firestore.rules`.
2. **Secretos:** copiar `secrets.example.properties` como `secrets.properties` en la raíz, y `arduino_secrets.example.h` como `arduino_secrets.h` en la carpeta del sketch. El token tiene que ser **el mismo** en los dos archivos.
3. **Arduino:** abrir `semaforo_inteligente.ino` en Arduino IDE, elegir la placa *Arduino UNO R4 WiFi* y subirlo. En el Monitor Serie (9600 baud) tiene que aparecer la IP `192.168.0.80`.
4. **App:** abrir la carpeta en Android Studio, sincronizar Gradle y ejecutarla en un teléfono conectado a la misma red WiFi que el Arduino.

Si se cambia la IP del Arduino, hay que actualizarla en tres lugares: el `.ino`, `secrets.properties` y `app/src/main/res/xml/network_security_config.xml`.

## Protocolo entre la app y el Arduino

Todas las peticiones llevan el token: `GET http://192.168.0.80/<ruta>?k=<token>`. El Arduino responde `carga|checksum`, donde el checksum es la suma de los bytes de la carga módulo 256, en hexadecimal.

| Ruta | Respuesta de ejemplo |
|---|---|
| `/estado` | `modo=0;luz=verde;dist=23;ev=4\|1D` |
| `/mode/red`, `/mode/green`, `/mode/sequence` | `ok;modo=1;luz=rojo;dist=23;ev=5\|..` |
| `/eventos?desde=N` | `eventos=5:120:boton,6:131:auto\|..` |
| sin token o token malo | HTTP 401 `error=no_autorizado` |

Por el **Monitor Serie** también se le pueden mandar los comandos `rojo`, `verde`, `secuencia`, `estado` y `eventos`.

## Seguridad (ISO/IEC 27400)

- Login con Firebase Authentication. La app nunca guarda la contraseña, y después de 5 intentos fallidos bloquea el login por 30 segundos.
- Reglas de Firestore: cada usuario solo puede crear y leer sus propios eventos, los campos se validan y nadie puede borrar registros.
- El Arduino rechaza cualquier petición sin token (control de acceso del lado del dispositivo).
- Cada respuesta del Arduino lleva un checksum, y si no coincide la app descarta el dato.
- `network_security_config.xml` solo permite HTTP sin cifrar hacia la IP del Arduino. Todo lo demás, incluido Firebase, va por HTTPS/TLS.
- Las credenciales (WiFi, token y `google-services.json`) no se suben al repo.
- `allowBackup=false`, para que la base local no se copie en los respaldos del teléfono.

**Limitación conocida:** el tramo teléfono–Arduino usa HTTP dentro de una red local aislada, porque el R4 WiFi no maneja bien un servidor TLS. Para producción proponemos un gateway con HTTPS o MQTT sobre TLS.

## Pruebas realizadas

| Prueba | Resultado esperado |
|---|---|
| Login con credenciales válidas | Entra al panel |
| Login con credenciales incorrectas (x5) | Muestra error y bloquea 30 s |
| Fijar rojo / verde / automático | El semáforo cambia y queda el evento en Firestore |
| Botón peatonal en verde | Cambia a rojo antes y aparece el evento `boton` |
| Mano frente al sensor en rojo | Cambia a verde antes y aparece el evento `auto` |
| Apagar el WiFi del teléfono | La app muestra "reintento N" y los eventos quedan pendientes |
| Volver a prender el WiFi | Se reconecta sola y sube los pendientes |
| Token incorrecto | El Arduino responde 401 y la app avisa |
