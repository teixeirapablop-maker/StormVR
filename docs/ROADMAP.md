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
- [ ] Add stable sensor fusion, calibration, reconnect handling, and monotonic timestamps.
- [ ] Add stronger session authentication and encrypted transport before public release.

## Milestone 2 — Desktop streaming
- [ ] Windows display capture.
- [ ] Hardware/software video encoder selection.
- [ ] Android stream receiver and decoder.
- [ ] Reconnection and latency diagnostics.

## Milestone 3 — VR experience
- [ ] Stereoscopic rendering.
- [ ] Lens alignment and IPD settings.
- [ ] Cinema mode and selectable environments.
- [ ] Spatial audio foundation.

## Milestone 4 — Connectivity and release
- [ ] USB transport.
- [ ] Windows installer.
- [ ] Android APK release packaging.
- [ ] Testing on the actual phone and Shinecon headset.

Only mark runtime features complete after implementation and validation on target hardware. A successful CI build proves compilation, not device-to-device behavior.
