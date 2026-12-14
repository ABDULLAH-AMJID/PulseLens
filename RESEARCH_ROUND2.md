# PulseLens — Round 2 Research & Upgrade Plan (v1.1.0)

**Questions answered in this document**
1. How does a heart-rate monitor actually work? (PPG, wearable vs phone camera)
2. Why did PulseLens report heart rates for wood / tables / non-living objects — and how do we detect that?
3. Why do Apple Watch's pulse-sensor LEDs blink instead of staying on?
4. What exactly did we change in v1.1.0 to fix accuracy and add liveness detection?

---

## Roman Urdu Khulasa

**1. HR monitor kaise kaam karta hai?** Dil ki har dhadkan par ungli/wrist ki capillaries mein khoon ki miqdar badalti hai. Khoon light absorb karta hai, is liye har beat par sensor tak pohanchne wali light mein ek chhoti si lehar (AC) aati hai — ye poore signal ka sirf **0.5–8%** hota hai, baqi DC (skin, haddi, venous blood) hai. Sensor (LED + photodiode) us chhoti lehar ko pakarta hai, band-pass filter se saaf karta hai, aur phir frequency/peaks se BPM nikalta hai.

**2. Non-living (lakri/mez) ka HR kyun aa raha tha?** Hamari v1.0.0 app **camera ki auto-exposure (AE) ko lock nahi karti thi.** AE lagataar brightness adjust karta rehta hai — jab ungli ya koi cheez lens par hoti hai to AE "hunt" karta hai (brightness oscillate hoti hai ~1–3 baar per second). Ye oscillation **exactly heart-rate band (0.7–4 Hz) mein** aa jati hai, aur hamara spectrum estimator usay "pulse" samajh leta tha. Yaani wo heart rate nahi thi — **camera ki apni exposure ki lehar thi.** Fix: measurement se pehle exposure lock (research ke mutabiq is se error 74% tak kam hota hai) + liveness checks (perfusion index, beat-template correlation, skewness) — ab static cheez par reading **refuse** hoti hai: "No pulse detected".

**3. Apple Watch ki light kyun blink karti hai?** Apple ki green LED **seconds mein sainkron baar** flash hoti hai. Wajah: (a) **ambient light rejection** — LED on/off dono phases ka farq le kar ambient roshni subtract ki jati hai (40–60 dB rejection); agar light continuous hoti to ambient light 1% wale pulse signal ko daba deti; (b) **battery** — LED sab se bara load hai, pulsing se average current bohat kam ho jata hai; (c) **1/f noise** kam hota hai aur har pulse ko integrate kar ke SNR √n barhta hai; (d) **adaptive** — signal kamzor ho to brightness aur sampling rate barha deta hai. Background mean IR LEDs (invisible) use hoti hain, workout/HR app mein green.

**4. Upgrade:** v1.1.0 mein — AE/AWB lock + max frame-rate, perfusion-index gate, beat template correlation (liability check), skewness check, beats minimum, colour hint, naya finish/fail logic ("No pulse detected — fingertip, not an object"). Poori tafseel neeche aur `CHANGELOG.md` mein.

---

## 1. How heart-rate monitors actually work

### 1.1 The signal in one paragraph

Photoplethysmography (PPG) shines light into tissue and watches how much comes back. With every heartbeat a pressure wave arrives at the fingertip/wrist capillaries; blood volume rises briefly (systole) and falls (diastole). Haemoglobin absorbs light, so the returned light **dips once per beat**. The pulsatile part (AC) is tiny — typically **0.5–2% of the DC level at the wrist and 1–8% at the fingertip** (transmission sites like the finger are richer). Everything else in the signal is DC (skin, bone, venous blood) plus noise: motion, ambient light, breathing, temperature drift.

A typical PPG pulse has a **stereotyped shape**: a fast systolic upstroke, a peak, a slower decay, a small **dicrotic notch** and a diastolic wave. Good-quality pulses are distinguishable by shape; bad ones are not (literature classifies them as *excellent / acceptable / unfit* or *diagnostic / basic / bad*).

### 1.2 The hardware chain (wearables)

```
LED (green ~560 nm or IR ~940 nm, PULSED at 1–10 kHz or "hundreds of Hz")
   │ light into skin
Photodiode + TIA amplifier  ──  ambient-light subtraction (LED-off phase)
   │ analog front end, automatic gain
ADC (16-bit typical)  →  PPG buffer  →  DSP: band-pass 0.5–5 Hz → HR/HRV algorithm
   │
Accelerometer (motion reference — Apple/others fuse it to suppress motion noise)
```

