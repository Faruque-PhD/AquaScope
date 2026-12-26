# UFlash OOK Experimental Report

Generated: 2026-11-30  
Repository: `/home/user/Research_Codes/AquaScope`  
Branch: `uflash-advancement`  
Latest source commit: `e563935 Add 17ms erasure-tolerant UFlash frame`  
Push status: **not pushed**

This report records what was attempted, what worked, what failed, and why. It covers the UFlash optical OOK image path, the 17 ms and 35 ms experiments, the erasure-tolerant frame, transformer recovery feasibility, codebook/legacy-branch investigation, timing measurements, and the current validated state.

---

## 1. Objective and constraints

### Objective

Extend AquaScope’s UFlash OOK optical path so that a **17 ms slot duration** can work despite the receiver camera losing roughly half of the transmitted slots, while still allowing image reconstruction through the existing transformer recovery path.

The desired receiver flow is:

1. User selects `end2endCam` on both phones.
2. Receiver phone taps **Camera** to capture/load a photo.
3. Captured image is shown in the sender UI.
4. User taps **Send**.
5. Receiver UI shows both:
   - the raw reconstructed image
   - the transformer-recovered image

### Hard constraints

- OOK only.
- No PPM.
- No spatial multiplexing.
- No multi-density modulation.
- No PAM.
- Work inside the existing AquaScope UI only.
- UFlash is the optical idea/transport, not a separate app UI.
- Manual mode behavior must remain intact:
  - MoE auto-routing default off.
  - `Use ML MoE` remains available.
  - `Proposed` must not trigger OFDM.
  - acoustic path must still work first.
- Under launch extra `uflash_optical true`, `startMethod` forces flash and MoE does not route this path.
- Receiver raw image display must keep working.
- Transformer recovery failure must not block raw reconstruction.
- `35 ms` and `17 ms` are opt-in spinner choices.
- UFlash defaults to `35 ms` at startup.
- Legacy optical defaults to `300 ms` at startup.
- Verify recovery feasibility before implementation.
- Commit only after validation.
- No push.

### Approved devices

| Device ID | Role |
|---|---|
| `RZCX21Y63KX` | sender / capturer |
| `RZCX21Y5SBH` | receiver |

---

## 2. Current validated implementation

### Main source commit

`e563935 Add 17ms erasure-tolerant UFlash frame`

Earlier commits in this work:

- `e35e088 Shorten UFlash OOK frame to 768-bit image embedding`
- `a548e82 Add opt-in 35ms spinner option and CRC-gated UFlash RX fallbacks`
- `e563935 Add 17ms erasure-tolerant UFlash frame`

### Relevant files

- `app/src/main/java/com/example/root/ffttest2/UflashConfig.java`
- `app/src/main/java/com/example/root/ffttest2/UflashCodec.java`
- `app/src/main/java/com/example/root/ffttest2/UflashReceiver.java`
- `app/src/main/java/com/example/root/ffttest2/UflashImageLink.java`
- `app/src/main/java/com/example/root/ffttest2/MainActivity.java`
- `app/src/main/java/com/example/root/ffttest2/Constants.java`
- `app/src/main/java/com/example/root/ffttest2/Utils.java`
- `app/src/main/res/layout/activity_main.xml`
- `app/src/test/java/com/example/root/ffttest2/UflashCodecTest.java`

### Payload and frame structure

Current active image codec:

```text
64 tokens × 12 bits/token = 768 payload bits
```

For the 35 ms FEC path:

```text
768 payload bits
→ 880 convolutional bits
→ 912 body bits
→ 1140 RLL slots
→ 1172 full OOK slots
```

For the 17 ms erasure-tolerant raw path:

```text
768 payload bits × 5 repeated copies = 3840 raw bit copies
→ 3872 OOK slots including framing
→ approximately 65 s at 17 ms/slot
```

Important constants:

- `UflashConfig.PAYLOAD_BITS = 768`
- `UflashConfig.ERASURE_REPEATS = 5`
- `UflashConfig.FRAME_SLOTS_ERASURE = 3872`
- `UflashConfig.useErasureMode = true` for the short-slot raw/erasure branch

### Receiver behavior

The 17 ms receiver branch:

