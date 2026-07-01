# Ideal Setup vs What We Are Building Now

---

## The Ideal Setup (Production)

```
Real Motor Sensors (Temperature, RPM, Voltage...)
        │
        ▼
Straton PLC (real physical tags: Motor_Temp, Motor_RPM...)
        │
        ▼
t5ws WebSocket (pushes live changes on port 11231)
        │
        ▼
Our Java Edge Runtime
  ├── Reads io-map.json  ──► knows WHICH tags to subscribe to
  ├── Subscribes to those tags via WebSocket
  ├── Feeds live values into ONNX Model
  └── Sends predictions to Dashboard
```

**The config file (`io-map.json`) inside the model package says:**
```json
"source": "Motor_Temp"  → feeds to model as "temperature"
"source": "Motor_RPM"   → feeds to model as "rpm"
```

---

## What We Are Building Now (Staging)

The code is **identical**. Only the config is different.

```
No physical motor (staging device)
        │
        ▼
Straton PLC (generic test tags: Test_Reg_1 to Test_Reg_6)
  → We manually write test values into them to simulate a motor
        │
        ▼
t5ws WebSocket (same port 11231, same protocol)
        │
        ▼
Our Java Edge Runtime
  ├── Reads io-map.json  ──► now points to Test_Reg_1, Test_Reg_2...
  ├── Subscribes to those tags via WebSocket
  ├── Feeds values into ONNX Motor Model
  └── Sends predictions to Dashboard
```

**The config file (`io-map.json`) now says:**
```json
"source": "Test_Reg_1"  → feeds to model as "temperature"
"source": "Test_Reg_2"  → feeds to model as "rpm"
```

---

## The Only Difference

| | Ideal (Production) | Now (Staging) |
|---|---|---|
| **Data Source** | Real motor sensors | Test registers |
| **PLC Tags** | `Motor_Temp`, `Motor_RPM` | `Test_Reg_1`, `Test_Reg_2` |
| **io-map.json** | Points to real tags | Points to test tags |
| **Java Code** | ✅ Exactly the same | ✅ Exactly the same |
| **WebSocket** | ✅ Same port 11231 | ✅ Same port 11231 |
| **ONNX Model** | ✅ Same model | ✅ Same model |

---

## What We Need To Build

1. **WebSocket Client** inside our Java runtime that connects to port `11231`
2. **Live Tag Cache** that stores the latest value for each subscribed variable
3. **Periodic Scheduler** that every 1 second reads from the cache and runs the ONNX model
4. **Dashboard API** that exposes the latest predictions via a REST endpoint

---

## Detailed Protocol Architecture

### Full System Protocol Map

```
┌──────────────────────────────────────────────────────────────────────┐
│                         WP500 DEVICE (192.168.1.76)                  │
│                                                                      │
│  ┌───────────────────────────────────────────────────────┐           │
│  │ HARDWARE LAYER                                        │           │
│  │  Physical Pins (Analog Inputs, Digital I/O)          │           │
│  │  Protocol: Raw electrical signals (0-24V, 4-20mA)   │           │
│  └────────────────────────┬──────────────────────────────┘           │
│                           │                                          │
│                           ▼                                          │
│  ┌───────────────────────────────────────────────────────┐           │
│  │ STRATON PLC (t5run) — Port 1200 (IDE) / 20000 (DNP3) │           │
│  │  Protocol: IEC 61131-3 Structured Text                │           │
│  │  Role: Runs control logic, scales raw sensor values   │           │
│  │  Output: Named PLC variables (Test_Reg_1 = 45.2)     │           │
│  └────────────────────────┬──────────────────────────────┘           │
│                           │                                          │
│           ┌───────────────┘                                          │
│           │                                                          │
│           ▼                                                          │
│  ┌────────────────────────────────────────────────────────┐          │
│  │ t5ws WEBSOCKET GATEWAY — Port 11231                    │          │
│  │  Protocol: WebSocket + Custom Straton JSON             │          │
│  │  Role: Mirrors PLC memory, pushes changes on-demand   │          │
│  │                                                        │          │
│  │  Subscribe Command:                                    │          │
│  │  {"cmd":"subscribe2","param":{"period":1000},          │          │
│  │   "data":[{"name":"app.Test_Reg_1"}]}                  │          │
│  │                                                        │          │
│  │  Push Response (read2):                               │          │
│  │  {"cmd":"read2","data":[                               │          │
│  │    {"name":"app.Test_Reg_1","value":"45.2"}]}          │          │
│  └────────────────────────┬───────────────────────────────┘          │
│                           │                                          │
│           ┌───────────────┘                                          │
│           ▼                                                          │
│  ┌────────────────────────────────────────────────────────┐          │
│  │ LEGACY WP500 APP (WP500_application.jar)               │          │
│  │  Protocol: Internal Java (reads t5ws, writes MQTT/DNP3)│          │
│  │  Role: Tag translation, cloud publishing               │          │
│  │                                                        │          │
│  │  Also writes to:                                       │          │
│  │  ├── MQTT (cloud dashboards)                           │          │
│  │  ├── DNP3 (SCADA master 192.168.1.199)                 │          │
│  │  └── SQLite DB (store-and-forward buffer)             │          │
│  └────────────────────────────────────────────────────────┘          │
│                                                                      │
│  ┌────────────────────────────────────────────────────────┐          │
│  │ OUR AI EDGE RUNTIME (Port 8081)             [NEW]      │          │
│  │  Also reads from t5ws independently                    │          │
│  │  Protocol: WebSocket (reads) + REST HTTP (outputs)    │          │
│  │  Role: AI inference, prediction publishing             │          │
│  │                                                        │          │
│  │  Flow:                                                 │          │
│  │  t5ws ──► Live Tag Cache ──► io-map.json ──► ONNX     │          │
│  │                                          └──► REST API │          │
│  └────────────────────────────────────────────────────────┘          │
└──────────────────────────────────────────────────────────────────────┘
```

---

### Protocol Role Summary

| Protocol | Layer | Port | Direction | Used By | We Use It? |
|---|---|---|---|---|---|
| Raw Signal (4-20mA) | Hardware | — | Sensor → PLC | Straton PLC | ✅ Indirect |
| Straton IEC 61131-3 | PLC VM | 1200 | Internal | t5run | ✅ Indirect |
| **WebSocket (t5ws)** | **Local** | **11231** | **PLC → Java** | **Legacy App + Our Runtime** | ✅ **YES** |
| MQTT | Internet | 1883 | Java → Cloud | Legacy App | ❌ Later |
| DNP3 | Network | 20000 | Java → SCADA | Legacy App | ❌ Not ours |
| OPC-UA | Local | — | Java → HMI | Legacy App | ❌ Not ours |
| **REST HTTP** | **Local** | **8081** | **Runtime → Dashboard** | **Our Runtime** | ✅ **YES** |
| AI ConneX (HTTPS) | Internet | 8082 | Runtime → Cloud | Our Runtime | ✅ YES |

---

### Why We Picked WebSocket (Not Modbus, Not OPC-UA)

| Option | Reason Rejected / Accepted |
|---|---|
| Modbus TCP (Port 502) | ❌ Port 502 is **not active** on this device |
| OPC-UA | ❌ Requires separate OPC server setup |
| Direct t5run (Port 1200) | ❌ Undocumented binary protocol |
| **t5ws WebSocket (Port 11231)** | ✅ **Already active, protocol fully reverse-engineered** |
