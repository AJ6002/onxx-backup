# WP500 Memory & ONNX Runtime Architecture Guide

This document explains in simple words how memory is structured inside the Edge Runtime, how the ONNX machine learning engine operates, and why the runtime behaved differently on the old vs. the new WP500 device.

---

## 1. The Three Memory Pools of the Java Edge Runtime

When you launch our Edge Runtime JAR file, the operating system does not just allocate the memory you set with `-Xmx`. Instead, the total process memory is split into **three distinct pools**:

```
┌────────────────────────────────────────────────────────┐
│               TOTAL PROCESS MEMORY (~600 MB)           │
│                                                        │
│  ┌─────────────────────────┐                           │
│  │ 1. JAVA HEAP            │ ← Controlled via -Xmx    │
│  │    (App objects, lists) │   (Set to 256 MB)         │
│  └─────────────────────────┘                           │
│                                                        │
│  ┌─────────────────────────┐                           │
│  │ 2. JVM OVERHEAD         │ ← Controlled by JVM OS    │
│  │    (Thread stacks, GC)  │   (~100 - 150 MB)         │
│  └─────────────────────────┘                           │
│                                                        │
│  ┌─────────────────────────┐                           │
│  │ 3. NATIVE / OFF-HEAP    │ ← ONNX Runtime JNI (C++)  │
│  │    (Model.onnx & arrays)│   (~200+ MB)              │
│  └─────────────────────────┘                           │
└────────────────────────────────────────────────────────┘
```

1.  **Java Heap (Controlled by you):**
    *   *What it is:* The memory where Java objects (variables, HTTP request payloads, Spring Boot services) are stored.
    *   *How it is configured:* Using JVM flags like `-Xms64m` (start memory) and `-Xmx256m` (maximum memory limit).
2.  **JVM Overhead (System memory):**
    *   *What it is:* Memory used by the Java Virtual Machine itself to load classes, execute threads, run the Garbage Collector, and handle JNI metadata. You cannot directly restrict this pool.
3.  **Native / Off-Heap Memory (ONNX Engine):**
    *   *What it is:* Memory allocated directly by the C++ ONNX Runtime library (`libonnxruntime.so`). 
    *   *The critical point:* When the ONNX model is loaded, the JNI bridge loads it directly into **C++ Native memory**, completely outside the Java Heap. This is why a 134 MB model does not count against your `-Xmx256m` Java limit.

---

## 2. Device Comparison: Why One Crashed and the Other Runs Fine

Both devices run the exact same `wp500-edge-runtime-1.0.0.jar` with the same models, but their OS environments were very different:

| Memory Metric | Old Edge Device | New Edge Device |
| :--- | :--- | :--- |
| **Total System RAM** | 3.8 GB (3901 MB) | 3.8 GB (3901 MB) |
| **Used RAM on boot** | 234 MB | 898 MB |
| **Shared Memory (shmem)**| **1.9 GB** (100% full `/tmp` leak) | **6 MB** (completely clean) |
| **Available RAM** | **1.5 GB** | **2.77 GB** |
| **Safety Headroom** | **Low** (Kernel under page cache pressure) | **High** (Over 2.3 GB of free buffer space) |
| **Process Footprint** | ~600 MB | ~600 MB |
| **Result** | ❌ **Killed by OOM Killer** (RAM limit hit) |   **Running Successfully** (Perfect stability) |

### What caused the crash on the old device?
The old device had a severe **JNI library memory leak** from the default DNP3 software, which filled `/tmp` with 2 GB of shared memory files. Because there was no swap space to use as a backup, the Linux kernel was forced to invoke the **OOM (Out of Memory) Killer** to terminate our Java process as soon as the ONNX engine allocated its native C++ tensors.

---

## 3. How ONNX Runtime Works (In Simple Words)

**ONNX** (Open Neural Network Exchange) is like a "universal translator" for AI models. It allows models trained in Python (using PyTorch, TensorFlow, or Scikit-learn) to run on low-power C++ devices.

Here is what happens step-by-step when a model runs on the WP500:

```
[1. SCADA POST Tag Data]
          │
          ▼
[2. Java TagMappingEngine]  ──► Converts tags to raw float arrays
          │
          ▼  (JNI Bridge)
[3. libonnxruntime.so (C++)] ──► Loads "model.onnx" into C++ RAM
          │
          ▼
[4. Mathematical Inference]  ──► Performs matrix math on CPU
          │
          ▼  (JNI Bridge)
[5. Java prediction output] ──► Returns Anomaly / Power output to SCADA
```

### 1. The Model file (`model.onnx`)
Think of this file as a large spreadsheet of math operations. It contains:
*   **Nodes:** Operations like multiplication, addition, and comparisons.
*   **Weights:** Millions of pre-calculated numbers learned during training.

### 2. The JNI Bridge (`libonnxruntime.so`)
Since our Edge Runtime is written in **Java**, but the high-performance ONNX engine is written in **C++**, they need a translator. 
*   **Java Native Interface (JNI)** is the bridge. 
*   Java extracts the `libonnxruntime.so` file and loads it into memory. It then passes pointers to memory addresses back and forth between Java and C++.

### 3. The Execution Pipeline
1.  **Input Mapping:** The SCADA controller posts sensor tags (e.g. `{"Test_Reg_1": 45.2}`). Our Java code maps `Test_Reg_1` to the model input and converts it to a native Float Tensor.
2.  **Inference Run:** Java calls the C++ function `run()`. The C++ ONNX engine takes control, executes the math across the model's graph, and generates the output floats.
3.  **Result Retrieval:** C++ hands the output float array back to Java. Our Java service maps the float back to process variables (e.g. `Anomaly_Score = 82%`) and returns it.