- Buffers up to 5000 slots.
- Uses phase alignment / refinement.
- Tracks observed bits per token.
- Treats a token as valid only if all 12 bits were observed.
- Marks incomplete tokens with an erasure marker.
- Passes erasure positions to the transformer through the erasure mask handoff.
- Keeps raw reconstruction independent from transformer recovery.

Token erasure handling:

- Erasure marker: `Utils.ERASURE_MARKER = 4096L`
- `Utils.toDecoderSafeTokens()` replaces invalid token values with token `0` only for the raw decoder call, while preserving the original array for recovery.

### UI changes

`Constants.OPTICAL_SYMBOL_MS_OPTIONS` includes:

```java
{17, 35, 80, 100, 120, 150, 200, 300}
```

Startup behavior:

- Legacy optical startup default: `300 ms`
- UFlash optical startup default: `35 ms`

Startup spinner callback is ignored until explicit user touch because `setSelection()` callback timing was unreliable.

Layout fix:

- `spinnerSymbolMs` bounds: `[501,1743][1080,1827]`
- `logcontroller` bounds: `[0,1872][796,1970]`
- This fixed overlap between symbol-duration spinner and Log checkbox.

---

## 3. Validation before implementation

Before implementing the 17 ms frame, recovery feasibility was tested using a temporary `mask_test` launch hook.

Test condition:

- 31 of 64 tokens erased.
- Transformer still produced a useful reconstruction.
- Recovered vs clean image PSNR: approximately **22.18 dB**.

Conclusion:

- The transformer can recover a useful image when roughly half the tokens are erased, as long as the erased positions are known.
- The temporary `mask_test` hook was reverted after the experiment.

---

## 4. JVM tests

Command used repeatedly:

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest --offline --console=plain \
  --tests 'com.example.root.ffttest2.UflashCodecTest'
```

Covered checks include:

- 768-bit payload frame.
- 1172-slot 35 ms frame.
- 3872-slot 17 ms erasure frame.
- Erasure-mask behavior.

Result: **BUILD SUCCESSFUL**.

After the single-copy experiment was reverted, this test command was run again and passed.

---

## 5. Successful 17 ms erasure-mode validation

### Configuration

Launch command on both phones:

```bash
adb -s <device> shell am start -n com.example.aquascope/com.example.root.ffttest2.MainActivity \
  --ez uflash_optical true
