/*
 * ClubSensor — WiFi-only, hands-free capture (same firmware as HipSensor, built as the club unit)
 * ESP32-S3-Zero (Waveshare) + Adafruit ISM330DHCX over I2C
 *
 * Lives in its own sketch folder: the Arduino IDE compiles every .ino in a folder as one
 * sketch, so it can't share firmware/HipSensor with HipSensor.ino.
 *
 * Boots straight into WiFi AP mode. The app joins the hotspot and talks HTTP.
 *
 * AP credentials (the app has the same ones, and picks the network for the sensor chosen):
 *     SSID: HipSensor-club (club unit) / HipSensor-AP (hip unit)
 *     PASS: from secrets.h     base URL: http://192.168.4.1
 *
 * Strap it along the shaft, just below the grip. On connect the app asks for the club
 * held straight up (grip at the top, clubhead on the ground) and still: that reading
 * shows the shaft's axis, so the exact mounting doesn't matter.
 *
 * HOW HANDS-FREE MODE WORKS
 *   1. A sampler task reads the IMU at a fixed 1 kHz, forever, into a rolling buffer.
 *   2. Stillness is judged in 100 ms blocks. When the golfer has held still at
 *      address for ARM_MS, that still window is used as the calibration (its
 *      average gyro reading is the sensor's bias, re-measured for every swing so
 *      drift never builds up) and recording starts immediately.
 *   3. The app sees state "recording" and buzzes the phone: swing now. The swing is
 *      saved from PRE_MS before the start (still address, from the rolling buffer)
 *      to CAPTURE_MS after it.
 *   4. State "reset": the sensor waits until it sees real movement (stepping away,
 *      coming out of the finish) before counting a new hold -- otherwise holding
 *      the finish still would start another recording.
 *
 * STAND-UP READING
 *   /status always reports the current still streak ("hold_ms", in any state) and
 *   the average accelerometer reading over it ("grav"). On connect the app has the
 *   golfer stand up straight and still and keeps that reading: gravity then runs
 *   along the pelvis' long axis, so it shows how the clip leans on the belt.
 *
 * HTTP endpoints:
 *     GET /                -> info page
 *     GET /status          -> {"state":"off|settling|recording|reset","still_ms":..,"swing":N,
 *                              "hold_ms":..,"grav":[x,y,z],...,
 *                              "heap":..,"heap_min":..,"low_mem":bool,"bufs":"psram|internal",
 *                              "reset":"power_on|brownout|crash|watchdog|..."}
 *     GET /auto?on=1|0     -> start / stop hands-free capture (returns status)
 *     GET /swing           -> CSV of the most recent swing (404 if none yet)
 *     GET /calibrate       -> manual mode: set the gyro bias from the latest still window
 *     GET /capture         -> manual mode: record now (with pre-roll), returns CSV
 *     GET /log             -> plain-text event log (see SENSOR LOG below)
 *
 * SENSOR LOG
 *   Everything worth knowing (boots and why, WiFi joins/drops, captures, downloads,
 *   memory trouble) goes to a 4 KB ring kept in RTC memory, so it usually survives
 *   a crash, watchdog or brownout restart: after a failure, /log still shows what
 *   led up to it. It's lost when power is removed completely. The same lines go to
 *   the Serial Monitor.
 *
 * CSV format (unchanged, so ImuCsvParser needs no edits):
 *     HH:mm:ss.SSS,ax,ay,az,gx,gy,gz     (accel m/s^2 WITH gravity, gyro deg/s bias-removed)
 *
 * Accel is never zeroed: the app measures posture (forward bend, lead-hip height)
 * against gravity. Only the gyro has its bias removed.
 *
 * ONE SKETCH, TWO SENSORS
 *   Set UNIT_CLUB below before flashing:
 *     1 = club unit: network "HipSensor-club", gyro range 4000 deg/s
 *     0 = hip unit:  network "HipSensor-AP",   gyro range 2000 deg/s (as before)
 *   /status reports "unit":"club"|"hip" and "gyro_dps" so the app knows which it's
 *   talking to. The CSV format is the same for both.
 *
 *   Club note: the ISM330DHCX accelerometer tops out at 16 g. On a shaft the
 *   downswing and impact go well past that, so accel will clip (flat-top) around
 *   impact. Gyro is fine at 4000 deg/s.
 */

#include <Adafruit_ISM330DHCX.h>
#include <WiFi.h>
#include <WebServer.h>
#include <esp_heap_caps.h>
#include <esp_system.h>
#include <esp_attr.h>
#include <stdarg.h>
#include <math.h>
#include "secrets.h"                 // missing? Fill in .env and build the app: that writes it here

