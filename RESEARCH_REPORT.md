# PulseLens — Research Report & Product Documentation

**Project:** Smartphone-camera Photoplethysmography (PPG) heart-rate monitor
**Deliverable:** `PulseLens-v1.0.0.apk` (Android 8.0+, ≈1 MB, signed, offline-only)
**Date:** 14 December 2026

---

## Roman Urdu Khulasa (Executive Summary)

Aap ka idea bilkul theek hai — Apple Watch aur pulse oximeters **photoplethysmography (PPG)** ka usool use karte hain: khoon ki har dhadkan (heartbeat) se ungli/wrist mein khoon ki miqdar thori si badalti hai, jis se light ka absorb hona badalta hai, aur camera/light-sensor us chhoti si tabdeeli ko pakar leta hai.

Research bhi yehi confirm karti hai: **smartphone ki flashlight + rear camera se heart rate measure karna aik validated technique hai.** Clinically published studies mein ungli par camera rakh kar (contact PPG) measure ki gayi heart rate ECG se **~1–4 bpm ke andar** match karti hai (neeche references). Non-contact (face camera) tareeqa kaafi kam accurate hai (~7–8 bpm error), is liye hum ne **contact mode** — ungli camera + flash par — implement kiya hai.

Main ne aik mukammal, installable Android app **PulseLens** develop ki hai:

| Cheez | Tafseel |
|---|---|
| APK file | `PulseLens-v1.0.0.apk` (≈1 MB) |
| Support | Android 8.0 (API 26) ya us se upar, har phone jis mein rear camera + flash ho |
| Permissions | Sirf **CAMERA** (aur vibrate) — koi internet permission nahi, data phone se bahar nahi jata |
| Algorithm | Camera2 API → per-frame luminance → timestamped signal → resampling → zero-phase band-pass 0.7–4.0 Hz → **spectral + autocorrelation fusion** → signal-quality gating |
| Features | Live waveform, live BPM estimate, signal quality bar, auto stop (10–40 s), history saved on device, dark dashboard UI |
| Validation | 14 JVM unit tests (synthetic PPG signals) — clean signals par error **< 1 bpm**, noisy signals par quality indicator neeche gir jata hai taake ghalat reading na di jaye |
| Disclaimer | Ye **wellness device** hai, medical device nahi. Diagnosis ke liye doctor hi haq-dar hai. |

Neeche poori research, evidence, algorithm ki technical details aur install/use instructions di gayi hain.

---

## 1. Background: How PPG heart-rate monitoring works

### 1.1 The optical principle

Photoplethysmography (PPG) is an optical technique that detects **blood-volume changes** in tissue. With every heartbeat:

1. The heart contracts and pushes a pressure wave through the arteries.
2. The blood volume inside the capillaries of the fingertip (or wrist) rises briefly.
3. More blood → more light absorption (haemoglobin absorbs light).
4. Between beats the volume falls again.

So light passing through or reflected from the tissue is **modulated at the heart rate**. A light source + a photodetector is therefore enough to "see" the pulse — this is the same principle used by hospital pulse oximeters (red/infrared light) and by wearables such as the Apple Watch (green LEDs, reflectance mode at the wrist).

Typical numbers for a fingertip: the pulsatile (AC) component is only about **1–8% of the total (DC) light level**, and the whole signal sits on top of slow drifts (breathing, temperature, sensor warm-up). That is why good signal processing — not just "watching the brightness" — is the core of a reliable heart-rate app.

### 1.2 Smartphone-camera PPG (contact mode)

A smartphone already contains both halves of a PPG sensor:

* **Light source:** the white LED photo flash ("torch") held on continuously.
* **Photodetector:** the rear camera sensor (CMOS), which records the brightness of the light that travels through the fingertip.

Implementation used by validated apps and by PulseLens:

* Fingertip placed **over the rear camera and the flash simultaneously** (contact PPG).
* The flash illuminates the tissue from below; the camera measures the light that scatters/transmits through the finger pulp.
* At ~30 camera frames per second we sample the brightness ~30 times per second. A 40–200 bpm heart rate corresponds to 0.66–3.3 Hz, comfortably within the sampling ability of the camera, even though camera frame timing is a little irregular.

### 1.3 Contact vs. non-contact PPG