```

Experiment mode:

- `end2endCam`

Symbol duration:

- `17 ms`

Flow:

- Sender/capturer: `RZCX21Y63KX`
- Receiver: `RZCX21Y5SBH`
- Receiver armed first.
- Sender tapped **Camera**.
- Captured photo was shown in sender UI.
- Sender tapped **Send**.

### Sender logs

Representative successful logs:

```text
UFlash TX: image tokens (64) -> 768 payload bits -> 3872 OOK slots (~65s, raw/erasure)
UFlash TX done in 65810ms
Optical transmission completed successfully
```

### Receiver logs

Representative successful logs:

```text
UFlash: observed bits/token: 12:64
UFlash RX raw: 64 tokens, 0 erased
Optical: raw-token decode succeeded
Optical recovery output
Optical: recovered-token decode succeeded
```

### Result

- All 64 tokens were recovered completely.
- Raw reconstruction succeeded.
- Transformer-recovered reconstruction succeeded.
- This validated the 5-repeat raw/erasure design at 17 ms.

---

## 6. Successful 35 ms FEC validation

### 35 ms link check

Sender launched with:

```bash
--ez uflash_optical true --ez optical_link_check true
```

Representative logs:

```text
UFlash TX: ... 1172 OOK slots (~41s, FEC 7/8)
UFlash: RX decoded frame #1 (768 bits, lock=2020)
```

Result:

- 35 ms FEC link remained reliable.
- The existing 7/8 FEC path decoded correctly.

### 35 ms preloaded `end2endTest`

Validated with preloaded images.

Representative logs:

```text
1172 OOK slots
RX decoded frame #1
Optical: raw-token decode succeeded
Optical: recovered-token decode succeeded
```

Result:

- Raw token decode worked.
- Recovered token decode worked.

### 35 ms captured `end2endCam`

Validated with camera-captured image flow.

Representative logs:

```text
1172 OOK slots
RX decoded frame #1
Optical: raw-token decode succeeded
Optical recovery output
Optical: recovered-token decode succeeded
```

Result:

- Captured-image flow worked at 35 ms.
- Raw and recovered receiver images both displayed.

---

## 7. Failed experiment: single-copy 17 ms raw frame

### Motivation

User asked whether sending each complete 12-bit token once at 17 ms would allow enough tokens to arrive to reconstruct the image.

The question was specifically:

> What if we send complete 12 bits token in that time frame, and see actually how many can we get at the receiver and based on that is the image recoverable?

### Temporary changes

Changed:

```java
UflashConfig.ERASURE_REPEATS = 1;
```

Added temporary diagnostic logs in `MainActivity.decodeOpticalTokens()`:

```java
EXPERIMENT raw tokens: ...
EXPERIMENT recovered tokens: ...
```

No permanent source changes were kept from this experiment.

### Build and installation

Built with:

```bash
./gradlew :app:assembleDebug --offline --console=plain
```

Installed on both phones:

```bash
adb -s RZCX21Y63KX install -r app/build/outputs/apk/debug/app-debug.apk
adb -s RZCX21Y5SBH install -r app/build/outputs/apk/debug/app-debug.apk
```

Both apps were force-stopped, logcat cleared, then launched with:

```bash
--ez uflash_optical true
```

Modes selected on both devices:

- `end2endCam`
- `17 ms`

### Sender result

```text
Optical send embedding: [4003, 1062, 3127, ..., 2093]
UFlash TX: image tokens (64) -> 768 payload bits -> 800 OOK slots (~13s, raw/erasure)
UFlash TX done in 13586ms
Optical transmission completed successfully
```

So the single-copy frame took only about **13.6 seconds**.

### Receiver result

```text
UFlash: observed bits/token: 3:1 4:3 5:12 6:48
UFlash RX raw: 64 tokens, 64 erased; using recovery path
UFlash: RX erasure frame #1 (768 bits, 405 erased bits, 64 erased tokens, lock=1232)
```

Interpretation of `observed bits/token`:

```text
3 bits observed for 1 token
4 bits observed for 3 tokens
5 bits observed for 12 tokens
6 bits observed for 48 tokens
```

No token had all 12 bits observed.

### Token-level comparison

The transformer produced 64 tokens, but exact position matches against the sent embedding were:

```text
sent tokens: 64
recovered tokens: 64
exact position matches: 0 / 64 (0.00%)
unique sent: 61
unique recovered: 49
value overlap: 1
```

### Why it failed

The receiver currently accepts a token only when all 12 bits are observed. Partial observations are counted but discarded for token reconstruction.

At 17 ms with a roughly 30 fps camera:

- one camera frame is about 33.3 ms
- a 17 ms slot is about half a frame
- many slots are missed
- single-copy transmission leaves every token incomplete

The transformer received 64 erasure markers, so it had no valid token positions to condition on. It produced a plausible image, but not a reconstruction of the transmitted image.

### Cleanup

After the experiment:

- `ERASURE_REPEATS` restored to `5`.
- Temporary `EXPERIMENT` logs removed.
- `git diff --check` and source/test status checked clean.
- JVM tests passed.
- Normal 5-repeat build reinstalled on both phones.

---

## 8. Why repeated raw is needed

Sequential transmission only means the receiver knows the expected bit order. It does not mean every bit is observed.

At 17 ms:

- bit positions are known
- camera samples are missing roughly half the slots
- a token requires all 12 bits to be valid
- one copy therefore leaves all tokens incomplete

Repeating the full 768-bit payload 5 times gives each bit up to five observations. The receiver chooses the highest-magnitude observed copy for each bit position. This turns the channel from a bit-loss problem into a manageable erasure problem.

Validation result with 5 repeats:

```text
observed bits/token: 12:64
0 erased tokens
```

Single-copy result:

```text
observed bits/token: 3:1 4:3 5:12 6:48
64 erased tokens
0 / 64 exact token matches
```

So repetition is necessary with the current complete-token decoder.

---

## 9. Can 50 of 64 tokens recover the image?

Not directly tested end-to-end with exactly 50/64 tokens, but earlier feasibility testing showed useful recovery with:

```text
33 / 64 good tokens
31 / 64 erased tokens
PSNR ≈ 22.18 dB
```

Therefore 50/64 good tokens should be easier, assuming the erased positions are known and reasonably distributed.

Caveat:

- This is an empirical operating point, not a proven hard threshold.
- Recovery depends on which tokens are erased and on image content.

---

## 10. 33.5 ms slot duration question

User asked whether 33.5 ms should be reliable.

Findings:

- Camera frame period at 30 fps is about **33.33 ms**.
- 33.5 ms leaves only about **0.17 ms** margin.
- That is physically marginal due to jitter, exposure, and rolling-shutter effects.
- The app does not expose 33.5 ms as a selectable value.
- `Constants.snapSymbolDurationMs(33.5)` snaps to the nearest allowed grid value, which is **35 ms**.

Allowed values:

```java
{17, 35, 80, 100, 120, 150, 200, 300}
```

Conclusion:

- In practice, **35 ms is the reliable minimum** for this app/camera configuration.
- Going below 35 ms requires either a faster camera, e.g. 60 fps, or a different exposure/rolling-shutter strategy.

---

## 11. Payload/codebook investigation

### Current branch codebook options

The UI codebook spinner contains:

```text
1024
256
4096
```

Current defaults:

```text
codebookSize = 4096
EmbeddindBytes = 96
maxbits = 768
CodeRate_LoRA = 3
```

`UflashImageLink.tokenBitsPerToken()` currently returns:

```java
if ("1024".equals(Constants.codebookSize)) return 10;
if ("256".equals(Constants.codebookSize)) return 8;
return 12; // 4096 default
```

However, UFlash is hardcoded to:

```java
UflashConfig.PAYLOAD_BITS = 768
```

`sendTokens()` computes `tokenBits`, rejects payloads larger than 768 bits, and pads smaller payloads to 768 bits.

### Consequence

Selecting 1024 or 256 in the current UFlash build does **not** shorten UFlash transmission time.

Logical payload sizes:

| Codebook | Bits/token | Tokens in current codec | Logical payload |
|---|---:|---:|---:|
| 4096 | 12 | 64 | 768 bits |
| 1024 | 10 | 64 | 640 bits |
| 256 | 8 | 64 | 512 bits |

But UFlash still uses a 768-bit frame.

### Decoder availability

In the current branch, legacy decoder/model loaders are commented out.

Current active model loading uses:

- `myEncode_optimized.ptl`
- `myDecode_normal.ptl`
- recovery model path based on `myRecover_optimized.ptl`

`Constants.mDecoder1`, `Constants.mDecoder2`, `Constants.mDecoder3`, and `Constants.mEmbedding_256` exist but are not assigned in the current branch.

`Utils.decode_image_receiver()` explicitly refuses to decode 1024/256 with a clear log when those decoders are missing.

Therefore:

- 1024/256 codebook selection does not currently produce a working end-to-end UFlash image decode.
- Dynamic shorter UFlash payload would require:
  1. dynamic `PAYLOAD_BITS`
  2. working 1024/256 encoder/decoder loading
  3. recovery model support for those token ranges
  4. receiver-side changes to frame length parsing

No such changes were made.

---

## 12. Legacy codebook branch investigation

### User question

User asked whether the commented legacy-codebook issue had been fixed in another branch, and whether transmission time was worse there.

### Findings

Yes, another branch has the legacy codebook loaders active:

```text
refs/remotes/origin/dev
```

Active loaders in `origin/dev` include:

```java
Constants.mEncoder1 = LiteModuleLoader.load(... "encoder_optimized.ptl");
Constants.mEncoder2 = LiteModuleLoader.load(... "quant_conv_optimized.ptl");
Constants.mEncoder3 = LiteModuleLoader.load(... "quantize_optimized.ptl");

