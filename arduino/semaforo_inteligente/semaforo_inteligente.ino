#include "WiFiS3.h"
#include "arduino_secrets.h"

char ssid[] = SECRET_SSID;
char pass[] = SECRET_PASS;
const char* accessToken = SECRET_TOKEN;

IPAddress ip(192, 168, 0, 80);
IPAddress dns(192, 168, 0, 1);
IPAddress gateway(192, 168, 0, 1);
IPAddress subnet(255, 255, 255, 0);

WiFiServer server(80);

const int pinRed = 2;
const int pinYellow = 3;
const int pinGreen = 4;
const int pinButton = 7;
const int pinTrig = 9;
const int pinEcho = 10;

const unsigned long tGreen = 10000;
const unsigned long tYellow = 2000;
const unsigned long tRed = 10000;
const unsigned long tShort = 1500;
const long distCar = 15;

const unsigned long measureFast = 100;
const unsigned long measureSlow = 1000;
const unsigned long wifiCheckInterval = 15000;

int currentMode = 0;
int seqState = 0;
unsigned long phaseStart = 0;
unsigned long phaseDuration = tGreen;

bool pedestrianRequest = false;
int carCount = 0;
long lastDistance = -1;
unsigned long lastMeasure = 0;

bool wifiOnline = false;
unsigned long lastWifiCheck = 0;

const int MAX_EVENTS = 20;
struct LogEvent {
  unsigned long id;
  unsigned long seconds;
  char type[16];
};
LogEvent events[MAX_EVENTS];
unsigned long nextEventId = 1;

String serialBuffer = "";

void addEvent(const char* type) {
  LogEvent &e = events[(nextEventId - 1) % MAX_EVENTS];
  e.id = nextEventId;
  e.seconds = millis() / 1000;
  strncpy(e.type, type, sizeof(e.type) - 1);
  e.type[sizeof(e.type) - 1] = '\0';
  nextEventId++;
}

unsigned long lastEventId() {
  return nextEventId - 1;
}

String eventsSince(unsigned long since) {
  String out = "";
  unsigned long first = nextEventId > MAX_EVENTS ? nextEventId - MAX_EVENTS : 1;
  if (since + 1 > first) first = since + 1;
  for (unsigned long id = first; id < nextEventId; id++) {
    LogEvent &e = events[(id - 1) % MAX_EVENTS];
    if (out.length() > 0) out += ",";
    out += String(e.id) + ":" + String(e.seconds) + ":" + String(e.type);
  }
  return out;
}

String checksum(const String &payload) {
  uint8_t sum = 0;
  for (unsigned int i = 0; i < payload.length(); i++) {
    sum += (uint8_t)payload[i];
  }
  char hex[3];
  sprintf(hex, "%02X", sum);
  return String(hex);
}

void setLights(bool r, bool y, bool g) {
  digitalWrite(pinRed, r ? HIGH : LOW);
  digitalWrite(pinYellow, y ? HIGH : LOW);
  digitalWrite(pinGreen, g ? HIGH : LOW);
}

void enterPhase(int state) {
  seqState = state;
  phaseStart = millis();
  if (state == 0) {
    phaseDuration = tGreen;
    setLights(false, false, true);
  } else if (state == 1) {
    phaseDuration = tYellow;
    setLights(false, true, false);
  } else {
    phaseDuration = tRed;
    setLights(true, false, false);
  }
}

void shortenPhase() {
  unsigned long elapsed = millis() - phaseStart;
  if (elapsed + tShort < phaseDuration) {
    phaseDuration = elapsed + tShort;
  }
}

String currentLight() {
  if (currentMode == 1) return "rojo";
  if (currentMode == 2) return "verde";
  if (seqState == 0) return "verde";
  if (seqState == 1) return "amarillo";
  return "rojo";
}

void applyMode(int mode, const char* origin) {
  currentMode = mode;
  String type = String(origin) + "_";
  if (mode == 1) {
    setLights(true, false, false);
    type += "rojo";
  } else if (mode == 2) {
    setLights(false, false, true);
    type += "verde";
  } else {
    enterPhase(0);
    type += "auto";
  }
  addEvent(type.c_str());
  Serial.print("Modo cambiado por ");
  Serial.print(origin);
  Serial.print(": ");
  Serial.println(currentLight());
}

long measureDistance() {
  digitalWrite(pinTrig, LOW);
  delayMicroseconds(2);
  digitalWrite(pinTrig, HIGH);
  delayMicroseconds(10);
  digitalWrite(pinTrig, LOW);
  unsigned long duration = pulseIn(pinEcho, HIGH, 25000);
  if (duration == 0) return -1;
  return duration / 58;
}

String statusPayload() {
  return "modo=" + String(currentMode) + ";luz=" + currentLight() + ";dist=" + String(lastDistance) + ";ev=" + String(lastEventId());
}

String queryParam(const String &query, const String &key) {
  String pattern = key + "=";
  int start = 0;
  while (start < (int)query.length()) {
    int end = query.indexOf('&', start);
    if (end == -1) end = query.length();
    String pair = query.substring(start, end);
    if (pair.startsWith(pattern)) return pair.substring(pattern.length());
    start = end + 1;
  }
  return "";
}

void sendResponse(WiFiClient &client, int code, const String &payload) {
  String body = payload + "|" + checksum(payload);
  if (code == 200) client.println("HTTP/1.1 200 OK");
  else if (code == 401) client.println("HTTP/1.1 401 Unauthorized");
  else client.println("HTTP/1.1 404 Not Found");
  client.println("Content-Type: text/plain");
  client.println("Connection: close");
  client.print("Content-Length: ");
  client.println(body.length());
  client.println();
  client.print(body);
}