// ---------- CONFIG ----------
#define UNIT_CLUB 1                  // 1 = club sensor, 0 = hip sensor

#define I2C_SDA 10
#define I2C_SCL 11
#define I2C_HZ  400000

#if UNIT_CLUB
  #define UNIT_NAME   "club"
  #define AP_SSID     "HipSensor-club"
  #define GYRO_RANGE  ISM330DHCX_GYRO_RANGE_4000_DPS  // a shaft passes 2000 deg/s near impact
  #define GYRO_DPS    4000
  #define GYRO_UNITS_PER_DPS    8.0f              // int16 -> +-4095 deg/s
#else
  #define UNIT_NAME   "hip"
  #define AP_SSID     "HipSensor-AP"
  #define GYRO_RANGE  LSM6DS_GYRO_RANGE_2000_DPS   // twice the resolution; ~3x what hips reach
  #define GYRO_DPS    2000
  #define GYRO_UNITS_PER_DPS   16.0f              // int16 -> +-2047 deg/s
#endif
#define AP_PASS SECRET_SENSOR_AP_PASS // min 8 chars for WPA2

// Sampling: one sample per millisecond.
#define RING_SAMPLES   4096          // ~4.1 s of rolling history
#define PRE_MS          500          // still address kept from before recording starts
// Recorded after the start: room for the start to reach the phone, the buzz to
// reach the golfer, and the whole swing through the finish.
#define CAPTURE_MS     3500
#define SWING_SAMPLES  (PRE_MS + CAPTURE_MS)

// Stillness tuning. /status reports "wobble" (the latest block's worst-axis gyro
// std dev) to help tune QUIET_STD_DPS against real golfers.
#define BLOCK_MS          100        // stillness is judged in 100 ms blocks
#define ARM_MS           1500        // hold still this long to calibrate + start recording
                                     // (also the gyro-bias averaging window; 1.5 s of
                                     // 1 kHz samples still pins the bias well under 0.1 deg/s)
#define QUIET_STD_DPS     2.5f       // per-axis gyro wobble allowed within a block
#define DRIFT_LIMIT_DPS   2.0f       // block averages must agree (catches slow turning)
#define TILT_LIMIT_DEG    3.0f       // gravity direction must stay put while settling
// After a swing, this much movement within a block counts as "stepped away"
// (re-enables the next hold). Walking or coming out of the finish easily exceeds it.
#define RESET_SPEED_DPS  25.0f       // block-average rotation speed, or...
#define RESET_STD_DPS     8.0f       // ...block wobble

// Below this much free internal RAM, WiFi and the web server start to struggle
// (slow /status answers, failed swing downloads); /status then says "low_mem":true.
#define LOW_HEAP_BYTES   40000

// Sensor log: size of the ring in RTC slow memory (8 KB on the S3, shared with the
// system). If the build fails with "rtc_slow_seg overflowed", make this smaller.
#define LOG_BYTES         4096
#define HEARTBEAT_MS    300000UL     // a health line every 5 minutes

#define RAD_TO_DEG       57.29578f
#define ARM_BLOCKS       (ARM_MS / BLOCK_MS)
// Compact sample storage (16 bytes/sample instead of 28):
// (GYRO_UNITS_PER_DPS is set per unit above, to cover that unit's gyro range)
#define ACCEL_UNITS_PER_MS2 200.0f   // int16 -> +-163 m/s^2 (accel range is 16 g)
// ----------------------------

Adafruit_ISM330DHCX imu;
WebServer http(80);

struct Packed { uint32_t t_ms; int16_t ax, ay, az, gx, gy, gz; };   // 16 bytes

// Both buffers (~128 KB together) live in PSRAM when the board has it (the S3-Zero
// has 2 MB; enable it under Tools > PSRAM). In internal RAM they starve WiFi, which
// shows up as /status answers taking seconds and swing downloads failing.
Packed* ring = nullptr;       // RING_SAMPLES
Packed* swingBuf = nullptr;   // SWING_SAMPLES
bool buffersInPsram = true;   // false if either had to fall back to internal RAM
const char* resetReason = "unknown";   // why the board last restarted, for /status
volatile int swingLen = 0;
float swingBias[3] = {0, 0, 0};          // gyro bias (deg/s) removed when streaming the swing
volatile uint32_t swingId = 0;           // increments each time a swing is published

