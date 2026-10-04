/*
 * HipSensor — session-based BLE control + persistent WiFi data transport
 * ESP32-S3-Zero (Waveshare) + Adafruit ISM330DHCX over I2C
 *
 * Session model (WiFi brought up ONCE, held for the whole session):
 *   BLE commands on the single characteristic:
 *     'c' -> calibrate (zero baseline)
 *     's' -> START session: spin up the WiFi AP, reply over BLE with JSON
 *            {"ssid","pass","url"}. App joins and STAYS joined.
 *     'd' -> capture a window, build CSV, hold it at /swing.csv, then send a
 *            short BLE "ready" notice so the app knows to fetch.
 *     'x' -> END session: tear down the AP, WiFi off.
 *
 * The app stays on the hotspot the entire session. Each 'd' refreshes the
 * CSV at the same endpoint; the app GETs it over the already-open connection.
 *
 * CSV format is unchanged from the BLE version, so ImuCsvParser needs no edits:
 *     HH:mm:ss.SSS,ax,ay,az,gx,gy,gz   (accel m/s^2, gyro deg/s)
 */

#include <Adafruit_ISM330DHCX.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <WiFi.h>
#include <WebServer.h>

// ---------- CONFIG ----------
#define I2C_SDA 7
#define I2C_SCL 6
#define I2C_HZ  400000
#define CAPTURE_MS   2300
#define MAX_SAMPLES  5500
#define RAD_TO_DEG   57.29578f

#define SERVICE_UUID        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHARACTERISTIC_UUID "beb5483e-36e1-4688-b7f5-ea07361b26a8"

#define AP_SSID "HipSensor-AP"
#define AP_PASS "your-sensor-password"          // min 8 chars for WPA2
// ----------------------------

Adafruit_ISM330DHCX imu;

BLEServer*         pServer = nullptr;
BLECharacteristic* pChar   = nullptr;
bool deviceConnected = false;

volatile bool calibRequested   = false;
volatile bool captureRequested = false;
volatile bool startRequested   = false;
volatile bool endRequested     = false;

WebServer http(80);
bool apActive = false;

struct Sample {
  uint32_t t_ms;
  float ax, ay, az;
  float gx, gy, gz;
};
Sample buffer[MAX_SAMPLES];
int sampleCount = 0;

String csvPayload;            // most recent capture, served at /swing.csv
bool haveCapture = false;

float zAX=0, zAY=0, zAZ=0, zGX=0, zGY=0, zGZ=0;
bool calibrated = false;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer*) override {
    deviceConnected = true;
    Serial.println(">>> App CONNECTED (BLE)");
  }
  void onDisconnect(BLEServer* s) override {
    deviceConnected = false;
    Serial.println(">>> App DISCONNECTED (BLE), re-advertising");
    // Note: we intentionally do NOT auto-stop the AP here, in case of a brief
    // BLE drop. The AP is torn down only on explicit 'x' or reboot.
    s->getAdvertising()->start();
  }
};

class CharCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* c) override {
    String v = c->getValue();
    if (v.length() == 0) return;
    switch (v[0]) {
      case 'c': case 'C': calibRequested   = true; break;
      case 's': case 'S': startRequested   = true; break;
      case 'd': case 'D': captureRequested = true; break;
      case 'x': case 'X': endRequested     = true; break;
      default: break;
    }
  }
};

void bleNotify(const String& msg) {
  if (deviceConnected) {
    pChar->setValue(msg.c_str());
    pChar->notify();
  }
}

void formatTimestamp(uint32_t ms, char* out) {
  uint32_t totalSec = ms / 1000;
  uint16_t msPart = ms % 1000;
  uint8_t  h = (totalSec / 3600) % 24;
  uint8_t  m = (totalSec / 60) % 60;
  uint8_t  s = totalSec % 60;
  sprintf(out, "%02u:%02u:%02u.%03u", h, m, s, msPart);
}

void doCalibrate() {
  Serial.println("Calibrating...");
  const int N = 20;
  float sax=0,say=0,saz=0,sgx=0,sgy=0,sgz=0;
  for (int i = 0; i < N; i++) {
    sensors_event_t a, g, t;
    imu.getEvent(&a, &g, &t);
    sax+=a.acceleration.x; say+=a.acceleration.y; saz+=a.acceleration.z;
    sgx+=g.gyro.x; sgy+=g.gyro.y; sgz+=g.gyro.z;
    delay(5);
  }
  zAX=sax/N; zAY=say/N; zAZ=saz/N;
  zGX=sgx/N; zGY=sgy/N; zGZ=sgz/N;
  calibrated = true;
  Serial.println("Calibrated.");
  bleNotify("calibrated");
}