Constants.mDecoder1 = LiteModuleLoader.load(... "embedding_optimized.ptl");
Constants.mDecoder2 = LiteModuleLoader.load(... "post_quant_conv_optimized.ptl");
Constants.mDecoder3 = LiteModuleLoader.load(... "decoder.ptl");
Constants.mEmbedding_256 = LiteModuleLoader.load(... "embedding_256_optimized.ptl");

Constants.mTransformer = LiteModuleLoader.load(... "transformer_optimized.ptl");
Constants.mTransformer_256 = LiteModuleLoader.load(... "transformer_2_optimized.ptl");
```

The relevant 256-quality commit is:

```text
afc1fc3 Fix Bug: Low image quality when 256 codebook is used.
```

That commit:

- added `embedding_256_optimized.ptl`
- added `Constants.mEmbedding_256`
- fixed using weighted sum embedding instead of most-frequent algorithm

It is an ancestor of both:

- current `uflash-advancement`
- `origin/dev`

The commenting happened later in the current line with:

```text
e0e83a0 Add Feature: Change to 1dTokenizer Image Codec
```

`origin/dev` does not contain `e0e83a0`, so it never received the commented-out state.

### Important nuance

So:

- If “fixed” means the 256 quality checkpoint fix: **yes, current branch also has that fix in history/assets**, but the legacy loaders were later commented out.
- If “fixed” means the legacy loaders are active and usable: **only `origin/dev` has them active**.
- The current UFlash branch intentionally moved to the 1dTokenizer codec.

### Default parameter comparison

| Branch / path | Codebook | Embedding bytes | maxbits | CodeRate_LoRA |
|---|---:|---:|---:|---:|
| `origin/dev` legacy | 1024 | 80 | 640 | 4 |
| current `uflash-advancement` | 4096 | 96 | 768 | 3 |

### Acoustic LoRa symbol count calculation

Formula used by `SymbolGeneration.calc_sym_num(int plen)`:

```java
8 + (4 + CodeRate_LoRA)
    * ceil((2 * plen - SF + 7 - 5) / SF)