enum State { ST_OFF, ST_SETTLING, ST_RECORDING, ST_RESET };
volatile State state = ST_OFF;
volatile bool autoMode = false;
volatile bool manualTrigger = false;     // set by /capture
volatile bool calibrateRequest = false;  // set by /calibrate
volatile bool calibrateDone = false;
volatile bool calibrateWasStill = false;
volatile bool restartHold = false;       // set by /auto?on=1: count the hold from now
volatile bool streaming = false;         // an HTTP handler is reading swingBuf
volatile uint32_t droppedSwings = 0;
volatile uint32_t stillMs = 0;           // current still streak, for the app's progress ring
volatile float lastWobble = 0;
volatile uint32_t holdMs = 0;            // current still streak in any state (stand-up reading)
float holdAcc[3] = {0, 0, 0};            // average accel (m/s^2) over that streak

// Everything below is owned by the sampler task.
volatile uint32_t writeCount = 0;        // total samples written; ring slot = writeCount % RING_SAMPLES
float bias[3] = {0, 0, 0};               // deg/s, from the latest still window
volatile bool biasValid = false;

struct Block { float mean[3]; float acc[3]; bool quiet; };
Block recent[ARM_BLOCKS];                // last ARM_BLOCKS blocks, circular
int recentHead = 0;                      // next slot to write
int streak = 0;                          // consecutive quiet + consistent blocks

double bSum[3], bSq[3], bAcc[3];         // current block accumulators
int bCount = 0;

uint32_t captureStart = 0, captureEnd = 0;
float frozenBias[3];

// ---------------- sensor log ----------------
// RTC_NOINIT: not cleared at boot, so the previous run's lines are still here after
// a restart. The magic number tells a kept log from power-on garbage.
#define LOG_MAGIC 0x4C4F4731UL
struct LogStore {
  uint32_t magic;
  uint32_t head;      // next write position
  uint32_t used;      // bytes holding text (<= LOG_BYTES)
  uint32_t boots;
  char data[LOG_BYTES];
};
RTC_NOINIT_ATTR LogStore logStore;
portMUX_TYPE logMux = portMUX_INITIALIZER_UNLOCKED;
volatile uint32_t logTotal = 0;   // bytes written this boot
uint32_t serialCursor = 0;        // how many of those the Serial Monitor has been sent

// One timestamped line (seconds since boot). Safe from any task or core, and never
// blocks: it only copies into the ring. loop() forwards new lines to Serial.
void logf(const char* fmt, ...) {
  char line[160];
  uint32_t ms = millis();
  int n = snprintf(line, sizeof(line), "[%6lu.%03lu] ", (unsigned long)(ms / 1000), (unsigned long)(ms % 1000));
  int room = (int)sizeof(line) - n - 1;            // keep one byte for the newline
  va_list args;
  va_start(args, fmt);
  int m = vsnprintf(line + n, room, fmt, args);
  va_end(args);
  if (m < 0) m = 0;
  if (m > room - 1) m = room - 1;                  // truncated to fit
  int len = n + m;
  line[len++] = '\n';

  portENTER_CRITICAL(&logMux);
  for (int i = 0; i < len; i++) {
    logStore.data[logStore.head] = line[i];
    logStore.head = (logStore.head + 1) % LOG_BYTES;
  }
  logStore.used = logStore.used + len > LOG_BYTES ? LOG_BYTES : logStore.used + len;
  logTotal += len;
  portEXIT_CRITICAL(&logMux);
}

// Keeps the previous run's log if it survived the restart, else starts fresh.
void logInit(const char* reason) {
  bool kept = logStore.magic == LOG_MAGIC && logStore.head < LOG_BYTES && logStore.used <= LOG_BYTES;
  if (!kept) {
    logStore.magic = LOG_MAGIC;
    logStore.head = 0;
    logStore.used = 0;
    logStore.boots = 0;
  }
  logStore.boots++;
  logf("===== boot %lu | last reset: %s%s =====", (unsigned long)logStore.boots, reason,
       kept ? "" : " | no earlier log kept");
}

// Sends Serial whatever's new, only as much as fits without waiting (with no
// computer attached, waiting on USB would stall the web server).
void drainLogToSerial() {
  if (!Serial) return;
  int room = Serial.availableForWrite();
  if (room <= 0) return;
  char chunk[128];
  int n;
  portENTER_CRITICAL(&logMux);
  uint32_t pending = logTotal - serialCursor;
  if (pending > logStore.used) {                   // fell behind: skip what was overwritten
    serialCursor = logTotal - logStore.used;
    pending = logStore.used;
  }
  n = (int)pending;
  if (n > room) n = room;
  if (n > (int)sizeof(chunk)) n = sizeof(chunk);
  uint32_t pos = (logStore.head + LOG_BYTES - pending) % LOG_BYTES;
  for (int i = 0; i < n; i++) chunk[i] = logStore.data[(pos + i) % LOG_BYTES];
  portEXIT_CRITICAL(&logMux);
  if (n > 0) {
    Serial.write((const uint8_t*)chunk, n);
    serialCursor += n;
  }
}

