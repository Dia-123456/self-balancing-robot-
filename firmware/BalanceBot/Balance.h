// ============================================================================
// BALANCE BOT add-on for Grafito CANStepper fw 1.12.
// Included from GrafitoBalanceBot.ino right before setup(), so it can use the
// stock motor functions (beginVelocity, setDriverEnabled, paramApply, ...).
//
//   node 1 (board A, right wheel): phone link over BLE, balance controller,
//                                  drives its own motor and board B over CAN
//   node 2 (board B, left wheel):  plain CANStepper, obeys MOVE_VEL from A
//
// The controller is a line-for-line port of algorithm/balance_controller.py
// (tested in algorithm/simulate.py). Keep the two in step.
//
// Serial (USB, 115200) text commands, handled on this board only:
//   role A | role B   set node id + wheel direction, save, restart
//   info              print role, settings and gains
//   plot on | off     100 Hz "# P ..." stream for tools/live_plot.py
// Everything else on the serial line is the stock serial-to-CAN bridge.
// ============================================================================
#pragma once
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLE2902.h>

namespace bot {

// ---------- phone link (same UUIDs and messages as the existing app) ----------
static const char *DEVICE_NAME = "GrafitoBalance";
static const char *SVC_UUID    = "7a1e0001-6c3b-4b1a-9a2e-6b616c616e63";
static const char *RX_UUID     = "7a1e0002-6c3b-4b1a-9a2e-6b616c616e63";  // phone -> robot
static const char *TX_UUID     = "7a1e0003-6c3b-4b1a-9a2e-6b616c616e63";  // robot -> phone

// phone -> robot, little-endian
enum : uint8_t {
  MSG_TILT  = 0x01,  // f32 pitch_deg, f32 rate_dps, i16 drive_dps, i16 turn_dps
  MSG_ARM   = 0x02,  // u8 on
  MSG_PARAM = 0x03,  // u8 id, f32 value
  MSG_SAVE  = 0x04,  // save settings to flash
  MSG_ZERO  = 0x05,  // current pitch becomes "upright" (trim)
  MSG_MOTOR = 0x06,  // u8 motor (1 = A, 2 = B), u8 enable, f32 deg/s   (motor test, resend < 500 ms)
};

// MSG_PARAM ids. 0..6 are the ones the existing app already sends.
enum : uint8_t {
  BP_KP = 0, BP_KI, BP_KD, BP_KV, BP_TRIM, BP_MAX_SPEED, BP_FALL_ANGLE,
  BP_KX, BP_R_MM, BP_MAX_ACCEL, BP_MODE, BP_I_LIMIT, BP_ARM_ANGLE, BP_COUNT
};

enum : uint8_t { IDLE = 0, BALANCING = 1, FALLEN = 2, LINK_LOST = 3, RUNAWAY = 4 };
enum : uint8_t { MODE_ACCEL = 0, MODE_VEL = 1 };

// ---------- settings (defaults = the simulated, tuned ones) ----------
struct Config {
  uint32_t mode     = MODE_ACCEL;
  float R_mm        = 60.0f;     // axle -> centre of mass. Measure it.
  float kp          = 400.0f;    // accel mode: deg/s^2 per mm
  float ki          = 300.0f;    //             deg/s^2 per mm*s
  float kd          = 60.0f;     //             deg/s^2 per mm/s
  float i_limit     = 3000.0f;   // max |Ki * integral|
  float kv          = 0.004f;    // deg of lean per deg/s of wheel speed (0 = off)
  float kx          = 0.004f;    // deg of lean per deg of wheel travel  (0 = off)
  float max_lean    = 6.0f;      // clamp on theta0
  float max_speed   = 900.0f;    // deg/s (150 rpm). Never above SAFE_MAX_SPEED.
  float max_accel   = 20000.0f;  // deg/s^2. The notes say 1440: too low to recover beyond ~6 deg.
  float fall_angle  = 45.0f;
  float arm_angle   = 10.0f;     // balancing starts only when held within this of upright
  float trim        = 0.0f;      // phone pitch when the robot is upright
};
// Velocity mode: Ki does the job Kp does in acceleration mode.
static const float VEL_KP = 60.0f, VEL_KI = 400.0f, VEL_KD = 0.0f, VEL_I_LIMIT = 9600.0f;

static const float    LINK_TIMEOUT_S = 0.15f;
static const float    RUNAWAY_S      = 1.5f;
static const uint32_t LOOP_US        = 5000;    // 200 Hz
static const uint32_t RUN_CURRENT    = 63;      // % : 1.2 A motor / 1.915 A full scale
static const uint32_t HOLD_CURRENT   = 30;
static const uint32_t B_TIMEOUT_MS   = 300;     // board B stops if board A goes quiet

// Hard speed caps. Nothing from the phone or from saved settings can exceed these.
static const float SAFE_MAX_SPEED = 900.0f;     // deg/s (150 rpm), balancing. Sim needs at most ~142 rpm.
static const float TEST_MAX_DPS   = 600.0f;     // deg/s (100 rpm), motor test
static const float TEST_ACCEL     = 720.0f;     // deg/s^2, motor test: about 1 s to reach 100 rpm
static const float MAX_DRIVE_DPS  = 300.0f;     // joystick forward/back
static const float MAX_TURN_DPS   = 200.0f;     // joystick turn

Config C;
Preferences botPrefs;

inline float clampf(float x, float lim) { return x < -lim ? -lim : (x > lim ? lim : x); }
inline float rad(float d) { return d * (float)M_PI / 180.0f; }

// ---------- the controller (port of balance_controller.py) ----------
struct Out {
  uint8_t state = IDLE;
  float theta = 0, theta0 = 0, rsin = 0, error = 0, p = 0, i = 0, d = 0, output = 0;
  float wheelSpeed = 0, wheelAccel = 0;
};

struct Controller {
  bool armed = false;
  uint8_t state = IDLE;
  float integral = 0;      // mm*s
  float wheelSpeed = 0;    // deg/s, sent to both motors
  float wheelPos = 0;      // deg travelled since balancing started
  float pinnedS = 0;