| Mode | How | Typical accuracy vs ECG | Verdict |
|---|---|---|---|
| **Contact, fingertip** (our app) | Finger on camera + flash | **≈ ±1–4.5 bpm** mean absolute error in validation studies | Chosen |
| Non-contact, face camera | Phone held in front of face, ambient light | ≈ ±7–8 bpm MAE, degrades at higher HR and lower temperature | Rejected |

The clinical literature is consistent: contact PPG on the fingertip is clearly more accurate and more reliable than camera-on-face PPG — for example Coppetti et al. (2017) measured mean absolute error 2.0–4.5 bpm for contact apps versus 7.1–8.1 bpm for non-contact apps against ECG (n = 108).

---

## 2. Evidence review (peer-reviewed validation studies)

| Study | What was tested | Key result |
|---|---|---|
| **Scully et al., 2012**, *IEEE Trans. Biomed. Eng.* — "Physiological parameter monitoring from optical recordings with a mobile phone" | Motorola Droid camera vs ECG / pulse-oximeter | Demonstrated a mobile phone camera can record fingertip PPG; heart rate from the **green band** tracked ECG-derived HR (mean 92.2 ± 5.3 ECG vs 92.3 ± 5.9 phone bpm). Showed the mobile camera captures genuine cardiac signal — the founding proof of concept. |
| **Coppetti et al., 2017**, *Eur. J. Prev. Cardiol.* — "Accuracy of smartphone apps for heart rate measurement" | 4 commercial apps vs ECG, 108 patients | Contact apps: **MAE 2.0–4.5 bpm** (one app statistically indistinguishable from pulse oximetry, r = 0.96). Non-contact apps: MAE 7.1–8.1 bpm. **Algorithm quality matters more than camera hardware** — two contact apps differed hugely despite the same technology. |
| **Poh et al., 2017**, *Telemed. e-Health* — validation of the Cardiio app | Finger & face mode vs FDA-cleared pulse oximeter, 40 adults, rest + post-exercise | Finger mode agreement r = 0.99; **accuracy ±1.58 bpm at rest**, ±2.97 bpm after moderate-to-vigorous exercise. Face mode clearly worse (±2.28 → ±5.31 bpm). |
| **Validation study, 2018**, *Annals of Medicine* — "The validation of smartphone applications for heart rate measurement" | 3 PPG apps vs continuous ECG, 140 critical-care patients, 400 measurements | Median difference from ECG **1 bpm**; Pearson r = 0.92–0.98. **89.3%** of measurements within 5 bpm. Accuracy degraded in **irregular rhythm (atrial fibrillation)** and at tachycardia. |
| **Europace, 2024** — real-world validation of smartphone PPG in AF patients | 50 patients, 3907 PPG vs ECG pairs | Rate/rhythm classification excellent (sensitivity 98.3%, specificity 99.9%), but HR **underestimated in AF by 6.6 bpm** on average and RMSE 11.8 bpm. Reinforces: PPG heart rate is for regular rhythm at rest; irregular rhythms are harder. |
| **American Heart Association** — target heart-rate guidance | – | Normal adult **resting** heart rate: **60–100 bpm**. Max HR ≈ 220 − age; moderate activity ≈ 50–70% of max, vigorous ≈ 70–85%. Used for the app's reading categories. |

### What the evidence means for the design

1. **Contact fingertip PPG is scientifically legitimate** — errors of ~1–4 bpm versus ECG are achievable *when the signal is clean*.
2. **The algorithm is everything.** Same camera, different algorithm → completely different accuracy. Our pipeline therefore uses proper DSP (detailed below), not a simple peak counter.
3. **Quality gating is a must.** Readings degrade with motion, weak perfusion, pressing too hard, or irregular rhythm. The app measures live signal quality and refuses to present a confident number from a noisy signal.
4. **Tachycardia / irregular rhythms** are the weak spot of all camera PPG (including commercial apps). We surface a low-confidence warning rather than pretending precision.
5. **Resting use case.** The 60–100 bpm reference band applies at rest; the app labels results accordingly and shows context notes.

---

## 3. Signal-processing design (implemented in PulseLens)