// Halts for good, still forwarding the log so the reason reaches Serial; it's kept
// for /log after the next restart as well.
void haltWithLog() {
  while (1) { drainLogToSerial(); delay(100); }
}

// ---------------- helpers ----------------
static inline int16_t pack(float v, float unitsPer) {
  float s = v * unitsPer;
  if (s > 32767.0f) s = 32767.0f;
  if (s < -32768.0f) s = -32768.0f;
  return (int16_t)lroundf(s);
}

// A zeroed sample buffer, from PSRAM when the board has it enabled, else internal RAM.
Packed* allocSamples(size_t count, const char* name) {
  size_t bytes = count * sizeof(Packed);
  void* p = nullptr;
  if (psramFound()) p = heap_caps_calloc(1, bytes, MALLOC_CAP_SPIRAM);
  bool inPsram = p != nullptr;
  if (!p) p = calloc(1, bytes);
  logf("%s buffer: %u bytes in %s", name, (unsigned)bytes,
       p == nullptr ? "NOWHERE (allocation failed)" : inPsram ? "PSRAM" : "internal RAM");
  if (p && !inPsram) {
    buffersInPsram = false;
    logf("WARNING: no PSRAM -- WiFi may be short of memory. Enable Tools > PSRAM.");
  }
  return (Packed*)p;
}

// "brownout" means the supply dipped too low (usually a flat or sagging battery).
const char* describeReset(esp_reset_reason_t r) {
  switch (r) {
    case ESP_RST_POWERON:  return "power_on";
    case ESP_RST_BROWNOUT: return "brownout";
    case ESP_RST_PANIC:    return "crash";
    case ESP_RST_INT_WDT:
    case ESP_RST_TASK_WDT:
    case ESP_RST_WDT:      return "watchdog";
    case ESP_RST_SW:       return "software";
    case ESP_RST_EXT:      return "reset_pin";
    default:               return "other";
  }
}

const char* stateName(State s) {
  switch (s) {
    case ST_SETTLING:  return "settling";
    case ST_RECORDING: return "recording";
    case ST_RESET:     return "reset";
    default:           return "off";
  }
}

void formatTimestamp(uint32_t ms, char* out) {
  uint32_t s = ms / 1000; uint16_t msPart = ms % 1000;
  sprintf(out, "%02u:%02u:%02u.%03u", (unsigned)((s / 3600) % 24), (unsigned)((s / 60) % 60), (unsigned)(s % 60), msPart);
}

// Average of the newest `count` block means (count <= ARM_BLOCKS).
void recentMean(int count, float out[3], float accOut[3]) {
  for (int a = 0; a < 3; a++) { out[a] = 0; accOut[a] = 0; }
  for (int i = 1; i <= count; i++) {
    Block& b = recent[(recentHead - i + ARM_BLOCKS) % ARM_BLOCKS];
    for (int a = 0; a < 3; a++) { out[a] += b.mean[a]; accOut[a] += b.acc[a]; }
  }
  for (int a = 0; a < 3; a++) { out[a] /= count; accOut[a] /= count; }
}

float angleBetweenDeg(const float u[3], const float v[3]) {
  float nu = sqrtf(u[0]*u[0] + u[1]*u[1] + u[2]*u[2]);
  float nv = sqrtf(v[0]*v[0] + v[1]*v[1] + v[2]*v[2]);
  if (nu < 1e-3f || nv < 1e-3f) return 0;
  float c = (u[0]*v[0] + u[1]*v[1] + u[2]*v[2]) / (nu * nv);
  if (c > 1) c = 1;
  if (c < -1) c = -1;
  return acosf(c) * RAD_TO_DEG;
}

void startCapture(uint32_t at) {
  for (int a = 0; a < 3; a++) frozenBias[a] = bias[a];
  uint32_t pre = at < PRE_MS ? at : PRE_MS;
  captureStart = at - pre;
  captureEnd = at + CAPTURE_MS;
  state = ST_RECORDING;
}

// Copies the finished capture out of the ring, unless a handler is mid-stream.
void publishCapture() {
  if (streaming) {
    droppedSwings++;
    logf("swing DROPPED: the previous one was still downloading (%lu dropped so far)",
         (unsigned long)droppedSwings);
  } else {
    int n = (int)(captureEnd - captureStart);
    if (n > SWING_SAMPLES) n = SWING_SAMPLES;
    uint32_t first = captureEnd - n;
    for (int i = 0; i < n; i++) swingBuf[i] = ring[(first + i) % RING_SAMPLES];
    for (int a = 0; a < 3; a++) swingBias[a] = frozenBias[a];
    swingLen = n;
    swingId++;                 // last: readers key off this
    logf("swing #%lu recorded: %d samples", (unsigned long)swingId, n);
  }
  streak = 0;
  stillMs = 0;
  // Hands-free: wait for the golfer to move (out of the finish, to the next ball)
  // before a new hold can count.
  state = autoMode ? ST_RESET : ST_OFF;
}

