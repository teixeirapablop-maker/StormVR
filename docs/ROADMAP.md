# StormVR roadmap

## Milestone 0 — Repository foundation
- [x] Repository structure and architecture notes.
- [x] Versioned control protocol draft.
- [x] Android Gradle project and launcher / pairing screen.
- [x] Windows .NET desktop host shell.
- [x] CI workflows for Android and Windows builds.
- [x] Android debug APK build validated in GitHub Actions.
- [x] Windows desktop build validated in GitHub Actions.

## Milestone 1 — Pairing and tracking
- [x] Android WebSocket client and six-digit pairing request.
- [x] Windows LAN WebSocket host (direct TCP listener; no HTTP URL ACL).
- [x] Fake Gyroscope touch input.
- [x] Gyroscope input and timestamped quaternion messages (alpha implementation).
- [x] Basic host-side quaternion validation.
- [ ] Validate pairing and live tracking on a physical Android phone and Windows PC.
- [x] Prefer Android Rotation Vector orientation sensor when available; gyroscope integration remains fallback.
- [ ] Add sensor calibration, reconnect handling, and monotonic timestamps.
- [ ] Add stronger session authentication and encrypted transport before public release.

## Milestone 2 — Desktop streaming
- [x] Primary-display capture on Windows.
- [x] JPEG binary-frame transport over the paired WebSocket.
- [x] Android JPEG decoding and live preview surface.
- [ ] Validate real-time preview on the target phone and measure throughput / latency.
- [ ] Replace JPEG preview with H.264 hardware/software encoder pipeline.
- [ ] Add Android MediaCodec decoder, adaptive bitrate, and reconnect handling.

## Milestone 3 — VR experience
- [x] Basic side-by-side duplicate preview (alpha; not true stereoscopic depth).
- [x] IPD adjustment control (visual alignment only; requires optical calibration).
- [x] Immersive fullscreen VR viewer (Android system bars hidden; CI validation pending).
- [x] Selectable immersive backdrop presets (Space, Cinema, Mountains, Aurora; static environment alpha).
- [ ] Head-tracked 360° environments with panorama assets and horizon stabilization.
- [ ] True stereoscopic rendering with separate eye views and lens distortion correction.
- [ ] Spatial audio foundation.

## Milestone 4 — Connectivity and release
- [ ] USB transport.
- [ ] Windows installer.
- [ ] Android APK release packaging.
- [ ] Testing on the actual phone and Shinecon headset.

The current Android head-tracking path uses Rotation Vector when available and falls back to gyroscope integration; device-specific calibration and drift validation remain outstanding.

Only mark runtime features complete after implementation and validation on target hardware. A successful CI build proves compilation, not device-to-device behavior.