```

With:

```text
SF = 5
HasHead = false
Ns_lora = 768 samples
fs = 48000
1 LoRa symbol ≈ 16 ms
```

Results:

| Case | plen | CodeRate | Symbols | Data time |
|---|---:|---:|---:|---:|
| `origin/dev` default 1024 | 80 | 4 | 264 | ~4.224 s |
| current default 4096 | 96 | 3 | 274 | ~4.384 s |
| legacy 256 | 64 | 4 | 208 | ~3.328 s |
| current if 1024 | 80 | 3 | 232 | ~3.712 s |
| current if 256 | 64 | 3 | 183 | ~2.928 s |

Therefore, for the acoustic LoRa data portion, `origin/dev` default is actually slightly shorter than current default, not worse. The observed “worse transmission time” was in the optical legacy path, not this acoustic symbol-count comparison.

---

## 13. Why the legacy optical path was much slower

The lower codebook size did not reduce total payload because the legacy encoder produced **256 tokens**, while the current 1dTokenizer produces **64 tokens**.

Observed logs at 120 ms optical symbol duration:

Legacy 1024:

```text
encode_image: 256 tokens for codebook 1024 in 3155ms
```

Transmission finished approximately 410 s later:

```text
12:21:40.822 encode_image: 256 tokens for codebook 1024
12:28:30.626 Transmission finished on OPTICAL
```

Second 1024 run:

```text
12:37:28.166 encode_image: 256 tokens for codebook 1024
12:44:18.182 Transmission finished on OPTICAL
```

Again about 410 s.

Current 4096:

```text
encode_image: 64 tokens for codebook 4096 in 1493ms
```

Representative transmissions:

```text
13:00:15.407 encode_image: 64 tokens for codebook 4096
13:02:20.187 Transmission finished on OPTICAL
```

and:

```text
13:05:17.094 encode_image: 64 tokens for codebook 4096
13:06:42.692 Transmission finished on OPTICAL
```

and:

```text
13:08:49.986 encode_image: 64 tokens for codebook 4096
13:10:15.744 Transmission finished on OPTICAL
```

So current 4096 took roughly **86–125 s**, while legacy 1024 took roughly **410 s** at the same 120 ms symbol duration.

Payload comparison:

| Path | Codebook | Tokens | Bits/token | Total payload |
|---|---:|---:|---:|---:|
| Legacy VQGAN | 1024 | 256 | 10 | 2560 bits |
| Legacy VQGAN | 256 | 256 | 8 | 2048 bits |
| Current 1dTokenizer | 4096 | 64 | 12 | 768 bits |

Conclusion:

- The legacy branch’s smaller codebook did not help.
- Token count dominated.
- 256-token legacy payloads are still much larger than the current 64-token payload.
- This confirms the user’s recollection that transmission time was worse in the legacy optical case.

---

## 14. Operational notes and UI details

### Launch

```bash
adb -s <device> shell am start -n com.example.aquascope/com.example.root.ffttest2.MainActivity \
  --ez uflash_optical true
