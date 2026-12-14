<div align="center">

<img src="docs/screenshots/screen_idle.png" width="230"/> &nbsp;&nbsp;&nbsp; <img src="docs/screenshots/screen_result.png" width="230"/>

# PulseLens

### Heart-Rate Monitor using your phone's camera + flash (Photoplethysmography)

[![Download APK](https://img.shields.io/badge/⬇_Download_APK-v1.1.0-FF3D64?style=for-the-badge&logo=android&logoColor=white)](https://github.com/ABDULLAH-AMJID/PulseLens/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B_(API_26)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](#installation)
[![Size](https://img.shields.io/badge/APK-≈1_MB-7FD4FF?style=for-the-badge)](#installation)
[![Offline](https://img.shields.io/badge/No_INTERNET_permission-100%25_offline-6BE38B?style=for-the-badge)](#privacy--permissions)
[![Tests](https://img.shields.io/badge/DSP_unit_tests-14%2F14_passing-6BE38B?style=for-the-badge)](#validation)

**A complete, offline, zero-dependency Android app that measures heart rate from a fingertip using the phone's own camera sensor and flash — the same optical principle (PPG) used by smartwatches and pulse oximeters.**

</div>

> ⚠️ **Wellness app, not a medical device.** PulseLens is for general interest and fitness tracking only. It does not diagnose, treat, or rule out any condition. Always consult a doctor for medical concerns.

---

## ✨ Features

| | |
|---|---|
| 🫀 **Contact PPG** | Rear camera + torch (Camera2 API, YUV luminance sampling at ~30 fps, no preview surface needed) |
| 🧠 **Research-grade DSP** | Resample @30 Hz → zero-phase band-pass 0.7–4.0 Hz → **spectral (zero-padded DFT) + autocorrelation fused estimators** → quality gating |
| 📈 **Live dashboard** | Animated pulse ring, live BPM, scrolling waveform, signal-quality meter with plain-language hints |
| 🤖 **Smart completion** | Auto-finishes after 10–40 s once estimates are stable; refuses to show a confident number from a noisy signal |
| 📊 **Signal quality score** | Fraction of signal energy actually sitting at the detected heart rhythm — no fake precision |
| 🧬 **Liveness detection (v1.1)** | AE/AWB lock + perfusion index + skewness + beat-template correlation + beats gate → **no readings on objects/surfaces** ("No pulse detected") |
| 🗂 **History** | Every reading saved on-device (JSON), average BPM, AHA resting-range category per reading |
| 🔒 **Private by design** | No `INTERNET` permission, no analytics, no third-party libraries — the whole APK is ≈1 MB |
| 🎯 **Confidence labels** | high / medium / low confidence + context notes (athlete bradycardia, exercise tachycardia, etc.) |

<sub>Screens above are design previews that mirror the app's actual layout, colors and typography.</sub>

---

## 📲 Installation

1. Download **`PulseLens-v1.1.0.apk`** from the [**Releases**](https://github.com/ABDULLAH-AMJID/PulseLens/releases) page — or grab [PulseLens-v1.1.0.apk](PulseLens-v1.1.0.apk) straight from the repo root.
2. Copy it to your Android phone (Android 8.0 / API 26 or newer, rear camera + flash required).
3. Tap the APK → allow **"Install unknown apps"** for your file manager/browser when prompted → **Install**.
4. Open **PulseLens** → allow the **Camera** permission.

<details>
<summary>ADB install</summary>

```bash
adb install PulseLens-v1.1.0.apk
```
</details>

### How to use

1. Tap **Start measurement** — the torch turns on automatically.
2. Cover the **rear camera and flash completely** with your **index fingertip**.
3. **Press gently** (don't squeeze) and keep your hand **completely still**.
4. Hold for **10–40 seconds** — the app auto-detects a stable reading and shows the result.

**Tips for accuracy**
- Rest your hand on a table; any movement shows up as noise.
- Cold hands? Warm them first — poor perfusion weakens the signal.
- Measure while seated and relaxed (resting heart rate).
- If the app says *"Signal weak"*, simply try again — every camera PPG (including commercial apps) has failed readings.
- Cross-check with a pulse oximeter / ECG if you have one.

---

## 🔬 How it works

```
Camera2 (rear camera + torch, YUV_420_888, ~30 fps)
   │  per frame: mean luminance of the central Y-plane region + saturation fraction
   ▼
timestamped (t, brightness) series ── irregular Δt (~33 ms ± jitter) ──►
   │
   ├─0─ Warm-up: AE/AWB LOCKED after a stability gate (no exposure hunting → no fake pulses)
   ├─1─ Cubic Hermite resampling onto a uniform 30 Hz grid
   ├─2─ Linear detrend (removes thermal / auto-exposure drift)
   ├─3─ Zero-phase band-pass FIR 0.7–4.0 Hz (129 taps, Blackman, reflect padding)
   │      → passes 42–240 bpm, rejects DC and torch flicker
   ├─4─ Estimator S: zero-padded DFT over the candidate band + log-parabolic refinement
   ├─5─ Estimator A: normalised autocorrelation (shortest lag ≥ 92 % of best peak
   │      → immune to octave errors and dicrotic-notch double peaks)
   ├─6─ Fusion + quality: if S and A agree → S (precise) with agreement-penalised quality;
   │      octave-disagreement detection; periodic-power comparison otherwise
   └─7─ Quality Q = variance explained by fundamental + 2nd harmonic (0..1)
```

**Why this design?** With every heartbeat, fingertip blood volume pulses and absorbs slightly more light — the AC signal is only **1–8 % of total brightness**. The pipeline above is what turns that tiny wobble into a stable BPM.

**Measurement state machine**

- 1.6 s warm-up (exposure settling, frames discarded)
- Rolling analysis every 0.7 s over a 30 s window
- Live BPM shown only when Q ≥ 0.28 (exponentially smoothed)
- Auto-finish at ≥ 10 s when last 3–6 good estimates agree within 6 bpm and Q ≥ 0.5; hard stop at 40 s
- If nothing usable was found → honest failure message, never an invented number

---

## 📚 Research background

The idea is scientifically validated — peer-reviewed studies of fingertip **contact PPG** on smartphones report:

| Study | Finding |
|---|---|
| Scully et al., 2012 — *IEEE Trans. Biomed. Eng.* | Founded the field: phone-camera fingertip PPG tracked ECG heart rate (92.2 ± 5.3 vs 92.3 ± 5.9 bpm) |
| Coppetti et al., 2017 — *Eur. J. Prev. Cardiol.* (n = 108) | Contact apps vs ECG: **MAE 2.0–4.5 bpm**; non-contact face apps: 7.1–8.1 bpm → contact mode chosen |
| Poh & Poh, 2017 — *Telemed. e-Health* (n = 40) | Finger mode ±**1.58 bpm** at rest, ±2.97 bpm post-exercise; r = 0.99 vs FDA-cleared oximeter |
| *Annals of Medicine*, 2018 (n = 140, 400 readings) | Median difference **1 bpm** vs continuous ECG; 89.3 % of readings within 5 bpm |
| *Europace*, 2024 (AF patients, 3907 pairs) | Rhythm classification excellent, but HR underestimated by ~6.6 bpm in atrial fibrillation → low-confidence gating implemented |

**Key takeaways baked into the app:** contact > non-contact · the algorithm matters more than the camera · quality gating is essential · irregular rhythms (AF) and very high heart rates are the hard cases → confidence labels.

Full literature review, algorithm details and validation: **[RESEARCH_REPORT.md](RESEARCH_REPORT.md)** · accuracy/liveness research (v1.1): **[RESEARCH_ROUND2.md](RESEARCH_ROUND2.md)** · release notes: **[CHANGELOG.md](CHANGELOG.md)**

**Resting heart-rate bands** (American Heart Association): normal 60–100 bpm · below 60 typical for athletes · above 100 at rest can follow exercise, stress, caffeine, fever or dehydration.

---

## ✅ Validation

20 JVM unit tests validate the DSP against synthetic PPG signals (strong DC + pulsatile harmonics + drift + Gaussian noise + irregular 15–30 fps sampling). v1.1.0 adds the liveness tests:

| Test | Result |
|---|---|
| Clean 72 / 55 / 120 / 165 bpm signals | ✅ within 1–2.5 bpm, physiological gate passes |
| Inverted polarity (real torch-on fingertip: downward dips) | ✅ accepted, accurate |
| **AE-hunting sinusoid (1.25 Hz exposure wobble)** | ✅ **rejected** (skewness ~0, no pulse shape) |
| Pure sinusoid at HR frequency | ✅ rejected |
| White noise / extreme noise (−14 dB) | ✅ rejected → app says "No pulse detected" |
| Moderate noise at 80 bpm | ✅ accurate if accepted, otherwise refused — never a confident wrong number |
| Perfusion index · skewness · template-correlation feature tests | ✅ |
| 15 Hz sampling · short-input rejection · filter unity gain · ACF accuracy | ✅ |

```bash
gradle :app:testDebugUnitTest     # 20/20 passing
```

*Synthetic tests prove the math; end-to-end accuracy should be cross-checked against a pulse oximeter on your own device.*

## 🗂 Project structure

```
PulseLens/
├── app/src/main/java/com/pulselens/hr/
│   ├── ppg/SignalProcessor.kt      # FIR band-pass, DFT estimator, ACF estimator, quality
│   ├── ppg/HeartRateAnalyzer.kt    # resample → filter → fusion pipeline
│   ├── ui/MainActivity.kt          # camera pipeline + measurement state machine
│   ├── ui/HistoryActivity.kt       # saved readings
│   ├── ui/PulseRingView.kt         # animated progress ring with beat pulse
│   ├── ui/SignalWaveView.kt        # scrolling waveform
│   ├── ui/QualityBarView.kt        # quality meter
│   └── data/Measurement.kt         # model + JSON HistoryStore
├── app/src/test/...                # 14 JVM unit tests
├── app/src/main/res/               # layouts, drawables, icons, theme
├── docs/screenshots/               # design previews used in this README
├── keystore/pulselens-release.jks  # release signing key (see below)
├── PulseLens-v1.1.0.apk            # signed release APK
└── RESEARCH_REPORT.md              # full research + engineering documentation
```

**Stack:** Kotlin · Android SDK 34 · minSdk 26 · **zero third-party libraries** · Gradle 8.7 · AGP 8.5.2

## 🔨 Build from source

Requirements: JDK 17+, Android SDK (platform 34, build-tools 34.0.0), Gradle 8.7+.

```bash
# point local.properties -> sdk.dir=/path/to/Android/Sdk
gradle :app:testDebugUnitTest     # run the DSP validation suite
gradle :app:assembleRelease       # -> app/build/outputs/apk/release/app-release.apk
```

> **Signing key notice:** `keystore/pulselens-release.jks` is included so the project stays self-contained (password `pulselens2026`, alias `pulselens`). For a production app you would keep your signing key private — anyone with this key can sign updates for the same package name, so only install updates that come from this repository.

## 🔐 Privacy & permissions

- **Only permission requested: `CAMERA`** (+ `VIBRATE` for the completion buzz).
- **No `INTERNET` permission at all** — the app cannot send data anywhere, even in theory.
- All readings stay in the app's private storage (`measurements.json`); clearing history or uninstalling removes them.
- No accounts, no ads, no analytics, no third-party SDKs.

## ⚠️ Limitations & safety

- Camera PPG is less accurate for **irregular rhythms (e.g. atrial fibrillation)**, very high heart rates, poor circulation, cold fingers, and during movement — the literature shows this holds even for validated clinical apps.
- A single reading is a snapshot; trends across multiple resting readings are the useful signal.
- **Seek medical care** for fainting, chest pain, breathlessness, a persistent resting HR above 100 or below 50 with symptoms, or an irregular pulse.

## 📄 License & disclaimer

Personal/educational project. The code is provided as-is for learning and wellness use.
**PulseLens is not a medical device** — no diagnosis, treatment, or medical decision should be based on its readings.

<div align="center"><sub>Built with ❤️ around photoplethysmography — the same light-based idea that powers smartwatches and pulse oximeters.</sub></div>