// ---------------- stillness ----------------
void evaluateBlock() {
  Block b;
  float worst = 0;
  float speed2 = 0;
  bool quiet = true;
  for (int a = 0; a < 3; a++) {
    float mean = (float)(bSum[a] / bCount);
    float var = (float)(bSq[a] / bCount) - mean * mean;
    float sd = var > 0 ? sqrtf(var) : 0;
    if (sd > worst) worst = sd;
    if (sd > QUIET_STD_DPS) quiet = false;
    b.mean[a] = mean;
    b.acc[a] = (float)(bAcc[a] / bCount);
    float r = mean - bias[a];
    speed2 += r * r;
  }
  b.quiet = quiet;
  lastWobble = worst;

  if (restartHold) {           // /auto?on=1: count the hold from the moment Start was pressed
    restartHold = false;
    streak = 0;
  }

  if (!quiet) {
    streak = 0;
  } else if (streak > 0) {
    // Consistent with the streak so far? (A slow, steady turn has low wobble but a
    // drifting average; a tilt shows up as gravity moving.)
    int window = streak < ARM_BLOCKS ? streak : ARM_BLOCKS;
    float m[3], acc[3];
    recentMean(window, m, acc);
    bool consistent = fabsf(b.mean[0] - m[0]) < DRIFT_LIMIT_DPS &&
                      fabsf(b.mean[1] - m[1]) < DRIFT_LIMIT_DPS &&
                      fabsf(b.mean[2] - m[2]) < DRIFT_LIMIT_DPS &&
                      angleBetweenDeg(b.acc, acc) < TILT_LIMIT_DEG;
    streak = consistent ? streak + 1 : 1;
  } else {
    streak = 1;
  }

  recent[recentHead] = b;
  recentHead = (recentHead + 1) % ARM_BLOCKS;

  // A full still window = a fresh calibration.
  if (streak >= ARM_BLOCKS) {
    float m[3], acc[3];
    recentMean(ARM_BLOCKS, m, acc);
    for (int a = 0; a < 3; a++) bias[a] = m[a];
    biasValid = true;
  }

  if (calibrateRequest) {
    // Manual mode: use whatever still window we have (at least 3 blocks if possible).
    int window = streak >= 3 ? (streak < ARM_BLOCKS ? streak : ARM_BLOCKS) : 3;
    float m[3], acc[3];
    recentMean(window, m, acc);
    for (int a = 0; a < 3; a++) bias[a] = m[a];
    biasValid = true;
    calibrateWasStill = streak >= 3;
    calibrateRequest = false;
    calibrateDone = true;
  }

  // Hands-free state changes, judged per block.
  if (state == ST_RESET) {
    if (sqrtf(speed2) > RESET_SPEED_DPS || worst > RESET_STD_DPS) {
      state = ST_SETTLING;     // they've moved; the next still hold counts
      streak = 0;
    }
  } else if (state == ST_SETTLING && autoMode && streak >= ARM_BLOCKS) {
    startCapture(writeCount);  // calibrated from this hold; the app buzzes now
    logf("hands-free: held still %d ms, recording", ARM_MS);
  }

  stillMs = (state == ST_SETTLING) ? (uint32_t)streak * BLOCK_MS : 0;

  // Gravity over the current still streak, for the app's stand-up reading.
  int window = streak < 1 ? 1 : (streak < ARM_BLOCKS ? streak : ARM_BLOCKS);
  float m[3], acc[3];
  recentMean(window, m, acc);
  for (int a = 0; a < 3; a++) holdAcc[a] = acc[a];
  holdMs = (uint32_t)streak * BLOCK_MS;
}

