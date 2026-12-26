/*
 * HipSensor — WiFi-only, hands-free capture
 * ESP32-S3-Zero (Waveshare) + Adafruit ISM330DHCX over I2C
 *
 * NETWORK
 *   For its first HOTSPOT_WAIT_MS (a minute) after power-on the sensor looks for the
 *   PHONE'S HOTSPOT (name and password from secrets.h), so both sensors and the phone
 *   share one network and the phone keeps its internet. Set the phone hotspot to that
 *   name and password, on 2.4 GHz ("extend/maximise compatibility"): the ESP32-S3 can't
 *   see 5 GHz.
 *
 *   The phone hands out the address; the app finds each sensor by asking every
 *   address on the hotspot for /status (which says "unit"). Also announced by name
 *   (mDNS): hipsensor-hip.local / hipsensor-club.local, service "_hipsensor._tcp"
 *   (TXT record unit=hip|club).
 *
 *   No hotspot within the minute: it starts its own network exactly as before (the app
 *   joins it; one sensor at a time). Turn the sensor off and on to look again.
 *       hip:  SSID HipSensor-AP     club: SSID HipSensor-club
 *       PASS: from secrets.h        base URL: http://192.168.4.1
 *
 * BOTH SENSORS: THE HIPS LEAD (ESP-NOW, a direct radio packet alongside WiFi)
 *   Both units need to be on the same channel: the same hotspot, or both on their own
 *   networks (both use channel 1).
 *   - Shared clock: the hip unit's. It broadcasts its clock 5x a second; the club
 *     works out the difference from the fastest recent packets.
 *   - Swing start: the hip's still hold at address starts the swing. The moment it
 *     starts recording it broadcasts START (3 copies). A club in follow mode
 *     (GET /follow?on=1, set by the app) starts recording too, back-dated through the
 *     shared clock to the hip's start sample -- the radio's delay (well under a ms)
 *     doesn't even shift its window. The club's own still hold is ignored meanwhile.
 *
 *   Each swing download carries its timing in HTTP headers (the CSV itself is unchanged):
 *       X-Unit: hip|club
 *       X-Sync-Start-Us: <shared-clock microseconds of the first CSV row>
 *       X-Synced: 1|0     (0 = club unit had no recent sync; time is its own clock)
 *       X-Trigger: hip|self   (what started the recording)
 *       X-Capture: <id>       (the hip START it belongs to; the same on both units' swings)
 *   To line up two swings: shift one by (its X-Sync-Start-Us - the other's) / 1000 ms.
 *   GET /time gives the shared clock now, for an app-side check.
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
 * ACCELEROMETER CALIBRATION (6-position, per-axis offset and scale)
 *   Every gravity-based number in the app (address "up", shaft and lie angles, shaft
 *   lean, plane steepness, hip bend and height) assumes the accelerometer reads true;
 *   ~17 mg of offset is ~1 deg of tilt. The box is rested still on a table in six
 *   poses, each axis straight up and then straight down:
 *       pose 0: +X up   1: -X up   2: +Y up   3: -Y up   4: +Z up   5: -Z up
 *   GET /accelcal?pose=N waits (up to ACCEL_POSE_WAIT_MS) for a full second of still
 *   blocks that all start after the request, and keeps their average raw reading for
 *   that pose. It's turned down if the box wasn't still, the reading isn't ~1 g, or
 *   the wrong side (or no side) is straight up. GET /accelcal?solve=1 needs all six:
 *       offset = (up + down) / 2        scale = (up - down) / (2 g)
 *       corrected = (raw - offset) / scale
 *   checks them against ACCEL_CAL_MAX_OFFSET and the ACCEL_CAL_SCALE_ limits, saves
 *   them to NVS (Preferences namespace "accelcal") and applies them from then on, also
 *   after a restart. GET /accelcal?clear=1 erases them and goes back to raw readings.
 *   The correction is applied in the sampler straight after reading the IMU, so the
 *   ring, stillness, "grav" and the CSV all carry corrected accel.
 *
 * HTTP endpoints:
 *     GET /                -> info page
 *     GET /status          -> {"state":"off|settling|recording|reset","still_ms":..,"swing":N,
 *                              "hold_ms":..,"grav":[x,y,z],...,
 *                              "accel_cal":{"ok":bool,"offset":[x,y,z],"scale":[x,y,z]},
 *                              "heap":..,"heap_min":..,"low_mem":bool,"bufs":"psram|internal",
 *                              "reset":"power_on|brownout|crash|watchdog|..."}
 *     GET /accelcal?pose=0..5 | solve=1 | clear=1  -> accelerometer calibration (see above);
 *                              always HTTP 200 with {"ok":bool,...,"reason":".."} on failure
 *     GET /auto?on=1|0     -> start / stop hands-free capture (returns status)
 *     GET /swing           -> CSV of the most recent swing (404 if none yet)
 *     GET /calibrate       -> manual mode: set the gyro bias from the latest still window
 *     GET /capture         -> manual mode: record now (with pre-roll), returns CSV
 *     GET /motion?ms=3000&min=25 -> how the unit has been turning over the last ms (up to
 *                              MOTION_MAX_MS), counting samples at min deg/s or more:
 *                              {"ok":true,"ms":..,"spin_ms":..,"sum":[xx,xy,xz,yy,yz,zz],
 *                              "acc":[x,y,z]}. "sum" adds up w w^T (deg/s, bias removed);
 *                              the app finds the club's shaft and face lines from it live
 *     GET /log             -> plain-text event log (see SENSOR LOG below)
 *     GET /time            -> {"unit":..,"sync_us":..,"synced":bool,"local_us":..}
 *     GET /follow?on=1|0   -> club: record when the hip unit starts a swing (returns status)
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
 * against gravity. The gyro has its bias removed; the accel only has the stored
 * 6-position calibration applied (when there is one), which keeps gravity in.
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
#include <Preferences.h>
#include <ESPmDNS.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <esp_timer.h>
#include <esp_heap_caps.h>
#include <esp_system.h>
#include <esp_attr.h>
#include <stdarg.h>
#include <math.h>
#include "secrets.h"                 // missing? Fill in .env and build the app: that writes it here

// ---------- CONFIG ----------
#define UNIT_CLUB 0                  // 1 = club sensor, 0 = hip sensor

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
#define AP_PASS SECRET_SENSOR_AP_PASS // fallback network password, min 8 chars for WPA2
#define AP_CHANNEL 1                 // both fallback networks on one channel so ESP-NOW sync still works

// Phone hotspot (set the hotspot to 2.4 GHz). Same on both units.
#define HOTSPOT_SSID    SECRET_HOTSPOT_SSID
#define HOTSPOT_PASS    SECRET_HOTSPOT_PASS
#define HOTSPOT_WAIT_MS 60000        // a minute after power-on, then the sensor's own network
#define HOSTNAME        "hipsensor-" UNIT_NAME    // -> hipsensor-hip.local / hipsensor-club.local

// Clock sync + swing trigger (the hip unit leads)
#define SYNC_PERIOD_MS    200        // hip broadcasts its clock this often
#define SYNC_WINDOW        32        // club keeps this many recent packets (~6 s)
#define SYNC_STALE_MS    3000        // no packet for this long = not synced
#define START_REPEATS       3        // START copies (broadcasts aren't acknowledged)
#define FOLLOW_MAX_LAG_MS  50        // a START older than this is stale: start now instead
#define SYNC_MAGIC  0x53594E43UL     // "SYNC"
#define START_MAGIC 0x53545254UL     // "STRT"

// Sampling: one sample per millisecond.
#define RING_SAMPLES   4096          // ~4.1 s of rolling history
#define MOTION_MAX_MS  3500          // /motion looks back at most this far (well inside the ring)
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

// Accelerometer calibration (see ACCELEROMETER CALIBRATION above).
#define STANDARD_G            9.80665f
#define ACCEL_CAL_BLOCKS        10       // a pose is the average of this many still blocks (1 s)
#define ACCEL_POSE_WAIT_MS    5000       // ...which must come within this long of the request
#define ACCEL_POSE_MIN_MS2     9.0f      // a resting reading's size must fall in this range
#define ACCEL_POSE_MAX_MS2    10.6f
#define ACCEL_POSE_AXIS_G      0.9f      // the pose's axis must carry at least this much of 1 g
#define ACCEL_CAL_MAX_OFFSET   1.0f      // m/s^2, per axis
#define ACCEL_CAL_SCALE_MIN    0.95f
#define ACCEL_CAL_SCALE_MAX    1.05f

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

static_assert(ACCEL_CAL_BLOCKS <= ARM_BLOCKS, "a calibration pose is averaged from the recent-blocks window");

Adafruit_ISM330DHCX imu;
WebServer http(80);

// t_us: low 32 bits of the local microsecond clock (wraps every ~71 min; only
// differences and the newest-sample reconstruction below are used).
struct Packed { uint32_t t_us; int16_t ax, ay, az, gx, gy, gz; };   // 16 bytes

// Both buffers (~128 KB together) live in PSRAM when the board has it (the S3-Zero
// has 2 MB; enable it under Tools > PSRAM). In internal RAM they starve WiFi, which
// shows up as /status answers taking seconds and swing downloads failing.
Packed* ring = nullptr;       // RING_SAMPLES
Packed* swingBuf = nullptr;   // SWING_SAMPLES
bool buffersInPsram = true;   // false if either had to fall back to internal RAM
const char* resetReason = "unknown";   // why the board last restarted, for /status
volatile int swingLen = 0;
float swingBias[3] = {0, 0, 0};          // gyro bias (deg/s) removed when streaming the swing
int64_t swingSyncStartUs = 0;            // first sample of the swing on the shared clock
bool swingSynced = false;
bool swingByHip = false;                 // club: the hip's START began it (else its own hold)
char swingCaptureId[24] = "";            // the hip START it belongs to, "" if none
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
bool captureByHip = false;
char captureId[24] = "";

// Accelerometer calibration in use: corrected = (raw - accOff) * accInv. Owned by the
// sampler; the HTTP side hands it a new one through accCalPending.
float accOff[3] = {0, 0, 0};
float accScale[3] = {1, 1, 1};
float accInv[3] = {1, 1, 1};
volatile bool accCalOk = false;          // a stored calibration is being applied
volatile bool accCalPending = false;     // set by /accelcal: apply pendingOff/pendingScale
float pendingOff[3], pendingScale[3];
// One pose being measured: the HTTP handler sets accPoseRequest, the sampler answers.
volatile int accPoseRequest = -1;        // 0..5, or -1 for none
volatile bool accPoseFresh = false;      // just requested: count still blocks from now
volatile bool accPoseDone = false;
int accPoseBlocks = 0;                   // sampler: blocks since the request
float accPoseResult[3];                  // average RAW reading (m/s^2) over the pose's second
// HTTP side only: the poses measured so far, raw.
float poseAcc[6][3];
bool poseHave[6] = {false, false, false, false, false, false};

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

// ---------------- clock sync + swing trigger (ESP-NOW) ----------------
// The HIP unit leads. Its microsecond clock is the shared clock, and its still hold
// at address starts the swing on both units.
//  SYNC  {hip time at send}, every SYNC_PERIOD_MS. For each, the club notes its own
//        time on arrival: (arrival - sent) = (club clock - hip clock) + radio delay.
//        The delay is never negative and is smallest for packets that weren't held
//        up, so the SMALLEST value over the recent window gives the difference most
//        precisely.
//  START {hip time recording started}, the moment it starts, START_REPEATS copies.
//        A club in follow mode starts recording, back-dated through the shared clock
//        to the hip's start sample.
struct RadioPacket { uint32_t magic; uint32_t session; uint32_t seq; int64_t t_us; };

bool espNowUp = false;
bool onHotspot = false;                  // false = fallback network
portMUX_TYPE syncMux = portMUX_INITIALIZER_UNLOCKED;
const uint8_t BCAST[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};

// Club only: the clock difference window.
int64_t syncDiff[SYNC_WINDOW];           // arrival - sent, per packet
int syncCount = 0, syncHead = 0;
int64_t lastSyncLocalUs = 0;             // when the last packet arrived
uint32_t syncPackets = 0;

// Hip only: what it broadcasts.
uint32_t radioSession = 0;               // random per boot: a new boot's START isn't a repeat
uint32_t syncSeq = 0;
volatile uint32_t startSeq = 0;          // one per recording started
int64_t startSharedUs = 0;               // when the latest one started (under syncMux)
TaskHandle_t syncTask = nullptr;

// Club only: following the hip.
volatile bool followMode = false;        // /follow?on=1
volatile bool followStartPending = false;
int64_t followStartSharedUs = 0;         // under syncMux
uint32_t followSession = 0, followSeq = 0;   // the START waiting / last followed
uint32_t seenSession = 0, seenSeq = 0;   // radio task only: drops the repeats

// Clock difference (club - hip) and how widely the window spreads, in us.
bool syncEstimate(int64_t* diffOut, int64_t* spreadOut, int64_t* ageMsOut) {
  portENTER_CRITICAL(&syncMux);
  int n = syncCount;
  int64_t mn = INT64_MAX, mx = INT64_MIN;
  for (int i = 0; i < n; i++) { if (syncDiff[i] < mn) mn = syncDiff[i]; if (syncDiff[i] > mx) mx = syncDiff[i]; }
  int64_t last = lastSyncLocalUs;
  portEXIT_CRITICAL(&syncMux);
  int64_t age = n ? (esp_timer_get_time() - last) / 1000 : -1;
  if (diffOut) *diffOut = mn;
  if (spreadOut) *spreadOut = n ? mx - mn : 0;
  if (ageMsOut) *ageMsOut = age;
  return n > 0 && age >= 0 && age < SYNC_STALE_MS;
}

// A local time on this unit -> the shared clock. Returns whether it's really synced.
bool toShared(int64_t localUs, int64_t* sharedOut) {
#if UNIT_CLUB
  int64_t diff;
  bool ok = syncEstimate(&diff, nullptr, nullptr);
  *sharedOut = ok ? localUs - diff : localUs;
  return ok;
#else
  *sharedOut = localUs;                // the hip IS the shared clock
  return true;
#endif
}

#if ESP_ARDUINO_VERSION_MAJOR >= 3
void onRadioRecv(const esp_now_recv_info_t* info, const uint8_t* data, int len) {
#else
void onRadioRecv(const uint8_t* mac, const uint8_t* data, int len) {
#endif
  int64_t now = esp_timer_get_time();  // first thing: arrival time
#if UNIT_CLUB
  if (len != sizeof(RadioPacket)) return;
  RadioPacket p;
  memcpy(&p, data, sizeof(p));
  if (p.magic == SYNC_MAGIC) {
    bool first = syncCount == 0;
    portENTER_CRITICAL(&syncMux);
    syncDiff[syncHead] = now - p.t_us;
    syncHead = (syncHead + 1) % SYNC_WINDOW;
    if (syncCount < SYNC_WINDOW) syncCount++;
    lastSyncLocalUs = now;
    syncPackets++;
    portEXIT_CRITICAL(&syncMux);
    if (first) logf("sync: first packet from the hip unit");
  } else if (p.magic == START_MAGIC) {
    if (p.session == seenSession && p.seq == seenSeq) return;   // a repeat copy
    seenSession = p.session;
    seenSeq = p.seq;
    if (!followMode) return;
    // The sampler picks it up on its next tick (it owns the capture state).
    portENTER_CRITICAL(&syncMux);
    followStartSharedUs = p.t_us;
    followSession = p.session;
    followSeq = p.seq;
    portEXIT_CRITICAL(&syncMux);
    followStartPending = true;
  }
#endif
}

void startEspNow() {
  if (esp_now_init() != ESP_OK) { logf("ESP-NOW failed to start -- no clock sync"); return; }
  esp_now_register_recv_cb(onRadioRecv);
  esp_now_peer_info_t peer = {};
  memcpy(peer.peer_addr, BCAST, 6);
  peer.channel = 0;                    // = whatever channel WiFi is on
  peer.ifidx = onHotspot ? WIFI_IF_STA : WIFI_IF_AP;
  peer.encrypt = false;
  if (esp_now_add_peer(&peer) != ESP_OK) { logf("ESP-NOW peer failed -- no clock sync"); return; }
  espNowUp = true;
  logf("ESP-NOW up: %s", UNIT_CLUB ? "listening for the hip unit's clock and swing starts"
                                   : "sending clock and swing starts (leader)");
}

// Hip only: its own small task on core 0, so packets keep going while the web server
// is busy (a swing download or a manual capture holds loop() for seconds). Sleeps
// between clock broadcasts, but the sampler wakes it the moment a recording starts.
void syncSendTask(void*) {
  uint32_t sentStart = startSeq;
  for (;;) {
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(SYNC_PERIOD_MS));
    if (!espNowUp) continue;
    uint32_t seq = startSeq;
    if (seq != sentStart) {
      sentStart = seq;
      RadioPacket p = {START_MAGIC, radioSession, seq, 0};
      portENTER_CRITICAL(&syncMux);
      p.t_us = startSharedUs;
      portEXIT_CRITICAL(&syncMux);
      for (int i = 0; i < START_REPEATS; i++) {
        esp_now_send(BCAST, (const uint8_t*)&p, sizeof(p));
        if (i + 1 < START_REPEATS) vTaskDelay(pdMS_TO_TICKS(2));
      }
      continue;
    }
    RadioPacket p = {SYNC_MAGIC, radioSession, ++syncSeq, 0};
    p.t_us = esp_timer_get_time();     // last thing before sending
    esp_now_send(BCAST, (const uint8_t*)&p, sizeof(p));
  }
}

// Club only: log sync gained / lost.
void watchSync() {
#if UNIT_CLUB
  static bool was = false;
  static unsigned long lastCheck = 0;
  if (millis() - lastCheck < 1000) return;
  lastCheck = millis();
  int64_t diff, spread, age;
  bool ok = syncEstimate(&diff, &spread, &age);
  if (ok != was) {
    if (ok) logf("sync: LOCKED to hip unit (spread %lld us)", (long long)spread);
    else logf("sync: LOST (no hip packet for %lld ms)", (long long)age);
    was = ok;
  }
#endif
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

// Sampler task only. [at] is the sample the swing starts on (the newest, or for a club
// following the hip, back-dated to the hip's start).
void startCapture(uint32_t at, bool byHip) {
  for (int a = 0; a < 3; a++) frozenBias[a] = bias[a];
  uint32_t pre = at < PRE_MS ? at : PRE_MS;
  captureStart = at - pre;
  captureEnd = at + CAPTURE_MS;
  captureByHip = byHip;
  state = ST_RECORDING;
#if !UNIT_CLUB
  // Tell the club, now: wake the radio task, which sends START straight away.
  portENTER_CRITICAL(&syncMux);
  startSharedUs = esp_timer_get_time();
  portEXIT_CRITICAL(&syncMux);
  startSeq = startSeq + 1;
  if (syncTask) xTaskNotifyGive(syncTask);
  snprintf(captureId, sizeof(captureId), "%08lx-%lu", (unsigned long)radioSession, (unsigned long)startSeq);
#else
  if (byHip) {
    portENTER_CRITICAL(&syncMux);
    uint32_t session = followSession, seq = followSeq;
    portEXIT_CRITICAL(&syncMux);
    snprintf(captureId, sizeof(captureId), "%08lx-%lu", (unsigned long)session, (unsigned long)seq);
  } else {
    captureId[0] = '\0';
  }
#endif
}

#if UNIT_CLUB
// Sampler task only: the hip's START arrived. Starts recording on the sample the hip
// started on (found through the shared clock), with the gyro bias from the club's own
// latest still stretch -- the golfer is over the ball, so the club is usually still too.
void followHipStart() {
  followStartPending = false;
  if (!followMode || state == ST_RECORDING) return;
  portENTER_CRITICAL(&syncMux);
  int64_t hipStart = followStartSharedUs;
  portEXIT_CRITICAL(&syncMux);

  int64_t diff;
  bool synced = syncEstimate(&diff, nullptr, nullptr);
  uint32_t lagMs = 0;
  if (synced) {
    int64_t ago = esp_timer_get_time() - (hipStart + diff);   // the hip's start, on this clock
    if (ago > 0) lagMs = (uint32_t)(ago / 1000);
    if (lagMs > FOLLOW_MAX_LAG_MS) lagMs = FOLLOW_MAX_LAG_MS;
  }
  if (lagMs > writeCount) lagMs = writeCount;

  if (streak >= 3) {
    int window = streak < ARM_BLOCKS ? streak : ARM_BLOCKS;
    float m[3], acc[3];
    recentMean(window, m, acc);
    for (int a = 0; a < 3; a++) bias[a] = m[a];
    biasValid = true;
  }
  startCapture(writeCount - lagMs, true);
  logf("follow: hip started the swing %lu ms ago, recording%s%s", (unsigned long)lagMs,
       synced ? "" : " (NOT synced -- not back-dated)", streak >= 3 ? "" : " (club wasn't still: older gyro bias)");
}
#endif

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
    // First sample's full local time: rebuild it from the 32-bit stamp, counting back
    // from now (the swing ended a moment ago, far less than the 71-minute wrap).
    int64_t now = esp_timer_get_time();
    int64_t firstLocal = now - (int64_t)(uint32_t)((uint32_t)now - swingBuf[0].t_us);
    swingSynced = toShared(firstLocal, &swingSyncStartUs);
    swingByHip = captureByHip;
    memcpy(swingCaptureId, captureId, sizeof(swingCaptureId));
    swingLen = n;
    swingId++;                 // last: readers key off this
    logf("swing #%lu recorded: %d samples%s", (unsigned long)swingId, n,
         swingSynced ? "" : " (NOT synced to the hip unit)");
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

  // Accelerometer calibration pose: a full second of still blocks, every one of them
  // started after the request (the first block after it is partly from before).
  if (accPoseRequest >= 0 && !accPoseDone) {
    if (accPoseFresh) { accPoseFresh = false; accPoseBlocks = 0; }
    accPoseBlocks++;
    if (accPoseBlocks > ACCEL_CAL_BLOCKS && streak >= ACCEL_CAL_BLOCKS) {
      float m[3], acc[3];
      recentMean(ACCEL_CAL_BLOCKS, m, acc);
      // The blocks hold corrected accel: undo the calibration in use, back to raw.
      for (int a = 0; a < 3; a++) accPoseResult[a] = acc[a] * accScale[a] + accOff[a];
      accPoseDone = true;
    }
  }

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
  } else if (state == ST_SETTLING && autoMode && !followMode && accPoseRequest < 0 && streak >= ARM_BLOCKS) {
    // (Not while a calibration pose is being measured: the box sits still on purpose.)
    startCapture(writeCount, false);  // calibrated from this hold; the app buzzes now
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

    if (accCalPending) {         // a new calibration from /accelcal (or cleared)
      for (int k = 0; k < 3; k++) {
        accOff[k] = pendingOff[k];
        accScale[k] = pendingScale[k];
        accInv[k] = 1.0f / pendingScale[k];
      }
      accCalPending = false;
    }

    sensors_event_t a, g, t;
    imu.getEvent(&a, &g, &t);
    float gx = g.gyro.x * RAD_TO_DEG, gy = g.gyro.y * RAD_TO_DEG, gz = g.gyro.z * RAD_TO_DEG;
    // Accelerometer calibration, before anything else sees the reading.
    float ax = (a.acceleration.x - accOff[0]) * accInv[0];
    float ay = (a.acceleration.y - accOff[1]) * accInv[1];
    float az = (a.acceleration.z - accOff[2]) * accInv[2];

    uint32_t idx = writeCount;
    Packed& p = ring[idx % RING_SAMPLES];
    p.t_us = (uint32_t)esp_timer_get_time();
    p.ax = pack(ax, ACCEL_UNITS_PER_MS2);
    p.ay = pack(ay, ACCEL_UNITS_PER_MS2);
    p.az = pack(az, ACCEL_UNITS_PER_MS2);
    p.gx = pack(gx, GYRO_UNITS_PER_DPS);
    p.gy = pack(gy, GYRO_UNITS_PER_DPS);
    p.gz = pack(gz, GYRO_UNITS_PER_DPS);
    writeCount = idx + 1;

    // Block accumulators (raw deg/s, bias included -- a constant bias has no wobble).
    bSum[0] += gx; bSum[1] += gy; bSum[2] += gz;
    bSq[0] += (double)gx * gx; bSq[1] += (double)gy * gy; bSq[2] += (double)gz * gz;
    bAcc[0] += ax; bAcc[1] += ay; bAcc[2] += az;

    if (manualTrigger && state != ST_RECORDING) {
      manualTrigger = false;
      startCapture(writeCount, false);
      logf("manual: recording");
    }
#if UNIT_CLUB
    if (followStartPending) followHipStart();
#endif

    if (state == ST_RECORDING && writeCount >= captureEnd) publishCapture();

    if (++bCount >= BLOCK_MS) {
      evaluateBlock();
      for (int k = 0; k < 3; k++) { bSum[k] = 0; bSq[k] = 0; bAcc[k] = 0; }
      bCount = 0;
    }
  }
}

// ---------------- accelerometer calibration ----------------
void sendJson(const String& body);       // in the HTTP section below

// {"ok":bool,"offset":[x,y,z],"scale":[x,y,z]}: the calibration being applied.
void accelCalJson(char* out, size_t size) {
  snprintf(out, size, "{\"ok\":%s,\"offset\":[%.4f,%.4f,%.4f],\"scale\":[%.5f,%.5f,%.5f]}",
           accCalOk ? "true" : "false", accOff[0], accOff[1], accOff[2], accScale[0], accScale[1], accScale[2]);
}

bool accelCalInLimits(const float off[3], const float scale[3]) {
  for (int a = 0; a < 3; a++) {
    if (!(fabsf(off[a]) <= ACCEL_CAL_MAX_OFFSET)) return false;     // also catches NaN
    if (!(scale[a] >= ACCEL_CAL_SCALE_MIN && scale[a] <= ACCEL_CAL_SCALE_MAX)) return false;
  }
  return true;
}

// Hands a calibration to the sampler and waits (a millisecond or two) until it's in use.
void applyAccelCal(const float off[3], const float scale[3], bool ok) {
  for (int a = 0; a < 3; a++) { pendingOff[a] = off[a]; pendingScale[a] = scale[a]; }
  accCalPending = true;
  unsigned long start = millis();
  while (accCalPending && millis() - start < 100) delay(1);
  accCalOk = ok;
}

// setup(), before the sampler starts: the stored calibration, if any (and sane).
void loadAccelCal() {
  Preferences prefs;
  float off[3], scale[3];
  bool found = false;
  if (prefs.begin("accelcal", true)) {     // fails (harmlessly) if never saved
    found = prefs.getBytesLength("off") == sizeof(off) && prefs.getBytesLength("scale") == sizeof(scale) &&
            prefs.getBytes("off", off, sizeof(off)) == sizeof(off) &&
            prefs.getBytes("scale", scale, sizeof(scale)) == sizeof(scale);
    prefs.end();
  }
  if (found && accelCalInLimits(off, scale)) {
    for (int a = 0; a < 3; a++) { accOff[a] = off[a]; accScale[a] = scale[a]; accInv[a] = 1.0f / scale[a]; }
    accCalOk = true;
    logf("accel cal: offset [%.4f %.4f %.4f] m/s^2, scale [%.5f %.5f %.5f]",
         off[0], off[1], off[2], scale[0], scale[1], scale[2]);
  } else {
    logf(found ? "accel cal: stored values out of range -- IGNORED, raw accelerometer"
               : "accel cal: none stored -- raw accelerometer");
  }
}

// Which face is straight up in a reading ("+X".."-Z"), or "" if none carries 0.9 g.
const char* upFace(const float r[3]) {
  static const char* names[6] = {"+X", "-X", "+Y", "-Y", "+Z", "-Z"};
  int best = 0;
  for (int a = 1; a < 3; a++) if (fabsf(r[a]) > fabsf(r[best])) best = a;
  if (fabsf(r[best]) < ACCEL_POSE_AXIS_G * STANDARD_G) return "";
  return names[best * 2 + (r[best] < 0 ? 1 : 0)];
}

void posesHave(char out[7]) {
  for (int i = 0; i < 6; i++) out[i] = poseHave[i] ? '1' : '0';
  out[6] = '\0';
}

// GET /accelcal?pose=0..5 | solve=1 | clear=1 (see ACCELEROMETER CALIBRATION at the top).
// Always 200 + JSON, so the app sees the reason when something's turned down.
void handleAccelCal() {
  char buf[400], cal[160], have[7];
  if (http.hasArg("clear")) {
    Preferences prefs;
    bool erased = prefs.begin("accelcal", false) && prefs.clear();
    prefs.end();
    const float off[3] = {0, 0, 0}, one[3] = {1, 1, 1};
    applyAccelCal(off, one, false);
    for (int i = 0; i < 6; i++) poseHave[i] = false;
    logf("accel cal: CLEARED%s -- raw accelerometer", erased ? "" : " (nothing stored, or NVS refused)");
    accelCalJson(cal, sizeof(cal));
    snprintf(buf, sizeof(buf), "{\"ok\":true,\"accel_cal\":%s}", cal);

  } else if (http.hasArg("solve")) {
    posesHave(have);
    if (strcmp(have, "111111") != 0) {
      snprintf(buf, sizeof(buf), "{\"ok\":false,\"reason\":\"missing_poses\",\"have\":\"%s\"}", have);
    } else {
      float off[3], scale[3];
      for (int a = 0; a < 3; a++) {
        float up = poseAcc[a * 2][a], down = poseAcc[a * 2 + 1][a];
        off[a] = (up + down) / 2;
        scale[a] = (up - down) / (2 * STANDARD_G);
      }
      const char* problem = nullptr;
      char axis = ' ';
      for (int a = 0; a < 3 && !problem; a++) {
        axis = "xyz"[a];
        if (!(fabsf(off[a]) <= ACCEL_CAL_MAX_OFFSET)) problem = "offset_out_of_range";
        else if (!(scale[a] >= ACCEL_CAL_SCALE_MIN && scale[a] <= ACCEL_CAL_SCALE_MAX)) problem = "scale_out_of_range";
      }
      if (!problem) {
        // NVS writes pause the flash cache: the sampler misses a few ms here. Fine
        // while the box sits on a table.
        Preferences prefs;
        bool saved = prefs.begin("accelcal", false) &&
                     prefs.putBytes("off", off, sizeof(off)) == sizeof(off) &&
                     prefs.putBytes("scale", scale, sizeof(scale)) == sizeof(scale);
        prefs.end();
        if (!saved) problem = "save_failed";
      }
      if (problem) {
        logf("accel cal: solve REFUSED (%s, axis %c) offset [%.4f %.4f %.4f] scale [%.5f %.5f %.5f]",
             problem, axis, off[0], off[1], off[2], scale[0], scale[1], scale[2]);
        snprintf(buf, sizeof(buf),
                 "{\"ok\":false,\"reason\":\"%s\",\"axis\":\"%c\",\"offset\":[%.4f,%.4f,%.4f],\"scale\":[%.5f,%.5f,%.5f]}",
                 problem, axis, off[0], off[1], off[2], scale[0], scale[1], scale[2]);
      } else {
        applyAccelCal(off, scale, true);
        for (int i = 0; i < 6; i++) poseHave[i] = false;   // the next calibration starts afresh
        logf("accel cal: SAVED offset [%.4f %.4f %.4f] m/s^2, scale [%.5f %.5f %.5f]",
             off[0], off[1], off[2], scale[0], scale[1], scale[2]);
        accelCalJson(cal, sizeof(cal));
        snprintf(buf, sizeof(buf), "{\"ok\":true,\"accel_cal\":%s}", cal);
      }
    }

  } else if (http.hasArg("pose")) {
    String ps = http.arg("pose");
    if (ps.length() != 1 || ps[0] < '0' || ps[0] > '5') {
      snprintf(buf, sizeof(buf), "{\"ok\":false,\"reason\":\"bad_pose\"}");
    } else {
      int pose = ps[0] - '0';
      accPoseDone = false;
      accPoseFresh = true;
      accPoseRequest = pose;           // last: the sampler starts counting from here
      unsigned long start = millis();
      while (!accPoseDone && millis() - start < ACCEL_POSE_WAIT_MS) delay(5);
      accPoseRequest = -1;
      posesHave(have);
      if (!accPoseDone) {
        logf("accel cal: pose %d REFUSED -- not still within %d ms", pose, ACCEL_POSE_WAIT_MS);
        snprintf(buf, sizeof(buf), "{\"ok\":false,\"pose\":%d,\"reason\":\"not_still\",\"have\":\"%s\"}", pose, have);
      } else {
        float r[3] = {accPoseResult[0], accPoseResult[1], accPoseResult[2]};
        float norm = sqrtf(r[0] * r[0] + r[1] * r[1] + r[2] * r[2]);
        int axis = pose / 2;
        float sign = (pose % 2 == 0) ? 1.0f : -1.0f;
        const char* reason = nullptr;
        if (norm < ACCEL_POSE_MIN_MS2 || norm > ACCEL_POSE_MAX_MS2) reason = "bad_magnitude";
        else if (sign * r[axis] < ACCEL_POSE_AXIS_G * STANDARD_G) reason = "wrong_side";
        if (!reason) {
          for (int a = 0; a < 3; a++) poseAcc[pose][a] = r[a];
          poseHave[pose] = true;
          posesHave(have);
        }
        logf("accel cal: pose %d %s [%.3f %.3f %.3f] |a| %.3f", pose, reason ? reason : "ok", r[0], r[1], r[2], norm);
        snprintf(buf, sizeof(buf),
                 "{\"ok\":%s,\"pose\":%d,%s%s%s\"acc\":[%.4f,%.4f,%.4f],\"norm\":%.4f,\"up\":\"%s\",\"have\":\"%s\"}",
                 reason ? "false" : "true", pose,
                 reason ? "\"reason\":\"" : "", reason ? reason : "", reason ? "\"," : "",
                 r[0], r[1], r[2], norm, upFace(r), have);
      }
    }

  } else {
    snprintf(buf, sizeof(buf), "{\"ok\":false,\"reason\":\"bad_request\"}");
  }
  sendJson(String(buf));
}

// ---------------- HTTP ----------------
// Health fields at the end: "heap" is free internal RAM now, "heap_min" the lowest
// it has been since boot, "low_mem" whether WiFi is likely short of room, "bufs"
// where the sample buffers live, "reset" why the board last restarted.
String statusJson() {
  unsigned long freeHeap = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  int64_t diff = 0, spread = 0, ageMs = -1;
  bool synced = UNIT_CLUB ? syncEstimate(&diff, &spread, &ageMs) : true;   // the hip IS the clock
  char cal[160];
  accelCalJson(cal, sizeof(cal));
  char buf[1024];
  snprintf(buf, sizeof(buf),
    "{\"unit\":\"%s\",\"gyro_dps\":%d,\"net\":\"%s\",\"ip\":\"%s\","
    "\"sync\":{\"ok\":%s,\"master\":%s,\"spread_us\":%lld,\"age_ms\":%lld,\"packets\":%lu,\"espnow\":%s},"
    "\"state\":\"%s\",\"auto\":%s,\"follow\":%s,\"still_ms\":%lu,\"arm_ms\":%d,\"swing\":%lu,"
    "\"hold_ms\":%lu,\"grav\":[%.3f,%.3f,%.3f],"
    "\"bias\":[%.3f,%.3f,%.3f],\"bias_ok\":%s,\"wobble\":%.2f,\"rate\":1000,\"dropped\":%lu,"
    "\"accel_cal\":%s,"
    "\"heap\":%lu,\"heap_min\":%lu,\"low_mem\":%s,\"bufs\":\"%s\",\"reset\":\"%s\"}",
    UNIT_NAME, GYRO_DPS, onHotspot ? "hotspot" : "own_ap",
    (onHotspot ? WiFi.localIP() : WiFi.softAPIP()).toString().c_str(),
    synced ? "true" : "false", UNIT_CLUB ? "false" : "true",
    (long long)spread, (long long)ageMs, (unsigned long)syncPackets, espNowUp ? "true" : "false",
    stateName(state), autoMode ? "true" : "false", followMode ? "true" : "false", (unsigned long)stillMs, ARM_MS,
    (unsigned long)swingId, (unsigned long)holdMs, holdAcc[0], holdAcc[1], holdAcc[2],
    bias[0], bias[1], bias[2], biasValid ? "true" : "false",
    lastWobble, (unsigned long)droppedSwings, cal,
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
  uint32_t t0 = n > 0 ? swingBuf[0].t_us : 0;
  float b0 = swingBias[0], b1 = swingBias[1], b2 = swingBias[2];

  char startUs[24];
  snprintf(startUs, sizeof(startUs), "%lld", (long long)swingSyncStartUs);
  http.setContentLength(CONTENT_LENGTH_UNKNOWN);
  http.sendHeader("Cache-Control", "no-cache, no-store, must-revalidate");
  http.sendHeader("X-Unit", UNIT_NAME);
  http.sendHeader("X-Sync-Start-Us", startUs);
  http.sendHeader("X-Synced", swingSynced ? "1" : "0");
  http.sendHeader("X-Trigger", swingByHip ? "hip" : "self");
  http.sendHeader("X-Capture", swingCaptureId);
  http.sendHeader("X-Swing", String((unsigned long)swingId));
  http.send(200, "text/csv", "");          // begin chunked transfer

  String batch;
  batch.reserve(2048);
  char ts[16], line[112];
  for (int i = 0; i < n; i++) {
    Packed& s = swingBuf[i];
    formatTimestamp((s.t_us - t0 + 500) / 1000, ts);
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
    "GET /follow?on=1|0 - club: record when the hip unit starts a swing\n"
    "GET /swing         - latest swing CSV\n"
    "GET /calibrate     - manual: gyro bias from the latest still window\n"
    "GET /accelcal?pose=0..5|solve=1|clear=1 - 6-position accelerometer calibration\n"
    "GET /capture       - manual: record now + return CSV\n"
    "GET /motion?ms=N&min=D - how it has been turning lately\n"
    "GET /log           - event log (survives restarts)\n"
    "GET /time          - shared clock now\n");
}

void handleStatus() { sendJson(statusJson()); }

// Shared clock now -- lets the app check the two units agree (or line them up itself
// if ESP-NOW sync isn't working).
void handleTime() {
  int64_t local = esp_timer_get_time(), shared;
  bool ok = toShared(local, &shared);
  char buf[160];
  snprintf(buf, sizeof(buf), "{\"unit\":\"%s\",\"sync_us\":%lld,\"synced\":%s,\"local_us\":%lld}",
           UNIT_NAME, (long long)shared, ok ? "true" : "false", (long long)local);
  sendJson(String(buf));
}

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

// Club: follow the hip unit's swing starts (both-sensors mode). Its own hands-free
// trigger goes off while following, so only the hip decides when a swing starts.
// The hip unit ignores this (it leads).
void handleFollow() {
#if UNIT_CLUB
  bool on = http.arg("on") != "0";
  if (on != followMode) logf("follow the hip unit: %s", on ? "ON" : "off");
  followMode = on;
  if (on) {
    autoMode = false;
    if (state != ST_RECORDING) state = ST_OFF;
  } else {
    followStartPending = false;
  }
#endif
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

// How the unit has been turning lately, straight from the ring: the app polls this
// while the golfer twirls and rocks the club. The sampler keeps writing meanwhile, but
// MOTION_MAX_MS leaves it over half a second before it reaches the oldest sample read.
void handleMotion() {
  long ms = http.hasArg("ms") ? http.arg("ms").toInt() : 3000;
  if (ms < 1) ms = 1;
  if (ms > MOTION_MAX_MS) ms = MOTION_MAX_MS;
  float minDps = http.arg("min").toFloat();
  float min2 = minDps * minDps;
  uint32_t end = writeCount;
  uint32_t n = end < (uint32_t)ms ? end : (uint32_t)ms;
  float b0 = bias[0], b1 = bias[1], b2 = bias[2];
  double sum[6] = {0, 0, 0, 0, 0, 0}, acc[3] = {0, 0, 0};
  uint32_t spin = 0;               // one sample per millisecond
  for (uint32_t i = end - n; i != end; i++) {
    const Packed& s = ring[i % RING_SAMPLES];
    acc[0] += s.ax; acc[1] += s.ay; acc[2] += s.az;
    float x = s.gx / GYRO_UNITS_PER_DPS - b0, y = s.gy / GYRO_UNITS_PER_DPS - b1, z = s.gz / GYRO_UNITS_PER_DPS - b2;
    if (x * x + y * y + z * z < min2) continue;
    spin++;
    sum[0] += x * x; sum[1] += x * y; sum[2] += x * z;
    sum[3] += y * y; sum[4] += y * z; sum[5] += z * z;
  }
  double k = n > 0 ? 1.0 / (n * ACCEL_UNITS_PER_MS2) : 0;
  char buf[320];
  snprintf(buf, sizeof(buf),
    "{\"ok\":true,\"ms\":%lu,\"spin_ms\":%lu,\"sum\":[%.1f,%.1f,%.1f,%.1f,%.1f,%.1f],\"acc\":[%.3f,%.3f,%.3f]}",
    (unsigned long)n, (unsigned long)spin, sum[0], sum[1], sum[2], sum[3], sum[4], sum[5],
    acc[0] * k, acc[1] * k, acc[2] * k);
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

// WiFi comings and goings (runs on the WiFi task; logf is safe there).
void onWifiEvent(arduino_event_id_t event) {
  switch (event) {
    case ARDUINO_EVENT_WIFI_AP_STACONNECTED:    logf("WiFi: phone joined"); break;
    case ARDUINO_EVENT_WIFI_AP_STADISCONNECTED: logf("WiFi: phone LEFT"); break;
    case ARDUINO_EVENT_WIFI_STA_GOT_IP:
      logf("WiFi: on hotspot, IP %s", WiFi.localIP().toString().c_str()); break;
    case ARDUINO_EVENT_WIFI_STA_DISCONNECTED:
      if (onHotspot) logf("WiFi: hotspot LOST -- reconnecting"); break;
    default: break;
  }
}

// Join the phone hotspot; on failure fall back to the sensor's own network.
bool startNetwork() {
  WiFi.onEvent(onWifiEvent);
  WiFi.persistent(false);
  WiFi.setHostname(HOSTNAME);          // before mode(), or some core versions ignore it
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  WiFi.begin(HOTSPOT_SSID, HOTSPOT_PASS);
  logf("WiFi: looking for hotspot '%s'...", HOTSPOT_SSID);
  unsigned long start = millis(), lastNote = start;
  while (WiFi.status() != WL_CONNECTED && millis() - start < HOTSPOT_WAIT_MS) {
    if (millis() - lastNote >= 10000) {
      lastNote = millis();
      logf("WiFi: still looking for hotspot '%s' (%lu s of %d)", HOTSPOT_SSID,
           (lastNote - start) / 1000, HOTSPOT_WAIT_MS / 1000);
    }
    drainLogToSerial();
    delay(100);
  }
  if (WiFi.status() == WL_CONNECTED) {
    onHotspot = true;
  } else {
    logf("WiFi: hotspot not found in %d s -- starting own network '%s'", HOTSPOT_WAIT_MS / 1000, AP_SSID);
    WiFi.disconnect(true);
    WiFi.mode(WIFI_AP);
    delay(200);
    bool ok = WiFi.softAP(AP_SSID, AP_PASS, AP_CHANNEL);
    IPAddress ip = WiFi.softAPIP();
    int tries = 0;
    while (ok && ip == IPAddress(0, 0, 0, 0) && tries < 30) { delay(100); ip = WiFi.softAPIP(); tries++; }
    if (!ok || ip == IPAddress(0, 0, 0, 0)) return false;
    logf("WiFi: own network '%s' up at http://%s", AP_SSID, ip.toString().c_str());
  }
  // Power saving delays packets by up to ~100 ms: off, for prompt answers and sync.
  WiFi.setSleep(false);

  if (MDNS.begin(HOSTNAME)) {
    MDNS.addService("http", "tcp", 80);
    MDNS.addService("hipsensor", "tcp", 80);
    MDNS.addServiceTxt("hipsensor", "tcp", "unit", UNIT_NAME);
    logf("mDNS: http://%s.local", HOSTNAME);
  } else {
    logf("mDNS failed to start (the app can still use the IP)");
  }
  startEspNow();
  return true;
}

// ---------------- setup / loop ----------------
void setup() {
  Serial.begin(115200);
  delay(1500);
  resetReason = describeReset(esp_reset_reason());
  logInit(resetReason);      // first, so everything after is logged
  radioSession = esp_random() | 1;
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
  loadAccelCal();            // before the sampler starts, which applies it

  if (!startNetwork()) {
    logf("No network could be started. Halting.");
    haltWithLog();
  }

  http.on("/",          handleRoot);
  http.on("/status",    handleStatus);
  http.on("/auto",      handleAuto);
  http.on("/follow",    handleFollow);
  http.on("/swing",     handleSwing);
  http.on("/calibrate", handleCalibrate);
  http.on("/accelcal",  handleAccelCal);
  http.on("/capture",   handleCapture);
  http.on("/motion",    handleMotion);
  http.on("/log",       handleLog);
  http.on("/time",      handleTime);
  http.begin();

  // Sampler on core 1 at high priority: it preempts the HTTP loop (also core 1)
  // every millisecond, so sampling never pauses while a swing is streaming out.
  // WiFi itself runs on core 0.
  xTaskCreatePinnedToCore(samplerTask, "sampler", 4096, nullptr, 5, nullptr, 1);
#if !UNIT_CLUB
  // Hip: clock broadcasts + swing starts on core 0 next to WiFi, so the 1 kHz sampler
  // is never delayed. The sampler wakes it the instant a recording starts.
  xTaskCreatePinnedToCore(syncSendTask, "syncsend", 3072, nullptr, 3, &syncTask, 0);
#endif

  logf("ready (%s) | free internal heap %lu", onHotspot ? "on phone hotspot" : "own network",
       (unsigned long)heap_caps_get_free_size(MALLOC_CAP_INTERNAL));
}

void loop() {
  http.handleClient();
  watchSync();
  drainLogToSerial();
  watchHealth();
  delay(2);
}