  void reset(uint8_t s) { state = s; integral = 0; wheelSpeed = 0; wheelPos = 0; pinnedS = 0; }
  void arm(bool on) { armed = on; reset(IDLE); }            // also clears FALLEN / LINK_LOST
  void stop(uint8_t s) { reset(s); armed = false; }         // must be re-armed by the user

  Out step(float dt, float pitch, float rate, float sampleAge, float drive) {
    Out o;
    float theta = pitch - C.trim;
    o.theta = theta;
    o.rsin = C.R_mm * sinf(rad(theta));

    // state machine
    bool fresh = sampleAge <= LINK_TIMEOUT_S;
    if (!armed) {
      // stay IDLE, or show FALLEN / LINK_LOST until re-armed
    } else if (state == BALANCING) {
      if (!fresh) stop(LINK_LOST);
      else if (fabsf(theta) > C.fall_angle) stop(FALLEN);
    } else if (fresh && fabsf(theta) < C.arm_angle) {
      reset(BALANCING);                                     // armed and held near upright: go
    }
    o.state = state;
    if (state != BALANCING) return o;

    // error: horizontal offset of the centre of mass from the axle (mm)
    wheelPos += wheelSpeed * dt;
    if (drive != 0) wheelPos = 0;                           // driving: hold a speed, not a place
    float theta0 = clampf(-(C.kv * (wheelSpeed - drive) + C.kx * wheelPos), C.max_lean);
    o.theta0 = theta0;
    float e = C.R_mm * (sinf(rad(theta0)) - sinf(rad(theta)));
    o.error = e;
    float de = -C.R_mm * cosf(rad(theta)) * rad(rate);      // from the gyro

    // PID with anti-windup
    float p = C.kp * e;
    float d = C.kd * de;
    float lim = (C.mode == MODE_ACCEL) ? C.max_accel : C.max_speed;
    float pinned = p + C.ki * integral + d;
    if (fabsf(pinned) < lim || (pinned > 0) != (e > 0)) integral += e * dt;
    if (C.ki != 0) integral = clampf(integral, C.i_limit / C.ki);
    float i = C.ki * integral;
    float output = p + i + d;
    o.p = p; o.i = i; o.d = d; o.output = output;

    // to the wheels: they roll toward the lean, hence -output
    float accel;
    if (C.mode == MODE_ACCEL) {
      accel = clampf(-output, C.max_accel);
      wheelSpeed = clampf(wheelSpeed + accel * dt, C.max_speed);
    } else {
      float target = clampf(-output, C.max_speed);
      float dv = clampf(target - wheelSpeed, C.max_accel * dt);
      accel = dv / dt;
      wheelSpeed += dv;
    }
    o.wheelSpeed = wheelSpeed;
    o.wheelAccel = accel;

    pinnedS = (fabsf(wheelSpeed) >= 0.98f * C.max_speed) ? pinnedS + dt : 0.0f;
    if (pinnedS > RUNAWAY_S) { stop(RUNAWAY); o.state = RUNAWAY; o.wheelSpeed = 0; }
    return o;
  }
};

Controller ctl;
Out last;

// ---------- phone input (written from the BLE task) ----------
volatile float rxPitch = 0, rxRate = 0, rxDrive = 0, rxTurn = 0;
volatile uint32_t rxMs = 0;
volatile bool hasSample = false, connected = false;
volatile uint32_t rxCount = 0, notifyCount = 0;   // diagnostics for "info"
volatile bool armReq = false, disarmReq = false, saveReq = false, zeroReq = false;
// Gains and motor tests are queued here and applied in the main loop, never
// from the BLE task (they touch the stepper and the TMC driver).
volatile bool paramReq[BP_COUNT] = {};
volatile float paramVal[BP_COUNT] = {};
volatile bool motorReq[3] = {};          // [1] = A, [2] = B
volatile bool motorReqEn[3] = {};
volatile float motorReqDps[3] = {};

// ---------- board B (node 2) over CAN ----------
static const uint8_t NODE_B = 2;
volatile float measBdps = NAN;          // from B's MOTION telemetry
volatile uint32_t measBms = 0;

void canRaw(uint8_t node, uint8_t msg, const void *data, uint8_t len) {
  twai_message_t m = {};
  m.identifier = ((uint32_t)node << 6) | msg;
  m.data_length_code = len;
  if (len) memcpy(m.data, data, len);
  twai_transmit(&m, 0);                  // never block the control loop
}
void setParamB(uint8_t id, uint32_t u) { uint8_t p[5] = { id }; memcpy(p + 1, &u, 4); canRaw(NODE_B, CMD_SET_PARAM, p, 5); }
void setParamB(uint8_t id, float f)    { uint8_t p[5] = { id }; memcpy(p + 1, &f, 4); canRaw(NODE_B, CMD_SET_PARAM, p, 5); }
void velB(float dps)    { canRaw(NODE_B, CMD_MOVE_VEL, &dps, 4); }
void enableB(bool on)   { uint8_t b = on ? 1 : 0; canRaw(NODE_B, CMD_ENABLE, &b, 1); }

void setLocalU(uint8_t id, uint32_t u) { ParamValue v; v.u = u; paramApply(id, v); }
void setLocalF(uint8_t id, float f)    { ParamValue v; v.f = f; paramApply(id, v); }

// Wheel speeds, + = forward on both (board B has invert_dir = 1).
float cmdA = 0, cmdB = 0;
void drive(float right, float left) {
  cmdA = right; cmdB = left;
  beginVelocity(right);                  // board A = right wheel
  velB(left);                            // board B = left wheel
}

// The encoder follows invert_dir, so both readouts are already + = forward.
float measuredA() { return pidVelFilt; }
float measuredB() {
  if (isnan(measBdps) || millis() - measBms > 500) return NAN;
  return measBdps;
}

// Motor settings for balancing / testing. Board B's are re-sent a few times
// because a CAN frame can be lost while the bus is busy.
void configureLocal(float accel) {
  setLocalU(P_ENDSTOP_ENABLE, 0);
  setLocalU(P_STANDSTILL_MODE, 0);       // hold, don't freewheel
  setLocalU(P_STEALTHCHOP, 0);           // SpreadCycle: more torque
  setLocalU(P_RUN_CURRENT, RUN_CURRENT);
  setLocalU(P_HOLD_CURRENT, HOLD_CURRENT);
  setLocalF(P_ACCELERATION, accel);
}
void configureB(float accel) {
  setParamB(P_ENDSTOP_ENABLE, (uint32_t)0);
  setParamB(P_STANDSTILL_MODE, (uint32_t)0);
  setParamB(P_STEALTHCHOP, (uint32_t)0);
  setParamB(P_RUN_CURRENT, RUN_CURRENT);
  setParamB(P_HOLD_CURRENT, HOLD_CURRENT);
  setParamB(P_ACCELERATION, accel);
  setParamB(P_VEL_TIMEOUT_MS, B_TIMEOUT_MS);
  setParamB(P_FAST_RATE_HZ, (uint32_t)20);   // speed readout for the app
}

bool motorsOn = false;                   // balancing owns the motors
uint32_t bConfigUntilMs = 0, bOffUntilMs = 0, bServiceMs = 0;

void motorsStart() {
  configureLocal(C.max_accel);
  setDriverEnabled(true);
  motorsOn = true;
  bConfigUntilMs = millis() + 500;
  bOffUntilMs = 0;
}
void motorsStop() {
  drive(0, 0);
  setDriverEnabled(false);
  motorsOn = false;
  bOffUntilMs = millis() + 1000;
}
void serviceB() {                        // every 100 ms
  uint32_t now = millis();
  if (now - bServiceMs < 100) return;
  bServiceMs = now;
  if (motorsOn) {
    if ((int32_t)(bConfigUntilMs - now) > 0) configureB(C.max_accel);
    enableB(true);
  } else if ((int32_t)(bOffUntilMs - now) > 0) {
    velB(0); enableB(false);
  }
}

// ---------- motor test (phone MSG_MOTOR; the laptop uses the serial bridge) ----------
bool testOn[3] = {false, false, false};  // [1] = A, [2] = B
float testDps[3] = {0, 0, 0};
uint32_t testMs = 0;

void motorTest(uint8_t m, bool en, float dps) {
  if (m < 1 || m > 2 || ctl.state == BALANCING) return;
  testMs = millis();
  if (en != testOn[m]) {
    if (m == 1) { if (en) configureLocal(TEST_ACCEL); setDriverEnabled(en); }
    else        { if (en) configureB(TEST_ACCEL); enableB(en); }
    testOn[m] = en;
  }
  testDps[m] = en ? clampf(dps, TEST_MAX_DPS) : 0.0f;
  if (m == 1) beginVelocity(testDps[1]); else velB(testDps[2]);
}
void serviceTest() {
  if (!testOn[1] && !testOn[2]) return;
  if (millis() - testMs > 500 || ctl.state == BALANCING) {   // phone went quiet
    for (uint8_t m = 1; m <= 2; m++) if (testOn[m]) motorTest(m, false, 0);
    Serial.println("# motor test: no command for 500 ms, stopped");
  }
}

// ---------- settings in flash ----------
void loadConfig() {
  botPrefs.begin("bbot", true);
  if (botPrefs.getBytesLength("cfg") == sizeof(Config)) botPrefs.getBytes("cfg", &C, sizeof(Config));
  botPrefs.end();
  if (!(C.max_speed <= SAFE_MAX_SPEED)) C.max_speed = SAFE_MAX_SPEED;   // also catches NaN
}
void saveConfig() {
  botPrefs.begin("bbot", false);
  botPrefs.putBytes("cfg", &C, sizeof(Config));
  botPrefs.end();
}

void setParam(uint8_t id, float v) {
  if (!isfinite(v)) return;
  switch (id) {
    case BP_KP: C.kp = v; break;                 case BP_KI: C.ki = v; break;
    case BP_KD: C.kd = v; break;                 case BP_KV: C.kv = v; break;
    case BP_TRIM: C.trim = v; break;             case BP_MAX_SPEED: C.max_speed = fminf(fabsf(v), SAFE_MAX_SPEED); break;
    case BP_FALL_ANGLE: C.fall_angle = v; break; case BP_KX: C.kx = v; break;
    case BP_R_MM: if (v > 0) C.R_mm = v; break;  case BP_I_LIMIT: C.i_limit = fabsf(v); break;
    case BP_ARM_ANGLE: C.arm_angle = v; break;
    case BP_MAX_ACCEL:
      if (v > 0) C.max_accel = v;
      if (motorsOn) { setLocalF(P_ACCELERATION, C.max_accel); setParamB(P_ACCELERATION, C.max_accel); }
      break;
    case BP_MODE: {                              // switching mode loads that mode's default gains
      uint32_t m = v >= 0.5f ? MODE_VEL : MODE_ACCEL;
      if (m == C.mode) break;
      Config d;
      C.mode = m;
      if (m == MODE_VEL) { C.kp = VEL_KP; C.ki = VEL_KI; C.kd = VEL_KD; C.i_limit = VEL_I_LIMIT; }
      else { C.kp = d.kp; C.ki = d.ki; C.kd = d.kd; C.i_limit = d.i_limit; }
      ctl.integral = 0;
      break;
    }
  }
}

// ---------- BLE ----------
BLECharacteristic *tx = nullptr;

class RxCb : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    String v = c->getValue();
    const uint8_t *d = (const uint8_t *)v.c_str();
    size_t n = v.length();
    if (n < 1) return;
    float f;
    switch (d[0]) {
      case MSG_TILT:
        if (n >= 13) {
          int16_t dr, tu;
          memcpy(&f, d + 1, 4); rxPitch = f;
          memcpy(&f, d + 5, 4); rxRate = f;
          memcpy(&dr, d + 9, 2); memcpy(&tu, d + 11, 2);
          rxDrive = clampf(dr, MAX_DRIVE_DPS); rxTurn = clampf(tu, MAX_TURN_DPS);
          rxMs = millis(); hasSample = true; rxCount++;
        }
        break;
      case MSG_ARM:   if (n >= 2) { if (d[1]) armReq = true; else disarmReq = true; } break;
      case MSG_PARAM:
        if (n >= 6 && d[1] < BP_COUNT) { memcpy(&f, d + 2, 4); paramVal[d[1]] = f; paramReq[d[1]] = true; }
        break;
      case MSG_SAVE:  saveReq = true; break;
      case MSG_ZERO:  zeroReq = true; break;
      case MSG_MOTOR:
        if (n >= 7 && d[1] >= 1 && d[1] <= 2) {
          memcpy(&f, d + 3, 4);
          motorReqEn[d[1]] = d[2] != 0; motorReqDps[d[1]] = f; motorReq[d[1]] = true;
        }
        break;
    }
  }
};
class SrvCb : public BLEServerCallbacks {
  void onConnect(BLEServer *) override { connected = true; }
  void onDisconnect(BLEServer *s) override {
    connected = false; disarmReq = true;
    s->getAdvertising()->start();        // let the phone reconnect
  }
};