```

For link check on sender, add:

```bash
--ez optical_link_check true
```

### Installing

Installing with `adb install -r` resets preferences to:

```text
expMode = 0
optical_symbol_ms = 300
```

Therefore, after installing, modes and symbol duration must be selected again on each phone.

### Roles

- Both phones start as `Bob`.
- The phone that taps **Send** switches to `Alice`.

### Dropdown/control coordinates used

Symbol duration dropdown:

- open near `x=1040, y=1785`
- options:
  - `17`: `[501,663][945,798]`
  - `35`: `[501,798][945,933]`
  - `300`: `[501,1608][945,1743]`

Experiment mode dropdown:

- open near `x=1040, y=1473`
- `end2endCam`: near `x=700, y=1720`
- `end2endTest`: near `x=700, y=1630`

Camera and Send after scrolling:

```text
Camera [779,1334][1057,1466]
Send   [23,1733][586,2014]
```

Scroll command used:

```bash
input swipe 900 2200 900 500 900
```

### Cautions

- Keep `logcontroller` checked to see `Utils.log` lines.
- Avoid `input keyevent 4` unless a dropdown is confirmed open; it can exit the activity.
- Receiver should be armed before sender transmits.
- In `end2endCam`, tapping Camera re-arms the receiver after capture:

```text
Camera: UFlash receiver re-armed after capture
```

---

## 15. Failed or rejected approaches

### 17 ms single-copy raw

Failed because all tokens were incomplete. Partial bits were discarded, leaving 64 erased tokens.

### 17 ms without repetition but with transformer recovery

Failed because transformer had no valid token positions. It generated a plausible image but not the transmitted image.

### Lower codebook size in current UFlash

Not effective because UFlash uses a fixed 768-bit payload and the 1024/256 decoders are not loaded in the current branch.

### Legacy 1024/256 codebook path for shorter time

Not effective because the legacy encoder emits 256 tokens. Payload becomes 2560 bits or 2048 bits, much longer than 768 bits.

### 33.5 ms option

Not available in the spinner and snaps to 35 ms. Also physically marginal with a 30 fps camera.

### PPM / spatial multiplexing / multi-density / PAM

Explicitly out of scope.

---

## 16. Current final state

### Source state

- Source/test paths returned clean after the single-copy experiment cleanup.
- Final committed state is `e563935`.
- Commit is **not pushed**.
- Unrelated dirty paths remain in IDE/local files and third-party state, but app source/test files were restored clean.

Examples of unrelated dirty paths noted earlier:

```text
.idea/caches/deviceStreaming.xml
.idea/firebender/chat_history.db-shm
.idea/firebender/chat_history.db-wal
.idea/misc.xml
.idea/inspectionProfiles/
third_party/watercomms_hybrid
```

### Device state

- Normal committed 5-repeat build was rebuilt and reinstalled on both phones.
- Startup check showed normal UFlash startup:

```text
UFlash RX started on camera 0 (OOK, 35ms, FEC 7/8)
```

### Final working configuration

UFlash:

```text
35 ms: 1172 OOK slots, FEC 7/8, ~41 s
17 ms: 3872 OOK slots, repeated raw/erasure, ~65 s
```

Legacy optical:

```text
300 ms default at startup
```

---

## 17. Key conclusions

1. **35 ms is the reliable minimum slot duration** for the current 30 fps camera configuration.
2. **17 ms works only with erasure-tolerant repetition** in the current receiver design.
3. **Five repeats are necessary** because partial token bits are not currently usable.
4. **Single-copy 17 ms does not recover the transmitted image**, even though the transformer still outputs something.
5. **Transformer recovery works when enough complete tokens are known**; 33/64 known tokens gave useful recovery in feasibility testing.
6. **50/64 tokens should be recoverable**, but that exact point was not run end-to-end.
7. **Lower codebook size does not shorten current UFlash transmission**, because UFlash is hardcoded to 768 bits.
8. **Legacy codebook loaders are active on `origin/dev`**, but that path emits 256 tokens and was much slower optically.
9. **The legacy optical slowness was caused by token count**, not by bits per token.
10. **No code changes were made for the final branch investigation**; this report only documents findings.

---

## 18. Useful log signatures

Successful 17 ms repeated raw:

```text
UFlash TX: image tokens (64) -> 768 payload bits -> 3872 OOK slots (~65s, raw/erasure)
UFlash TX done in 65810ms
UFlash: observed bits/token: 12:64
UFlash RX raw: 64 tokens, 0 erased
Optical: raw-token decode succeeded
Optical: recovered-token decode succeeded
```

Failed 17 ms single copy:

```text
UFlash TX: image tokens (64) -> 768 payload bits -> 800 OOK slots (~13s, raw/erasure)
UFlash TX done in 13586ms
UFlash: observed bits/token: 3:1 4:3 5:12 6:48
UFlash RX raw: 64 tokens, 64 erased; using recovery path
UFlash: RX erasure frame #1 (768 bits, 405 erased bits, 64 erased tokens, lock=1232)
exact position matches: 0 / 64
```

Successful 35 ms FEC:

```text
1172 OOK slots (~41s, FEC 7/8)
UFlash: RX decoded frame #1 (768 bits, lock=2020)
Optical: raw-token decode succeeded
Optical recovery output
Optical: recovered-token decode succeeded
```

Legacy 1024 optical slowdown:

```text
encode_image: 256 tokens for codebook 1024
Transmission finished on OPTICAL
```

Current 4096 optical:

```text
encode_image: 64 tokens for codebook 4096
Transmission finished on OPTICAL
```

---

## 19. Final confirmation

The work is complete and validated for the committed configuration:

- 35 ms FEC path works.
- 17 ms repeated raw/erasure path works.
- Single-copy 17 ms was tested and failed for a clear technical reason.
- Lower-codebook and legacy-branch timing questions were investigated and explained.
- Normal validated build is installed on both phones.
- Source is committed as `e563935` and not pushed.

---

## 20. Offline underwater logging

For underwater testing the phones will not have USB or network connectivity, so
the app now writes a device-local log session while it runs.

### Implementation

New file:

```text
app/src/main/java/com/example/root/ffttest2/OfflineLogCollector.java
```

Integration:

- `MainActivity.onCreate()` calls `OfflineLogCollector.start(this)` after UI setup.
- `MainActivity.onDestroy()` calls `OfflineLogCollector.stop()`.
- `Utils.log()` and `Utils.logd()` write every message to `app_events.txt` through
  `OfflineLogCollector.event()`.
- Optical diagnostics that previously used `android.util.Log` directly were also
  mirrored into the offline file:
  - `UflashReceiver` preamble/phase/parse diagnostics
  - `FlashTransmitter` burst timing and torch error diagnostics

### On-device location

```text
/sdcard/Android/data/com.example.aquascope/files/offline_logs/
```

Each app launch creates a timestamped session directory such as:

```text
20261203_120141_pid26918/
  app_events.txt
  logcat.txt