void captureWindow() {
  Serial.println("Recording window...");
  sampleCount = 0;
  unsigned long startMs = millis();
  unsigned long startUs = micros();
  unsigned long windowUs = (unsigned long)CAPTURE_MS * 1000UL;

  while (sampleCount < MAX_SAMPLES) {
    if (micros() - startUs >= windowUs) break;
    sensors_event_t a, g, t;
    imu.getEvent(&a, &g, &t);
    Sample& s = buffer[sampleCount];
    s.t_ms = millis() - startMs;
    s.ax = a.acceleration.x - (calibrated ? zAX : 0);
    s.ay = a.acceleration.y - (calibrated ? zAY : 0);
    s.az = a.acceleration.z - (calibrated ? zAZ : 0);
    s.gx = (g.gyro.x - (calibrated ? zGX : 0)) * RAD_TO_DEG;
    s.gy = (g.gyro.y - (calibrated ? zGY : 0)) * RAD_TO_DEG;
    s.gz = (g.gyro.z - (calibrated ? zGZ : 0)) * RAD_TO_DEG;
    sampleCount++;
  }
  float rate = (float)sampleCount / (CAPTURE_MS / 1000.0f);
  Serial.print("Captured "); Serial.print(sampleCount);
  Serial.print(" samples (~"); Serial.print(rate, 0); Serial.println(" Hz)");
}

void buildCsv() {
  csvPayload = "";
  csvPayload.reserve(sampleCount * 56);
  char ts[16];
  char line[96];
  for (int i = 0; i < sampleCount; i++) {
    Sample& s = buffer[i];
    formatTimestamp(s.t_ms, ts);
    snprintf(line, sizeof(line), "%s,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f\n",
             ts, s.ax, s.ay, s.az, s.gx, s.gy, s.gz);
    csvPayload += line;
  }
  haveCapture = true;
  Serial.print("CSV built: "); Serial.print(csvPayload.length()); Serial.println(" bytes");
}

// ---- HTTP handlers ----
void handleCsv() {
  http.sendHeader("Connection", "close");
  if (!haveCapture) {
    http.send(204, "text/plain", "");   // no capture yet
    return;
  }
  http.send(200, "text/csv", csvPayload);
  Serial.println("Served /swing.csv");
}

void handleStatus() {
  http.sendHeader("Connection", "close");
  String s = String("{\"ready\":") + (haveCapture ? "true" : "false") +
             ",\"samples\":" + sampleCount + "}";
  http.send(200, "application/json", s);
}

void startAccessPoint() {
  if (apActive) { Serial.println("AP already active."); 
    // Re-send credentials in case the app missed them
    IPAddress ip = WiFi.softAPIP();
    String json = String("{\"ssid\":\"") + AP_SSID + "\",\"pass\":\"" + AP_PASS +
                  "\",\"url\":\"http://" + ip.toString() + "/swing.csv\"}";
    bleNotify(json);
    return;
  }
  Serial.println("Starting WiFi AP...");
  WiFi.mode(WIFI_AP);
  WiFi.softAP(AP_SSID, AP_PASS);
  IPAddress ip = WiFi.softAPIP();   // 192.168.4.1

  http.on("/swing.csv", handleCsv);
  http.on("/status", handleStatus);
  http.begin();
  apActive = true;

  Serial.print("AP up at http://"); Serial.print(ip); Serial.println("/swing.csv");

  String json = String("{\"ssid\":\"") + AP_SSID + "\",\"pass\":\"" + AP_PASS +
                "\",\"url\":\"http://" + ip.toString() + "/swing.csv\"}";
  bleNotify(json);
  Serial.print("Sent WiFi JSON over BLE: "); Serial.println(json);
}

void stopAccessPoint() {
  if (!apActive) return;
  http.stop();
  WiFi.softAPdisconnect(true);
  WiFi.mode(WIFI_OFF);
  apActive = false;
  haveCapture = false;
  Serial.println("Session ended: AP down, WiFi off.");
  bleNotify("session_ended");
}

void setup() {
  Serial.begin(115200);
  delay(2000);
  Serial.println("Starting HipSensor (session BLE+WiFi)...");

  Wire.begin(I2C_SDA, I2C_SCL);
  Wire.setClock(I2C_HZ);
  if (!imu.begin_I2C(0x6A, &Wire)) {
    Serial.println("Failed to find ISM330DHCX");
    while (1) delay(10);
  }
  imu.setAccelRange(LSM6DS_ACCEL_RANGE_16_G);
  imu.setGyroRange(ISM330DHCX_GYRO_RANGE_2000_DPS);
  imu.setAccelDataRate(LSM6DS_RATE_6_66K_HZ);
  imu.setGyroDataRate(LSM6DS_RATE_6_66K_HZ);
  Serial.println("IMU ready");

  BLEDevice::init("HipSensor");
  pServer = BLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());
  BLEService* svc = pServer->createService(SERVICE_UUID);
  pChar = svc->createCharacteristic(
    CHARACTERISTIC_UUID,
    BLECharacteristic::PROPERTY_READ   |
    BLECharacteristic::PROPERTY_WRITE  |
    BLECharacteristic::PROPERTY_WRITE_NR |
    BLECharacteristic::PROPERTY_NOTIFY);
  pChar->setCallbacks(new CharCallbacks());
  pChar->addDescriptor(new BLE2902());
  svc->start();
  BLEAdvertising* adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();
  Serial.println("Advertising as 'HipSensor'. Ready.");
}

void loop() {
  if (calibRequested)   { calibRequested   = false; doCalibrate(); }

  if (startRequested)   { startRequested   = false; startAccessPoint(); }

  if (captureRequested) {
    captureRequested = false;
    captureWindow();
    buildCsv();
    bleNotify("ready");          // tell the app a fresh capture is fetchable
  }

  if (endRequested)     { endRequested     = false; stopAccessPoint(); }

  if (apActive) http.handleClient();

  delay(2);
}