// Status to the phone, 20 Hz. Bytes 0..29 are what the existing app reads.
void notify() {
  if (!connected || !tx) return;
  uint8_t b[54];
  float tilt = rxPitch - C.trim, mA = measuredA(), mB = measuredB();
  float spd = ctl.wheelSpeed;
  b[0] = ctl.state;
  memcpy(b + 1, &tilt, 4);
  memcpy(b + 5, &spd, 4);
  memcpy(b + 9, &C.trim, 4);
  b[13] = ctl.armed ? 1 : 0;
  memcpy(b + 14, &cmdA, 4);
  memcpy(b + 18, &cmdB, 4);
  memcpy(b + 22, &mA, 4);
  memcpy(b + 26, &mB, 4);
  // new: for the theta / R*sin(theta) / integral plots
  memcpy(b + 30, &last.rsin, 4);
  memcpy(b + 34, &last.p, 4);
  memcpy(b + 38, &last.i, 4);
  memcpy(b + 42, &last.d, 4);
  memcpy(b + 46, &last.theta0, 4);
  memcpy(b + 50, &last.wheelAccel, 4);
  tx->setValue(b, sizeof(b));
  tx->notify();
  notifyCount++;
}

void bleSetup() {
  BLEDevice::init(DEVICE_NAME);
  BLEDevice::setMTU(64);
  BLEServer *srv = BLEDevice::createServer();
  srv->setCallbacks(new SrvCb());
  BLEService *svc = srv->createService(SVC_UUID);
  BLECharacteristic *rx = svc->createCharacteristic(
      RX_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  rx->setCallbacks(new RxCb());
  tx = svc->createCharacteristic(TX_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  tx->addDescriptor(new BLE2902());
  svc->start();
  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SVC_UUID);
  adv->setScanResponse(true);
  adv->setMinPreferred(0x06);            // ask for a 7.5 ms connection interval
  adv->setMaxPreferred(0x0C);
  BLEDevice::startAdvertising();
}

// ---------- main loop pieces ----------
bool isA() { return nodeId == 1; }
bool plotOn = false;
uint32_t lastLoopUs = 0, lastNotifyMs = 0, lastPlotMs = 0;

void controlTick(float dt) {
  if (zeroReq) { C.trim = rxPitch; zeroReq = false; }
  if (saveReq) { saveConfig(); saveReq = false; Serial.println("# settings saved"); }
  if (disarmReq) { disarmReq = armReq = false; ctl.arm(false); }
  if (armReq) {
    armReq = false;
    for (uint8_t m = 1; m <= 2; m++) testOn[m] = false;   // balancing takes over the motors
    ctl.arm(true);
  }
  for (uint8_t id = 0; id < BP_COUNT; id++)
    if (paramReq[id]) { paramReq[id] = false; setParam(id, paramVal[id]); }
  for (uint8_t m = 1; m <= 2; m++)
    if (motorReq[m]) { motorReq[m] = false; motorTest(m, motorReqEn[m], motorReqDps[m]); }

  float age = hasSample ? (millis() - rxMs) * 1e-3f : 1e9f;
  bool wasBalancing = ctl.state == BALANCING;
  last = ctl.step(dt, rxPitch, rxRate, age, rxDrive);

  if (last.state == BALANCING) {
    if (!motorsOn) motorsStart();
    drive(last.wheelSpeed - rxTurn, last.wheelSpeed + rxTurn);
  } else if (motorsOn) {
    motorsStop();
    static const char *names[] = {"idle", "balancing", "FELL OVER", "LINK LOST", "RAN AT THE SPEED LIMIT"};
    Serial.printf("# balance stopped: %s\n", names[last.state < 5 ? last.state : 0]);
  }
  if (!wasBalancing && last.state == BALANCING) Serial.println("# balancing");
}

void printInfo() {
  Serial.printf("# ROLE %s: node %u, %s wheel, invert_dir=%u, vel_timeout=%u ms\n",
                isA() ? "A" : (nodeId == 2 ? "B" : "?"), nodeId,
                isA() ? "right" : "left", (unsigned)pu(P_INVERT_DIR), (unsigned)pu(P_VEL_TIMEOUT_MS));
  if (!isA()) return;
  Serial.printf("# BALANCE mode=%s R=%.0fmm Kp=%.1f Ki=%.1f Kd=%.1f Ilim=%.0f Kv=%.4f Kx=%.4f\n",
                C.mode == MODE_ACCEL ? "acceleration" : "velocity", C.R_mm, C.kp, C.ki, C.kd,
                C.i_limit, C.kv, C.kx);
  Serial.printf("# BALANCE max_speed=%.0f deg/s (%.0f rpm) max_accel=%.0f deg/s^2 fall=%.0f arm=%.0f trim=%.2f\n",
                C.max_speed, C.max_speed / 6.0f, C.max_accel, C.fall_angle, C.arm_angle, C.trim);
  Serial.printf("# PHONE connected=%u tilt packets=%lu last pitch=%.2f (%lu ms ago) status sent=%lu state=%u\n",
                connected ? 1u : 0u, (unsigned long)rxCount, rxPitch,
                hasSample ? (unsigned long)(millis() - rxMs) : 0ul, (unsigned long)notifyCount, ctl.state);
}

}  // namespace bot