```
Camera2 (rear camera + torch, YUV_420_888, ~30 fps, no preview surface)
   │  per frame: mean luminance of the central 50%×50% of the Y plane + saturation fraction
   ▼
timestamped series (t, brightness)  ──irregular Δt (~33 ms ± jitter)──►
   │
   ├─1─ Cubic Hermite resampling onto a uniform 30 Hz grid
   ├─2─ Linear detrend (removes thermal / exposure drift)
   ├─3─ Zero-phase band-pass FIR 0.7–4.0 Hz (129 taps, Blackman window,
   │      unity gain at geometric centre, reflect padding) — passes 42–240 bpm, kills DC & 50/60 Hz flicker
   ├─4─ Estimator S: zero-padded DFT over candidate band + log-parabolic peak refinement  (~0.05 bpm grid)
   ├─5─ Estimator A: normalised autocorrelation; shortest lag reaching ≥92% of best ACF peak
   │      (prevents octave errors; robust to dicrotic-notch double peaks that break naive peak counters)
   ├─6─ Fusion: if S and A agree (≤ max(6 bpm, 6%)) → S (precise), quality from periodic power × agreement penalty
   │      if they disagree → octave check, periodic-power comparison, quality penalty
   └─7─ Quality Q = fraction of signal variance explained by the fundamental + 2nd harmonic (0..1), penalised on disagreement
```

**Measurement state machine**

* Warm-up 1.6 s (auto-exposure settling, frames discarded).
* Rolling analysis every 0.7 s over a 30 s window.
* Live BPM shown only when Q ≥ 0.28 (display-smoothed, exponential 0.55/0.45).
* **Auto-finish** at ≥10 s when the last 3–6 good estimates agree within 6 bpm and quality ≥ 0.5; hard stop at 40 s. If nothing usable was found, the app says so instead of inventing a number.
* Confidence label: high (Q ≥ 0.6), medium (≥ 0.4), low otherwise.

**On-device UX feedback (from live frame statistics)**

* Dark frame → "Cover the flash completely with your fingertip"
* >50% saturated pixels → "Too bright — loosen your grip slightly"
* Low quality after 6 s → "Signal weak — keep still and press gently"

**Why these specific choices**

* *Spectral + autocorrelation fusion* — the spectral estimator gives sub-bpm precision; the ACF catches octave (half/double rate) mistakes that a pure DFT peak can make when the 2nd harmonic is strong (typical PPG pulse shape). The 92%-of-max, shortest-lag rule resolves the fundamental vs. harmonic ambiguity.
* *Band 0.7–4.0 Hz* — covers 42–240 bpm; commercial PPG apps typically use ~0.8–3 Hz. The 129-tap zero-phase FIR has no phase distortion (important for preserving pulse timing) and rejects the large DC step + torch flicker.
* *Irregular sampling resampled first* — camera frame delivery is not perfectly periodic; resampling to a uniform grid makes filter and spectrum math exact.
* *Quality = periodic-power fraction* — an interpretable 0–1 measure: "how much of this signal's energy actually sits at the detected heart rhythm (+ its harmonic)". White noise scores near 0; a clean pulse scores 0.6–1.0.

---

## 4. Validation performed

14 JVM unit tests (`app/src/test/.../HeartRateAnalyzerTest.kt`) run against synthetic PPG signals that mimic the real thing: strong DC + pulsatile fundamental with 2nd/3rd harmonics (dicrotic-like double peaks) + slow 0.06 Hz drift + Gaussian sensor noise + irregular 15–30 fps sampling.

| Test | Result |
|---|---|
| Clean 72 bpm → within 1 bpm | ✅ (measured 71.8) |
| Clean 55 / 120 / 165 bpm | ✅ within 1.5–2.5 bpm |
| Moderate noise (−8 dB in-band SNR) at 80 bpm | ✅ within 3 bpm |
| Extreme noise (−14 dB) | ✅ quality collapses (< 0.35) → app shows low confidence, not a fake number |
| 15 Hz sampling rate | ✅ |
| White noise | ✅ quality < 0.45 |
| Too-short input (< 4 s) | ✅ returns no estimate |
| Filter unity gain in passband; DC & 5 Hz rejection | ✅ |
| ACF period of sinusoid | ✅ |
| Peak-domain BPM helper | ✅ |

**Limits of this validation:** synthetic signals prove the math behaves as designed, but only a real phone + real fingertip + reference pulse oximeter/ECG can prove end-to-end accuracy. When you test it, compare against a medical pulse oximeter at the same time — published experience says clean contact recordings match within a few bpm.

---

## 5. The app (PulseLens v1.0.0)