// ---------------- sampler task ----------------
void samplerTask(void*) {
  const TickType_t period = pdMS_TO_TICKS(1) > 0 ? pdMS_TO_TICKS(1) : 1;
  TickType_t lastWake = xTaskGetTickCount();
  for (;;) {
    vTaskDelayUntil(&lastWake, period);

    sensors_event_t a, g, t;
    imu.getEvent(&a, &g, &t);
    float gx = g.gyro.x * RAD_TO_DEG, gy = g.gyro.y * RAD_TO_DEG, gz = g.gyro.z * RAD_TO_DEG;

    uint32_t idx = writeCount;
    Packed& p = ring[idx % RING_SAMPLES];
    p.t_ms = millis();
    p.ax = pack(a.acceleration.x, ACCEL_UNITS_PER_MS2);
    p.ay = pack(a.acceleration.y, ACCEL_UNITS_PER_MS2);
    p.az = pack(a.acceleration.z, ACCEL_UNITS_PER_MS2);
    p.gx = pack(gx, GYRO_UNITS_PER_DPS);
    p.gy = pack(gy, GYRO_UNITS_PER_DPS);
    p.gz = pack(gz, GYRO_UNITS_PER_DPS);
    writeCount = idx + 1;

    // Block accumulators (raw deg/s, bias included -- a constant bias has no wobble).
    bSum[0] += gx; bSum[1] += gy; bSum[2] += gz;
    bSq[0] += (double)gx * gx; bSq[1] += (double)gy * gy; bSq[2] += (double)gz * gz;
    bAcc[0] += a.acceleration.x; bAcc[1] += a.acceleration.y; bAcc[2] += a.acceleration.z;

    if (manualTrigger && state != ST_RECORDING) {
      manualTrigger = false;
      startCapture(writeCount);
      logf("manual: recording");
    }

    if (state == ST_RECORDING && writeCount >= captureEnd) publishCapture();

    if (++bCount >= BLOCK_MS) {
      evaluateBlock();
      for (int k = 0; k < 3; k++) { bSum[k] = 0; bSq[k] = 0; bAcc[k] = 0; }
      bCount = 0;
    }
  }
}

// ---------------- HTTP ----------------
// Health fields at the end: "heap" is free internal RAM now, "heap_min" the lowest
// it has been since boot, "low_mem" whether WiFi is likely short of room, "bufs"
// where the sample buffers live, "reset" why the board last restarted.
String statusJson() {
  unsigned long freeHeap = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  char buf[512];
  snprintf(buf, sizeof(buf),
    "{\"unit\":\"%s\",\"gyro_dps\":%d,\"state\":\"%s\",\"auto\":%s,\"still_ms\":%lu,\"arm_ms\":%d,\"swing\":%lu,"
    "\"hold_ms\":%lu,\"grav\":[%.3f,%.3f,%.3f],"
    "\"bias\":[%.3f,%.3f,%.3f],\"bias_ok\":%s,\"wobble\":%.2f,\"rate\":1000,\"dropped\":%lu,"
    "\"heap\":%lu,\"heap_min\":%lu,\"low_mem\":%s,\"bufs\":\"%s\",\"reset\":\"%s\"}",
    UNIT_NAME, GYRO_DPS,
    stateName(state), autoMode ? "true" : "false", (unsigned long)stillMs, ARM_MS,
    (unsigned long)swingId, (unsigned long)holdMs, holdAcc[0], holdAcc[1], holdAcc[2],
    bias[0], bias[1], bias[2], biasValid ? "true" : "false",
    lastWobble, (unsigned long)droppedSwings,
    freeHeap, (unsigned long)heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL),
    freeHeap < LOW_HEAP_BYTES ? "true" : "false",
    buffersInPsram ? "psram" : "internal", resetReason);
  return String(buf);
}

void sendJson(const String& body) {
  http.sendHeader("Connection", "close");
  http.sendHeader("Cache-Control", "no-cache, no-store, must-revalidate");
  http.send(200, "application/json", body);
}

// Streams swingBuf as CSV in small chunks (the full text is ~170 KB, far more
// than free heap), removing the swing's gyro bias and rebasing time to 0.
void streamSwing() {
  streaming = true;
  unsigned long started = millis();
  size_t sent = 0;
  int n = swingLen;
  uint32_t t0 = n > 0 ? swingBuf[0].t_ms : 0;
  float b0 = swingBias[0], b1 = swingBias[1], b2 = swingBias[2];

  http.setContentLength(CONTENT_LENGTH_UNKNOWN);
  http.sendHeader("Cache-Control", "no-cache, no-store, must-revalidate");
  http.send(200, "text/csv", "");          // begin chunked transfer

  String batch;
  batch.reserve(2048);
  char ts[16], line[112];
  for (int i = 0; i < n; i++) {
    Packed& s = swingBuf[i];
    formatTimestamp(s.t_ms - t0, ts);
    snprintf(line, sizeof(line), "%s,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f\n", ts,
             s.ax / ACCEL_UNITS_PER_MS2, s.ay / ACCEL_UNITS_PER_MS2, s.az / ACCEL_UNITS_PER_MS2,
             s.gx / GYRO_UNITS_PER_DPS - b0, s.gy / GYRO_UNITS_PER_DPS - b1, s.gz / GYRO_UNITS_PER_DPS - b2);
    batch += line;
    if (batch.length() >= 1536) { http.sendContent(batch); sent += batch.length(); batch = ""; }
  }
  if (batch.length() > 0) { http.sendContent(batch); sent += batch.length(); }
  bool stillThere = http.client().connected();
  http.sendContent("");                    // empty chunk ends the response
  http.client().stop();
  streaming = false;
  logf("swing #%lu sent: %u bytes in %lu ms%s", (unsigned long)swingId, (unsigned)sent,
       millis() - started, stillThere ? "" : " -- phone DISCONNECTED during the download");
}