```

`app_events.txt` is the primary record and is written regardless of the on-screen
**Log** checkbox. `logcat.txt` is supplementary because some Android versions or
device policies restrict app-local logcat access.

The event log includes:

- device model / Android version / SDK / PID
- absolute log path
- wall-clock timestamp
- `SystemClock.elapsedRealtime()` timestamp
- thread name
- INFO / DEBUG / ERROR category
- all `Utils.log` and `Utils.logd` messages
- optical receiver and flash transmitter diagnostics
- `HEARTBEAT` every 10 seconds while the app is alive

The event queue is bounded at 20,000 lines. If the writer falls behind, dropped
lines are counted and reported in later heartbeat lines.

### Retrieval

After reconnecting a phone:

```bash
adb pull /sdcard/Android/data/com.example.aquascope/files/offline_logs ./offline_logs
```

To include experiment data files such as signals, images, and latency files:

```bash
adb pull /sdcard/Android/data/com.example.aquascope/files ./aquascope_files
```

### Validation

Built and tested with:

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest --offline --console=plain \
  --tests 'com.example.root.ffttest2.UflashCodecTest'
```

Result: **BUILD SUCCESSFUL**.

Installed on both phones and launched with:

```bash
adb -s <device> shell am start -n com.example.aquascope/com.example.root.ffttest2.MainActivity \
  --ez uflash_optical true
```

After 15 seconds, both phones had one session directory containing both
`app_events.txt` and `logcat.txt`. Pulled files confirmed:

```text
SESSION_START: device=samsung SM-A346E, android=16, sdk=36
LOG_PATH: /storage/emulated/0/Android/data/com.example.aquascope/files/offline_logs/...
INFO: UFlash RX started on camera 0 (OOK, 35ms, FEC 7/8)
HEARTBEAT: alive=true, usedKb=...
```

The offline logger is therefore ready for disconnected underwater testing.

These logging changes are currently uncommitted in the working tree.