- **Green LED** (~560 nm): strong haemoglobin absorption → strongest AC/DC ratio in reflectance mode at the wrist, robust to motion; but shallow penetration (1–2 mm), more affected by melanin, and it costs the most battery.
- **Infrared LED**: invisible, low power, used for background measurements (e.g. Apple Watch between workouts / during sleep).
- **Red + IR** (pulse oximeters): transmittance mode through the fingertip; also computes SpO₂ and **Perfusion Index = AC/DC × 100%**.

### 1.3 The software chain (what turns light into BPM)

1. **Preprocess**: detrend (remove slow drift), band-pass ~0.5–5 Hz (30–300 bpm).
2. **Quality assessment (SQI)**: is this window usable at all? (perfusion, skewness/kurtosis, template matching, SNR…)
3. **Beat or frequency estimate**:
   - *Peak/RR method*: detect systolic peaks, RR = time between beats, BPM = 60/RR.
   - *Spectral method*: FFT/DFT → dominant frequency in band.
   - *Autocorrelation / template*: periodicity in the time domain.
4. **Fusion + tracking**: median/Kalman smoothing, reject outliers, require stability across windows.
5. **Gate the output**: publish a number only if the window passed quality — otherwise withhold (Apple's own documentation says its algorithm "withholds measurements if the PPG signal is corrupted by motion", and it picks, in every 5-second window, the measurement with the highest quality).

### 1.4 Apple Watch specifics (from Apple's own documentation)

- Sensor range 30–210 bpm; green LEDs + photodiodes on the back of the watch; **"flashing its LED lights hundreds of times per second."**
- Foreground HR algorithm: **green PPG + accelerometer**, one published reading per 5-second window (heart-rate app / workout).
- Background algorithm: **infrared PPG**, only when the user is still; one reading attempt every 5 minutes.
- Low signal → **increases both LED brightness and sampling rate** (e.g. dark skin tones — melanin absorbs green).
- Extended workouts → **duty-cycles the green LEDs** to save power.
- Newest models (Series 12 / Ultra 4): green LED continuous day-time measurements as often as every 5 s; IR during sleep.
- Apple explicitly warns: *"Even under ideal conditions, Apple Watch may not be able to get a reliable heart rate reading every time for everybody… occasional heart rate measurements that are abnormally high or low."*

---

## 2. Why phone cameras read "pulses" on non-living things

A PPG pipeline is a **periodicity detector**. Anything that makes the measured brightness wobble once or twice per second — living or not — will produce a spectral peak in the 0.7–4 Hz band unless the pipeline checks *what kind* of wobble it is. Known sources of fake pulses:

### 2.1 Auto-exposure (AE) hunting — the #1 culprit in v1.0.0

When the camera controls exposure automatically, it continuously adjusts exposure time/gain toward a brightness target. With a fingertip or any object covering lens + flash, the scene is a single bright blob and AE **oscillates** around its target (a classic control-loop limit cycle, typically 0.5–3 Hz — right inside the heart-rate band). The same happens with auto-white-balance and nonlinear tone mapping.

Evidence:
- A 2023 *Frontiers in Digital Health* calibration study found that the camera's automatic exposure/tone mapping distorts the tiny pulsatile signal in **non-linear, unrecoverable ways**; disabling auto-exposure and using a linear tone map reduced heart-rate **MAE by 74 %** compared with default automatic settings.
- The iPhysioMeter work (PLOS ONE 2014) explicitly **locks white balance, exposure and focus** before recording.
- In webcam rPPG measurements, slow drift (0.1–0.7 Hz) accounted for **86.7 %** of signal variance while the actual pulse was **9.6 %** — drift, not sensor noise, is what drowns the pulse.
- After we lock exposure (v1.1.0), a static object produces no in-band signal at all: the residual is sensor noise.

### 2.2 Motion and micro-tremor aliasing

Hand tremor (8–12 Hz) and slow rocking (1–3 Hz) modulate the brightness of the scene. Literature on non-contact PPG warns directly: *"an artefact may be falsely detected as a valid PPG 'pulse'"* and *"rhythmic motion artifacts… generate significant noise signals that can be mistakenly perceived as actual signals"*. Tapping the phone, breathing on the hand, or a moving finger edge all create 1–2 Hz components.

### 2.3 Torch / ambient light ripple and sensor noise

Mains-powered lamps flicker at 100/120 Hz (aliases into lower frequencies at 30 fps), screens flicker, the LED driver has its own ripple. 8-bit quantization noise (± 0.5 LSB) is significant because a fingertip pulse is roughly ±1 intensity unit; averaging thousands of pixels dithers this down, but noise alone — band-limited to 0.7–4 Hz — has random "peaks" that a spectrum estimator can lock onto if nothing else is checked.

### 2.4 Missing checks in v1.0.0

Our first version relied on **spectral concentration only** (periodicity power) and accepted a reading when 3 estimates agreed within 6 bpm. A periodic AE oscillation is *very* spectrally concentrated and stable — so it passed all those gates. Nobody asked the signal two essential questions: **"Is the amplitude physiological for tissue?"** and **"Does the waveform look like a pulse?"**

### 2.5 Even Apple Watch can read a sofa (anecdote confirming the physics)

Multiple user reports describe Apple Watch returning "heart rates" on tables/sofas when the sensor is not on skin (the watch does have wrist-detection features to reduce this). This aligns with the physics: the sensor measures reflected light, not blood — **the defence is algorithmic**, not magical. Post-2024 watches lock the sensor unless on a wrist.

---

## 3. How to tell a living fingertip from a non-living object (liveness)

No single feature is sufficient; the professional approach is a **multi-feature AND-gate**, each feature cheap and interpretable:

| Feature | What it measures | Living finger | Non-living / noise |
|---|---|---|---|
| **Perfusion index (PI)** = AC/DC×100% | pulsatile vs static light | fingertip camera PPG typically **~0.5–10 %** (pulse-oximeter reference: <0.2 % very low, 0.2–0.5 % low, 0.5–2 % normal) | static object with locked AE: **≈0 %** (noise floor only) |
| **Beat template correlation** (Li & Clifford / pyPPG-style) | do individual beats have the same stereotyped pulse shape? (Pearson r with median beat, 0…1) | good signals **0.7–0.98** | noise/motion: near 0–0.4 |
| **Skewness SQI** (Elgendi 2016 — best of 8 SQIs, F1 ≈ 86 %) | asymmetry of sample distribution (sharp peaks, broad troughs) | clearly non-zero (**> 0.1–0.3**); PPG is asymmetric | Gaussian noise ≈ 0 |
| **Beats count** | enough systolic peaks in the window | ≥ 6 in 30 s at rest (≥ 30–40 for normal HR) | few/no true peaks |
| **Spectral concentration + ACF agreement** | is there one dominant frequency? | strong | — also possible for artefacts! (that's why it's not enough alone) |
| **Amplitude ceiling** | PI > 40 % means motion/exposure, not blood | — | motion artefact |
| **Colour prior** (R/G ratio from YUV) | haemoglobin absorbs green → finger glows red under torch | R/G ≈ 1.3–3 | white/grey objects ≈ 1.0; weak prior, used only as a hint |

**Decision rule (implemented in v1.1.0):**

```
physiological = (bpm found)
           AND (beats ≥ 6)
           AND (0.20 % ≤ perfusion index ≤ 40 %)
           AND (template correlation ≥ 0.50)
           AND (|skewness| ≥ 0.10)
           AND (quality ≥ 0.40)
```

Quality is multiplied by PI plausibility and template scores, so a marginal signal is *shown as marginal* instead of silently accepted. If 40 seconds pass with no physiological window, the app reports **"No pulse detected — make sure your fingertip (not an object or surface) fully covers the camera and flash"** instead of inventing a number.

---

## 4. Why the Apple Watch LED blinks (not always on)

Apple's optical sensor **flashes green LEDs hundreds of times per second**. This is not decorative — it is the core of the measurement technique:

### 4.1 Ambient-light rejection via pulsing (lock-in detection)
The photodiode is read twice: **LED on** and **LED off**. The LED-off reading is pure ambient light (+ dark current); it is subtracted from the LED-on reading. To work, the LED must be pulsed and sampled **synchronously** — so the LED is flashed at a fixed high rate (kHz-range in dedicated sensor front-ends, "hundreds of Hz" in Apple's watch) and the receiver integrates only in the LED-on windows. Dedicated AFEs (e.g. Analog Devices ADPD4100) achieve **~60 dB of ambient-light rejection** this way; consumer wearables typically 40–60 dB. A *continuous* LED would let room light, screen light and flicker mix into the 0.5–5 Hz signal band with no way to separate it.

### 4.2 Power
The LED is by far the biggest load of a PPG front end. Pulsing lets the LED run at high current for a tiny fraction of the time: e.g. one sensor complete a measurement in **75 µs at a 100 Hz data rate** — the LED is off >99 % of the time while the effective "sampling rate" the algorithm sees is still 100 Hz. Apple documents that green LEDs consume more than IR, and that during long workouts the watch **duty-cycles the green LEDs** to save power. The LED is on only when a measurement is needed: workouts & Heart Rate app (green), background/睡眠/安静 periods (IR, invisible), newest models continuous green "as often as every 5 seconds".

### 4.3 Noise & SNR
- Rapid pulsing moves the measurement away from **1/f (flicker) noise**.
- N pulses integrated per sample → **SNR grows as √n**.
- Pulsed light avoids heating skin under the LED.

### 4.4 Adaptive behaviour
When the signal is weak (dark skin, cold wrist, low perfusion), the watch **increases LED brightness and sampling rate**; it also fuses accelerometer data to suppress motion noise. So "the LED blinks in bursts of varying intensity" is exactly what an adaptive, lock-in, duty-cycled PPG looks like.

### 4.5 What this means for PulseLens (phone camera)
A phone camera can't do kHz lock-in: the flash LED is either on or off, and the camera samples ~30 fps. The phone-camera equivalent of Apple's defence is what v1.1.0 does:
1. **Lock exposure & white balance** after a short warm-up (kills the AE-hunting "fake pulse"),
2. sample the **largest possible frame rate**,
3. average a large ROI (spatial low-pass, dithers 8-bit quantization),
4. band-pass 0.5–4 Hz,
5. **liveness gate** (PI + template + skewness + beats),
6. require stability across several windows before publishing a number — Apple's "choose the highest-quality measurement in each window" principle.

---

## 5. What changed in v1.1.0 (exact engineering plan)

### 5.1 Camera (MainActivity)
| Change | Detail |
|---|---|
| **AE lock** | warm-up waits until the mean luminance is in a usable window (28–232) and stable ≥ 1.1 s, then re-issues the repeating request with `CONTROL_AE_LOCK = true` (exposure frozen). 600 ms settle frames are discarded before the measurement clock starts. |
| **AWB lock** | `CONTROL_AWB_LOCK = true` on Android 9+ (API 28), guarded. |
| **AF / OIS / video-stabilisation OFF** | no focus hunting, no frame warping. |
| **Max frame-rate range** | `CONTROL_AE_TARGET_FPS_RANGE` set to the largest range the camera advertises (e.g. 30–30). |
| **Auto re-lock** | if the locked frame goes dark/saturated (user moved finger), AE is briefly unlocked (0.9 s) to re-adapt, then locked again; sample buffer resets. |
| **ROI sampling stride 8 → 4** | ~4× more pixels per frame averaged (≈4800 samples/frame) → better dithering of 8-bit quantization. |
| **RGB estimate from YUV** | R/G ratio per frame computed as a soft skin/finger hint (documented weak prior, not a hard gate). |

### 5.2 Signal analysis (HeartRateAnalyzer + SignalProcessor)
| Change | Detail |
|---|---|
| **Band widened** | band-pass 0.7–4.0 → **0.5–4.0 Hz** (supports bradycardia down to ~42 bpm better). |
| **Perfusion index** | PI = (p95(y) − p5(y)) / DC × 100 — gait range 0.20–40 %. |
| **Skewness** | 3rd standardised moment of the band-passed signal; |skew| ≥ 0.10 required. (Sign is polarity-aware: fingertip luminance pulses *dip* at systole — the analyzer normalises polarity before peak finding.) |
| **Beat template correlation** | beats segmented at peaks, resampled to 48 points, median template, mean Pearson r; ≥ 0.50 required. |
| **Beats minimum** | ≥ 6 detected beats. |
| **`physiological` flag** | AND-gate of the above + fused BPM quality ≥ 0.40; exposed in `Analysis` and reasons for debugging. |
| **Quality formula** | quality = base × (0.30 + 0.70·PI-score) × (0.40 + 0.60·template-score). |

### 5.3 Decision logic (MainActivity)
- Live BPM only shown while an analysis is **physiological** (previously any quality ≥ 0.28 estimate was displayed).
- Finish: ≥ **12 s**, last 3 physiological estimates agree within **5 bpm**, quality ≥ 0.50.
- Hard stop 40 s: success only with ≥ 2 consistent physiological readings; otherwise explicit failure:
  - never physiological → **"No pulse detected — make sure your fingertip (not an object or surface) fully covers the camera and flash, then try again."**
  - was physiological but unstable → "Couldn't get a stable reading. Press gently, stay still, and try again."
- Hints now include: *"No pulse detected — rest your fingertip (not an object) on the camera and flash"*, *"Signal unstable — hold completely still"*, exposure-adjusting notice.
- Confidence thresholds: high ≥ 0.65, medium ≥ 0.50, low below.

### 5.4 Tests added (JVM, synthetic)
- inverted-polarity pulse (systolic dips, like real luminance) → accepted, BPM accurate.
- white noise → `physiological=false`, low quality.
- **AE-hunting simulation** (frequency/amplitude-wandering oscillation) → rejected.
- template correlation: high on clean pulse, low on noise.
- perfusion index: in physiological range for pulse signal, tiny for noise.
- all previous tests retained.

### 5.5 Known limits / next rounds (v1.2+ ideas)
- 30 fps limits HRV: frame-grid quantisation inflates RMSSD ~2.6× (documented in webcam experiments) — HRV is out of scope at camera fps.
- Multi-ROI spatial correlation (pulse is spatially coherent; noise is not) — cheap next liveness feature.
- Data export (CSV of raw luminance series) for field debugging.
- Adaptive multi-harmonic tracking for exercise ranges (150+ bpm); AF/irregular-rhythm detection needs beat-wise logic and much larger validation.

---

## 6. Device validation protocol (recommended before trusting numbers)

1. **Resting reference**: sit, finger on sensor, compare with a pulse oximeter 3× (record both).
2. **Non-living test**: table, sofa, paper, white wall, dark cloth, wooden desk — expect *No pulse detected* every time (not a number).
3. **Motion test**: slight tremor → expect "Signal unstable", no result.
4. **Cold hand**: warm hands, retry.
5. Track failures honestly — even commercial apps fail a % of first attempts; Jo et al. 2022 reported 83.4 % success on first try, 95.3 % after 3 retries.

---

## 7. References

1. Apple Support — *Monitor your heart rate with Apple Watch* (green LEDs flash "hundreds of times per second", 30–210 bpm, adaptive brightness/sampling). https://support.apple.com/en-us/120277
2. Apple — *Using Apple Watch to measure heart rate, calorimetry, and activity* (Nov 2024; foreground green PPG + accelerometer, 5-s windows, background IR every 5 min, duty-cycling, melanin compensation). https://www.apple.com/health/pdf/Heart_Rate_Calorimetry_Activity_on_Apple_Watch_November_2024.pdf
3. Frontiers in Digital Health 2023 — *A calibration method for smartphone camera photoplethysmography* (auto-exposure/tone-mapping distortion; MAE −74 %). https://www.frontiersin.org/journals/digital-health/articles/10.3389/fdgth.2023.1301019/full
4. PLOS ONE 2014 — *iPhone 4s Photoplethysmography: Which Light Color Yields the Most Accurate HR…* (green best; exposure/WB locked). https://journals.plos.org/plosone/article?id=10.1371/journal.pone.0091205
5. Elgendi 2016 — *Optimal Signal Quality Index for Photoplethysmogram Signals* (8 SQIs; skewness best, F1 86/87.2/79.1 %). https://pmc.ncbi.nlm.nih.gov/articles/PMC5597264/
6. pyPPG (Charlton et al.) — template-matching SQI (Li & Clifford 2012). https://pmc.ncbi.nlm.nih.gov/articles/PMC11003363/
7. *Wrist Photoplethysmography Signal Quality Assessment…* Sensors 2022 (basic vs high-quality pulses). https://www.mdpi.com/1424-8220/22/15/5831
8. Analog Devices — *How to Design a Better Pulse Oximeter* (60 dB ambient rejection, pulsed LEDs, √n SNR). https://www.analog.com/en/resources/technical-articles/how-to-design-a-better-pulse-oximeter.html
9. US20150057511A1 — *Sensor and method for continuous health monitoring* (LED modulated kHz lock-in, 75 µs / 100 Hz duty cycle). https://patents.google.com/patent/US20150057511A1/en
10. *Motion limitations of non-contact photoplethysmography…* (artefacts falsely detected as PPG pulse). https://www.researchgate.net/publication/301562345
11. ZumiLabs — *Measuring a Pulse With a Webcam: What Survived Validation* (drift 86.7 % of variance; 30 fps RMSSD inflation; ~1–3 bpm good-condition error). https://zumilabs.com/articles/rppg-webcam-pulse-lessons.html
12. *DistancePPG* (quantization step vs ±1 intensity-unit pulse). https://europepmc.org/api/getPdf?pmcid=PMC4467696
13. Perfusion index reference ranges (PulsHealth knowledge base; pulse-oximetry literature). https://pulshealth.com/knowledge-base/types/HKQuantityTypeIdentifierPeripheralPerfusionIndex/
14. Jo et al. 2022, *Communications Medicine* — smartphone HR/HRV app; ROI & SNR≥0 gating; 95.3 % success after ≤3 tries. https://www.nature.com/articles/s43856-022-00102-x
15. *Reliability factor for accurate remote PPG systems* (rhythmic motion artefacts look like pulses). https://dl.acm.org/doi/fullHtml/10.1145/3594806.3596573
