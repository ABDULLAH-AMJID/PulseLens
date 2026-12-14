# Changelog

## v1.1.0 — Accuracy & liveness upgrade (14 Dec 2026)

**Fixes the two field problems reported after v1.0.0: unreliable results and "heart rates" on non-living objects.**

### Why it happened (root cause)
- v1.0.0 let the camera's **auto-exposure (AE) hunt freely**. AE oscillation lives at ~0.5–3 Hz — exactly the heart-rate band — and is spectrally sharp + stable, so it passed the old spectral gates. A wooden desk under a locked-AE camera has *no* in-band signal; under a hunting AE it "beats".
- v1.0.0 had **no liveness check**: any periodic wobble (AE, tremor, flicker) counted as a pulse.

### Camera pipeline
- **AE lock** (`CONTROL_AE_LOCK`) and **AWB lock** (`CONTROL_AWB_LOCK`, API 28+) after a stability-gated warm-up → exposure no longer oscillates in the HR band. *(Frontiers 2023: disabling auto-exposure/tone-mapping cut HR MAE by 74 %.)*
- **Maximum frame-rate range** requested (`CONTROL_AE_TARGET_FPS_RANGE` → fixed 30 fps where available).
- **AF off, OIS off, video stabilisation off** — no focus hunting, no frame warping.
- **Stability-gated warm-up**: waits until mean luminance is usable (26–232) and stable for 1.1 s, then locks; 600 ms of locked frames are discarded before sampling starts.
- **Auto re-lock** when the locked frame goes dark/saturated mid-measurement (finger moved) — unlocks AE, re-adapts, re-locks, restarts the window.
- **ROI sampling stride 8 → 4** (~4 800 pixels averaged/frame; better 8-bit quantization dithering on a ±1-LSB pulse).
- **R/G ratio** from YUV chroma as a soft fingertip hint (blood absorbs green under torch → R/G ≳ 1.06).

### Signal analysis (liveness gate)
- Passband widened to **0.5–4.0 Hz** (42 → 30 bpm lower edge; better low resting rates).
- **Polarity normalisation**: real torch-on fingertip pulses are *downward* luminance dips (negative skew) — the analyzer now flips polarity so beat detection and template matching align on the systolic feature.
- New features per window:
  - **Perfusion index** PI = (p95−p5)/DC × 100 → accepted range **0.20–40 %** (pulse-ox reference: <0.2 % = no pulsatile blood)
  - **Skewness SQI** (Elgendi 2016 — best of 8 SQIs) → |skew| ≥ **0.05**
  - **Beat-template correlation** (Li & Clifford / pyPPG style) → r ≥ **0.40**
  - **Beats** ≥ 6
- **`physiological` AND-gate**: BPM is only published when *all* of the above + quality ≥ 0.40 pass.
- Quality = periodic power × (0.30+0.70·PI-score) × (0.40+0.60·template-score).

### Decision logic / UX
- Live BPM shown only for physiological windows.
- Finish: ≥ 12 s, last 3 physiological estimates within 5 bpm, quality ≥ 0.50. Hard stop 40 s with ≥ 2 consistent readings.
- New explicit failure: **"No pulse detected — make sure your fingertip (not an object or surface) fully covers the camera and flash, then try again."**
- New hints: no-pulse/not-a-fingertip hint (R/G based), exposure-adjusting notice, signal-unstable hint.

### Tests (14 → 20, all passing)
- New: inverted-polarity (real) signal accepted · AE-hunting sinusoid rejected · pure sinusoid rejected · noise rejected/never confident-wrong · perfusion-index ranges · skewness separation · template-correlation separation · physiological acceptance for 55/72/120/165 bpm.

APK: `PulseLens-v1.1.0.apk` (versionCode 2), SHA-256 `f7dea1bad838026c73c28facbea6b64c03387d092d3f5336f899e036046ff823`
Docs: `RESEARCH_ROUND2.md` (research behind every change).

---

## v1.0.0 — Initial release (14 Dec 2026)
- Contact PPG via Camera2 (torch on, YUV luminance ~30 fps), cubic resample → zero-phase band-pass 0.7–4.0 Hz → spectral + autocorrelation fusion → periodic-power quality gate.
- Live dashboard (pulse ring, waveform, quality meter), auto-finish 10–40 s, on-device history, AHA resting-range categories.
- 14 JVM DSP tests; zero third-party libs; no INTERNET permission.