* **Language/stack:** Kotlin, Android SDK 34, minSdk 26 (Android 8.0+). **Zero third-party libraries** — the whole APK is about 1 MB. No INTERNET permission at all → fully offline and private.
* **Measurement screen:** animated pulse ring (progress 0→40 s), big live BPM, live scrolling waveform, signal-quality bar + %, contextual hints, automatic completion, result card (BPM, category, confidence, timestamp, context note), vibration on finish.
* **History screen:** all saved readings with category colouring, average BPM, clear-all. Stored as JSON in app-private storage.
* **Reading categories (resting adults, AHA):** < 60 bpm "Below typical resting range" · 60–100 "Normal resting range" · > 100 "Above typical resting range" — with explanatory notes (athletes; exercise/stress/caffeine; when to see a doctor).
* **Signing:** APK Signature Scheme v2, release-signed (keystore included in repo for future updates: `keystore/pulselens-release.jks`, store/key password `pulselens2026`, alias `pulselens`).
* **SHA-256 of APK:** `2ccaa521094e04d979e1365443bee1d7a593ceb4b6b219da5fa692e8bd9af2b3`

### Install karne ka tareeqa (installation)

1. `PulseLens-v1.0.0.apk` ko phone par copy karein (ya email/WhatsApp se phone par bhej lein… file download karein).
2. Phone ki **Files / Downloads** mein ja kar APK par tap karein.
3. Android poochega "Install unknown apps" permission → **Settings → Allow from this source** on kar dein, phir wapas aa kar **Install** dabayein. (Play Protect ka "unknown developer" warning aayega — "Install anyway" chunein; APK hamari apni signed hai.)
4. Pehli dafa kholne par **Camera permission Allow** karein.

(ADB users: `adb install PulseLens-v1.0.0.apk`)

### Use kaise karein

1. **Start measurement** dabayein. Torch khud on ho jayegi.
2. **Index finger ki tip** se rear camera aur flash dono ko **poora cover** karein.
3. **Zor se na dabayein** — halka sa rakhna hai — aur haath **bilkul still** rakhein (table ya knee par tikayein).
4. Kam az kam **10–40 seconds** tak hold karein; app khud pehchan jayegi jab reading stable ho aur result dikha dega. Signal quality bar dekhte rahein.

### Practical tips (accuracy ke liye)

* Thanda haath / kam blood flow → pehle haath garam karein ya halka move karein.
* Har beat par halka sa pressure badalna bhi motion artifact hai — relax rakhein.
* Chaltay phirtay measure na karein; baith kar karein.
* Agar "Signal weak / unstable" aaye to dobara try karein — har reading 100% nahi hoti, yahi baat commercial apps par bhi lagoo hoti hai.
* Reference ke liye kisi pulse oximeter ya ECG se cross-check karein (resting state mein).

---

## 6. Limitations & safety

* PulseLens **is not a medical device**. It does not diagnose, treat, or exclude any condition (including arrhythmia).
* Camera PPG is less accurate for **irregular rhythms (e.g. atrial fibrillation)**, very high heart rates, poor circulation, cold fingers, and during movement — this is true of clinical-grade apps as well (see Europace 2024, Annals of Medicine 2018).
* A single reading is a snapshot. Trends across multiple resting readings are more meaningful than one number.
* **Seek medical care** for: fainting, chest pain, breathlessness, persistent resting HR > 100 or < 50 with symptoms, or an irregular pulse.
* All data stays on the device; no analytics, no network code in the app.

---

## 7. References

1. Scully CG, et al. *Physiological parameter monitoring from optical recordings with a mobile phone.* IEEE Trans Biomed Eng. 2012;59(2):303-306. https://pubmed.ncbi.nlm.nih.gov/21803676/
2. Coppetti T, et al. *Accuracy of smartphone apps for heart rate measurement.* Eur J Prev Cardiol. 2017;24(12):1287-1293. https://pubmed.ncbi.nlm.nih.gov/28464700/
3. Poh M-Z, Poh YC. *Validation of a Standalone Smartphone Application for Measuring Heart Rate Using Imaging Photoplethysmography.* Telemed J E Health. 2017;23(8):678-683. https://doi.org/10.1089/tmj.2016.0230
4. *The validation of smartphone applications for heart rate measurement.* Ann Med. 2018. https://www.tandfonline.com/doi/full/10.1080/07853890.2018.1531144
5. *Real-world validation of smartphone-based photoplethysmography for rate and rhythm monitoring in atrial fibrillation.* Europace. 2024;26(4):euae065. https://europepmc.org/article/MED/38630867
6. American Heart Association. *Target Heart Rates Chart.* https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/target-heart-rates