void handleRoot() {
  http.sendHeader("Connection", "close");
  http.send(200, "text/plain",
    "HipSensor (" UNIT_NAME " unit) ready.\n"
    "GET /status        - state JSON\n"
    "GET /auto?on=1|0   - start/stop hands-free capture\n"
    "GET /swing         - latest swing CSV\n"
    "GET /calibrate     - manual: gyro bias from the latest still window\n"
    "GET /capture       - manual: record now + return CSV\n"
    "GET /log           - event log (survives restarts)\n");
}

void handleStatus() { sendJson(statusJson()); }

void handleAuto() {
  bool on = http.arg("on") != "0";
  if (on != autoMode) logf("hands-free %s", on ? "ON" : "off");
  autoMode = on;
  if (on) {
    if (state != ST_RECORDING) {
      state = ST_SETTLING;     // first swing of a session needs no reset move
      restartHold = true;      // ...but the hold counts from now, not from before Start
    }
  } else if (state != ST_RECORDING) {
    state = ST_OFF;
  }
  sendJson(statusJson());
}

void handleSwing() {
  if (swingId == 0 || swingLen == 0) {
    http.sendHeader("Connection", "close");
    http.send(404, "text/plain", "no swing yet");
    return;
  }
  streamSwing();
}

void handleCalibrate() {
  calibrateDone = false;
  calibrateRequest = true;
  unsigned long start = millis();
  while (!calibrateDone && millis() - start < 1000) delay(5);   // next block boundary
  logf("calibrate: %s", !calibrateDone ? "TIMED OUT" : calibrateWasStill ? "ok" : "ok, but the sensor wasn't still");
  char buf[96];
  snprintf(buf, sizeof(buf), "{\"ok\":%s,\"still\":%s}",
           calibrateDone ? "true" : "false", calibrateWasStill ? "true" : "false");
  sendJson(String(buf));
}

void handleCapture() {
  uint32_t before = swingId;
  manualTrigger = true;
  unsigned long start = millis();
  while (swingId == before && millis() - start < CAPTURE_MS + 2000UL) delay(5);
  if (swingId == before) {
    logf("manual capture FAILED: no swing after %lu ms (state %s, dropped %lu)",
         millis() - start, stateName(state), (unsigned long)droppedSwings);
    http.sendHeader("Connection", "close");
    http.send(503, "text/plain", "capture did not complete");
    return;
  }
  streamSwing();
}

// The log, oldest line first, under a snapshot of the sensor's health.
void handleLog() {
  char* copy = (char*)malloc(LOG_BYTES + 1);
  if (!copy) {
    http.sendHeader("Connection", "close");
    http.send(503, "text/plain", "not enough memory to send the log");
    return;
  }
  portENTER_CRITICAL(&logMux);
  uint32_t used = logStore.used;
  uint32_t first = (logStore.head + LOG_BYTES - used) % LOG_BYTES;
  for (uint32_t i = 0; i < used; i++) copy[i] = logStore.data[(first + i) % LOG_BYTES];
  uint32_t boots = logStore.boots;
  portEXIT_CRITICAL(&logMux);

  // A wrapped ring starts mid-line, and a brownout can leave junk bytes: drop the
  // partial first line and show anything unprintable as '?'.
  uint32_t skip = 0;
  if (used == LOG_BYTES) {
    while (skip < used && copy[skip] != '\n') skip++;
    if (skip < used) skip++;
  }
  for (uint32_t i = skip; i < used; i++) {
    char c = copy[i];
    if (c != '\n' && (c < 32 || c > 126)) copy[i] = '?';
  }
  copy[used] = '\0';

  char head[320];
  unsigned long up = millis() / 1000;
  snprintf(head, sizeof(head),
    "HipSensor log (" UNIT_NAME " unit)\n"
    "up %lus | boot %lu | last reset: %s\n"
    "heap %lu (lowest %lu)%s | buffers in %s | swings %lu | dropped %lu\n"
    "----------------------------------------\n",
    up, (unsigned long)boots, resetReason,
    (unsigned long)heap_caps_get_free_size(MALLOC_CAP_INTERNAL),
    (unsigned long)heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL),
    heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < LOW_HEAP_BYTES ? " LOW" : "",
    buffersInPsram ? "PSRAM" : "internal RAM",
    (unsigned long)swingId, (unsigned long)droppedSwings);

  String body;
  body.reserve(strlen(head) + (used - skip) + 1);
  body += head;
  body += (copy + skip);
  free(copy);
  http.sendHeader("Connection", "close");
  http.sendHeader("Cache-Control", "no-cache, no-store, must-revalidate");
  http.send(200, "text/plain; charset=utf-8", body);
}