// ============================================================================
// Hooks called from GrafitoBalanceBot.ino
// ============================================================================
static void botSetup() {
  // This robot has no endstop: the stock boot default (enabled, GPIO8 pulled up)
  // would read as "pressed" and block every move.
  params[P_ENDSTOP_ENABLE].u = 0;
  if (bot::isA()) {
    bot::loadConfig();
    bot::bleSetup();
  }
  bot::printInfo();
}

static void botLoop() {
  if (!bot::isA()) return;                 // board B just follows CAN commands
  uint32_t now = micros();
  if (now - bot::lastLoopUs >= bot::LOOP_US) {
    float dt = (now - bot::lastLoopUs) * 1e-6f;
    if (dt > 0.02f) dt = 0.02f;
    bot::lastLoopUs = now;
    bot::controlTick(dt);
  }
  static bool wasConnected = false;
  if (bot::connected != wasConnected) {
    wasConnected = bot::connected;
    Serial.println(wasConnected ? "# phone connected" : "# phone disconnected");
  }
  bot::serviceB();
  bot::serviceTest();
  uint32_t ms = millis();
  if (ms - bot::lastNotifyMs >= 50) { bot::lastNotifyMs = ms; bot::notify(); }
  if (bot::plotOn && ms - bot::lastPlotMs >= 10) {
    bot::lastPlotMs = ms;
    const bot::Out &o = bot::last;
    Serial.printf("# P %lu %.3f %.3f %.3f %.3f %.1f %.1f %.1f %.1f %.1f %u\n", (unsigned long)ms,
                  o.theta, o.theta0, o.rsin, o.error, o.p, o.i, o.d, o.wheelSpeed, o.wheelAccel, o.state);
  }
}