void handleClient() {
  WiFiClient client = server.available();
  if (!client) return;

  String requestLine = "";
  String currentLine = "";
  bool firstLine = true;
  unsigned long start = millis();

  while (client.connected() && millis() - start < 2000) {
    if (!client.available()) continue;
    char c = client.read();
    if (c == '\n') {
      if (firstLine) {
        requestLine = currentLine;
        firstLine = false;
      }
      if (currentLine.length() == 0) break;
      currentLine = "";
    } else if (c != '\r') {
      currentLine += c;
    }
  }

  int s1 = requestLine.indexOf(' ');
  int s2 = requestLine.indexOf(' ', s1 + 1);
  String target = (s1 >= 0 && s2 > s1) ? requestLine.substring(s1 + 1, s2) : "";
  String path = target;
  String query = "";
  int q = target.indexOf('?');
  if (q >= 0) {
    path = target.substring(0, q);
    query = target.substring(q + 1);
  }

  if (queryParam(query, "k") != String(accessToken)) {
    sendResponse(client, 401, "error=no_autorizado");
    Serial.println("Peticion rechazada: token invalido");
    client.stop();
    return;
  }

  if (path == "/mode/red") {
    applyMode(1, "app");
    sendResponse(client, 200, "ok;" + statusPayload());
  } else if (path == "/mode/green") {
    applyMode(2, "app");
    sendResponse(client, 200, "ok;" + statusPayload());
  } else if (path == "/mode/sequence") {
    applyMode(0, "app");
    sendResponse(client, 200, "ok;" + statusPayload());
  } else if (path == "/estado") {
    sendResponse(client, 200, statusPayload());
  } else if (path == "/eventos") {
    unsigned long since = (unsigned long)queryParam(query, "desde").toInt();
    sendResponse(client, 200, "eventos=" + eventsSince(since));
  } else {
    sendResponse(client, 404, "error=ruta_desconocida");
  }
  client.stop();
}

void handleSerial() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') {
      serialBuffer.trim();
      serialBuffer.toLowerCase();
      if (serialBuffer == "rojo") applyMode(1, "serial");
      else if (serialBuffer == "verde") applyMode(2, "serial");
      else if (serialBuffer == "secuencia") applyMode(0, "serial");
      else if (serialBuffer == "estado") Serial.println(statusPayload());
      else if (serialBuffer == "eventos") Serial.println(eventsSince(0));
      else if (serialBuffer.length() > 0) Serial.println("Comandos: rojo, verde, secuencia, estado, eventos");
      serialBuffer = "";
    } else if (serialBuffer.length() < 32) {
      serialBuffer += c;
    }
  }
}

bool connectWifi(int attempts) {
  WiFi.config(ip, dns, gateway, subnet);
  for (int i = 0; i < attempts; i++) {
    Serial.print("Conectando a SSID: ");
    Serial.println(ssid);
    if (WiFi.begin(ssid, pass) == WL_CONNECTED) {
      server.begin();
      Serial.print("Arduino conectado. IP asignada: ");
      Serial.println(WiFi.localIP());
      return true;
    }
    delay(2000);
  }
  Serial.println("Sin WiFi: el semaforo sigue funcionando en modo local");
  return false;
}

void checkWifi() {
  if (millis() - lastWifiCheck < wifiCheckInterval) return;
  lastWifiCheck = millis();
  bool connected = WiFi.status() == WL_CONNECTED;
  if (connected && !wifiOnline) {
    wifiOnline = true;
    addEvent("wifi_ok");
  } else if (!connected) {
    if (wifiOnline) {
      wifiOnline = false;
      addEvent("wifi_caido");
      Serial.println("WiFi caido, intentando reconectar...");
    }
    wifiOnline = connectWifi(1);
    if (wifiOnline) addEvent("wifi_ok");
  }
}

void setup() {
  Serial.begin(9600);
  pinMode(pinRed, OUTPUT);
  pinMode(pinYellow, OUTPUT);
  pinMode(pinGreen, OUTPUT);
  pinMode(pinButton, INPUT_PULLUP);
  pinMode(pinTrig, OUTPUT);
  pinMode(pinEcho, INPUT);

  enterPhase(0);

  if (WiFi.status() == WL_NO_MODULE) {
    Serial.println("Error: Modulo WiFi no detectado");
  } else {
    wifiOnline = connectWifi(3);
  }
  addEvent(wifiOnline ? "inicio_online" : "inicio_offline");
  lastWifiCheck = millis();
}

void loop() {
  unsigned long interval = (currentMode == 0 && seqState == 2) ? measureFast : measureSlow;
  bool newMeasure = false;
  if (millis() - lastMeasure >= interval) {
    lastMeasure = millis();
    lastDistance = measureDistance();
    newMeasure = true;
  }

  if (currentMode == 0) {
    if (millis() - phaseStart >= phaseDuration) {
      enterPhase((seqState + 1) % 3);
    }

    if (seqState == 0 && !pedestrianRequest && digitalRead(pinButton) == LOW) {
      pedestrianRequest = true;
      shortenPhase();
      addEvent("boton");
      Serial.println("Boton peatonal: cambiando a rojo");
    }
    if (seqState != 0) pedestrianRequest = false;

    if (newMeasure) {
      if (seqState == 2 && lastDistance > 0 && lastDistance <= distCar) {
        carCount++;
        if (carCount == 5) {
          shortenPhase();
          addEvent("auto");
          Serial.println("Auto esperando en rojo: cambiando a verde");
        }
      } else {
        carCount = 0;
      }
    }
  }

  handleSerial();
  checkWifi();
  if (wifiOnline) handleClient();
}