// Low memory coming and going, plus a heartbeat, so the log shows the trend.
void watchHealth() {
  static unsigned long lastCheck = 0, lastBeat = 0;
  static bool wasLow = false;
  unsigned long now = millis();
  if (now - lastCheck < 1000) return;
  lastCheck = now;
  unsigned long freeHeap = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  bool low = freeHeap < LOW_HEAP_BYTES;
  if (low != wasLow) {
    logf(low ? "memory LOW: %lu bytes free -- WiFi may struggle" : "memory recovered: %lu bytes free", freeHeap);
    wasLow = low;
  }
  if (now - lastBeat >= HEARTBEAT_MS) {
    lastBeat = now;
    logf("alive: up %lus | heap %lu (lowest %lu) | swings %lu", now / 1000, freeHeap,
         (unsigned long)heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL), (unsigned long)swingId);
  }
}

// The phone joining and leaving the hotspot (runs on the WiFi task; logf is safe there).
void onWifiEvent(arduino_event_id_t event) {
  if (event == ARDUINO_EVENT_WIFI_AP_STACONNECTED) logf("WiFi: phone joined");
  else if (event == ARDUINO_EVENT_WIFI_AP_STADISCONNECTED) logf("WiFi: phone LEFT");
}

// ---------------- setup / loop ----------------
void setup() {
  Serial.begin(115200);
  delay(1500);
  resetReason = describeReset(esp_reset_reason());
  logInit(resetReason);      // first, so everything after is logged
  logf("HipSensor (WiFi, hands-free) | unit: %s | gyro %d deg/s", UNIT_NAME, GYRO_DPS);

  // Sample buffers: PSRAM if there is any, so internal RAM stays free for WiFi.
  ring = allocSamples(RING_SAMPLES, "ring");
  swingBuf = allocSamples(SWING_SAMPLES, "swing");
  if (!ring || !swingBuf) {
    logf("Not enough memory for the sample buffers. Halting.");
    haltWithLog();
  }

  Wire.begin(I2C_SDA, I2C_SCL);
  Wire.setClock(I2C_HZ);
  if (!imu.begin_I2C(0x6A, &Wire)) {
    logf("Failed to find ISM330DHCX (check the I2C wiring). Halting.");
    haltWithLog();
  }
  imu.setAccelRange(LSM6DS_ACCEL_RANGE_16_G);
  imu.setGyroRange(GYRO_RANGE);       // per unit, see CONFIG
  // 1.66 kHz output, read at 1 kHz: the sensor's own filtering cuts noise.
  imu.setAccelDataRate(LSM6DS_RATE_1_66K_HZ);
  imu.setGyroDataRate(LSM6DS_RATE_1_66K_HZ);
  logf("IMU ready");

  WiFi.onEvent(onWifiEvent);
  WiFi.persistent(false);
  WiFi.mode(WIFI_AP);
  delay(200);
  bool ok = WiFi.softAP(AP_SSID, AP_PASS);
  IPAddress ip = WiFi.softAPIP();
  int tries = 0;
  while (ok && ip == IPAddress(0, 0, 0, 0) && tries < 30) { delay(100); ip = WiFi.softAPIP(); tries++; }
  if (!ok || ip == IPAddress(0, 0, 0, 0)) {
    logf("AP failed to start. Halting.");
    haltWithLog();
  }

  http.on("/",          handleRoot);
  http.on("/status",    handleStatus);
  http.on("/auto",      handleAuto);
  http.on("/swing",     handleSwing);
  http.on("/calibrate", handleCalibrate);
  http.on("/capture",   handleCapture);
  http.on("/log",       handleLog);
  http.begin();

  // Sampler on core 1 at high priority: it preempts the HTTP loop (also core 1)
  // every millisecond, so sampling never pauses while a swing is streaming out.
  // WiFi itself runs on core 0.
  xTaskCreatePinnedToCore(samplerTask, "sampler", 4096, nullptr, 5, nullptr, 1);

  logf("AP '%s' up at http://%s | free internal heap %lu", AP_SSID, ip.toString().c_str(),
       (unsigned long)heap_caps_get_free_size(MALLOC_CAP_INTERNAL));
}

void loop() {
  http.handleClient();
  drainLogToSerial();
  watchHealth();
  delay(2);
}