static void botOnCanFrame(const twai_message_t &rx) {
  if (rx.rtr || rx.data_length_code < 4) return;
  if (rx.identifier == (((uint32_t)bot::NODE_B << 6) | TEL_MOTION)) {
    float v; memcpy(&v, rx.data, 4);
    bot::measBdps = v; bot::measBms = millis();
  }
}

static bool botSerialCommand(const char *line) {
  if (!strncmp(line, "role ", 5)) {
    char r = line[5] & ~0x20;              // upper case
    if (r != 'A' && r != 'B') { Serial.println("# role A or role B"); return true; }
    stopImmediate();
    setDriverEnabled(false);
    ParamValue v;
    v.u = (r == 'A') ? 1 : 2; params[P_NODE_ID] = v;
    v.u = (r == 'A') ? 0 : 1; params[P_INVERT_DIR] = v;   // motors face opposite ways
    paramsSaveNvs();
    Serial.printf("# role %c saved (node %u). Restarting...\n", r, (unsigned)params[P_NODE_ID].u);
    Serial.flush();
    delay(200);
    ESP.restart();
    return true;
  }
  if (!strcmp(line, "info")) { bot::printInfo(); return true; }
  if (!strcmp(line, "plot on"))  { bot::plotOn = true;  return true; }
  if (!strcmp(line, "plot off")) { bot::plotOn = false; return true; }
  return false;
}
