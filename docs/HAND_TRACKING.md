# StormVR Hand Tracking — performance design

## Tracking pipeline

The Android hand controller uses Google's on-device MediaPipe Hand Landmarker (21 hand landmarks) as the detector. The camera/inference path must use a latest-frame-only queue: if inference is busy, discard the incoming frame instead of building a backlog. Old frames are worse than dropped frames for interactive control.

Official Android integration: https://developers.google.com/edge/mediapipe/solutions/setup_android
Official model: https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task
The model is processed locally; camera frames are not uploaded. The model asset is downloaded over HTTPS to a temporary `.download` file, checked for an HTTP 200 response and plausible/completed byte count, then renamed into place; failed or interrupted downloads are discarded so a partial asset is never treated as ready. The handedness category score is used as a conservative confidence gate (minimum 0.55); this is a classification score, not a separate detector-confidence measurement. Frames without a hand, with incomplete landmarks, or with a weak handedness classification do not update the virtual viewpoint; the pinch edge state is reset so a later valid hand can trigger a fresh gesture. The Android implementation attempts the MediaPipe GPU delegate first and recreates the task with the CPU delegate if GPU initialization fails. The selected delegate is reported in the status line. GPU task creation and every `detectAsync` submission are serialized on the same dedicated executor, as required by MediaPipe's Android GPU delegate threading contract. CI can validate compilation but cannot validate GPU driver compatibility; confirm the active delegate and measured frame age on the physical phone.

## Latency rules

- Camera analysis must run off the UI thread.
- Use LIVE_STREAM + detectAsync and CameraX STRATEGY_KEEP_ONLY_LATEST.
- Never queue multiple frames waiting for inference.
- Reuse the landmarker and image buffers; do not recreate the model per frame.
- Start with one tracked hand and a reduced analysis stream (around 480p); raise resolution only if confidence requires it.
- Try the MediaPipe GPU delegate during model initialization; if it fails, recreate the task with CPU and continue.
- Initialize the GPU task and submit all `detectAsync` calls on the same single-thread executor; do not move GPU inference submissions to CameraX's analyzer thread.
- Unbind camera use cases when the app pauses; close the landmarker and worker executors when the Activity is destroyed.
- Measure frame age from the start of CameraX analysis until the MediaPipe result callback; expose the latest sample and processed FPS in the UI. This is an end-to-end software-pipeline measurement, not a hardware camera-exposure timestamp.
- Do not extrapolate stale detections. A missing/low-confidence hand pauses hand control rather than snapping the view.

## Motion response

`HandTrackingEngine` converts normalized hand position into yaw/pitch. It uses an adaptive One Euro filter: more filtering while the hand is nearly still, less filtering during fast motion. The velocity estimate is low-pass filtered before prediction, raw velocity is bounded, and the prediction horizon is capped at 18 ms so noisy landmark movement is not amplified into a large lead. A soft dead zone removes small stationary tremors without an abrupt threshold edge. A response-profile-specific angular slew limiter caps output change per second (220°/s Smooth, 360°/s Balanced, 540°/s Fast) to prevent single-frame pose jumps while preserving faster turns in the Fast profile. Recenter captures the current hand position as neutral and clears the pose offset; the hand panel also exposes an explicit “Calibrar centro da mão” control. A debounced thumb-index pinch gesture triggers recenter once per pinch, rather than repeatedly while the fingers remain together. After tracking loss, the first confident position becomes the new neutral point and the last view pose is carried as an offset, including when measured spatial bounds are active. This prevents a reacquisition jump without requiring camera coordinates to remain identical. These are software safeguards, not a guarantee against every camera-coordinate discontinuity; confirm response on the physical phone.

## Response profiles

The hand controller exposes three One Euro filter profiles: Smooth (2.0 Hz minimum cutoff, 0.12 speed coefficient), Balanced (3.0 Hz, 0.22), and Fast (4.5 Hz, 0.35). Higher cutoff and speed coefficient reduce filtering lag during quick movement; Smooth prioritizes jitter suppression. Changing profile resets filter history so old samples do not blend into the new tuning. The selected profile is stored with the other hand calibration settings. These are tuning presets, not guaranteed latency values; actual performance depends on the phone camera, thermal state, and MediaPipe delegate.

## Visual and motion calibration

The live rear-camera preview uses `FIT_CENTER` so it does not intentionally crop the preview edges. The analysis callback reports the dimensions of the rotated bitmap; the preview frame is sized to that aspect ratio, and a green marker overlays the normalized palm-center coordinates returned by MediaPipe. The marker is a visual alignment diagnostic, not proof of pixel-perfect equivalence between CameraX Preview and ImageAnalysis crop regions; confirm alignment on the physical phone and its display rotation. The user can see a live hand-detected indicator, a palm-center marker, and a warning to check rear-camera obstruction and lighting. The user can tune horizontal range (20–100 degrees) and vertical range (15–75 degrees), invert either axis independently, and restore defaults. These values are persisted in Android preferences and applied by resetting the adaptive filters when a calibration changes. The guided spatial calibration captures five palm-center samples in order: center, left, right, top, and bottom. It accepts the measured bounds only when the center lies inside both axes and each measured span is at least 0.08 of the normalized camera frame; invalid captures restart the wizard rather than applying unstable bounds. The six normalized values are persisted locally and map the measured edges to the configured yaw/pitch limits with independent positive/negative extents. The user can remove the custom spatial calibration to return to the default normalized mapping. The wizard uses already-produced hand cursor samples and does not add work to the per-frame inference pipeline.

## Physical camera placement

The camera must have an unobstructed view of the hand. The headset may cover the phone's rear camera depending on the Shinecon tray/opening and phone orientation. Add a camera-view diagnostic before enabling hand control in the headset. If the rear camera cannot see the hand, provide front-camera selection only if the user's physical setup allows it; otherwise retain touch control.

## Acceptance targets

- No frame backlog; always process the newest available frame.
- Aim for camera-to-orientation update below 80 ms on supported hardware; measure on the actual phone rather than promising a fixed latency.
- Stable stationary hand without visible jitter.
- Fast lateral movement should respond immediately, without a long trailing effect.
- On hand loss, do not synthesize movement from stale frames; show tracking-lost status and keep the last valid orientation until a new confident result arrives.
- Camera and inference stop when the app is backgrounded.
