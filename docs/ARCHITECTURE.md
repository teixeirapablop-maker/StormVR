# StormVR architecture

## Product topology

StormVR consists of two applications:

- **Android client:** display, VR presentation, head tracking, user settings, and connection management.
- **Windows host:** desktop capture, stream encoding, pairing, and session management.

The applications communicate over a versioned protocol. Wi-Fi is the first transport target. USB is a required transport target and will be implemented behind the same transport interface so session logic does not depend on the connection type.

## Android modules

- **App/UI:** hybrid 2D setup screens and in-headset 3D panels.
- **Tracking:** physical gyroscope when available; touch-drag Fake Gyroscope fallback.
- **VR renderer:** stereoscopic left/right eye rendering, lens distortion calibration, IPD and field-of-view settings.
- **Stream client:** receives video/audio and handles jitter, reconnect, and stream state.
- **Transport:** Wi-Fi first, USB adapter later.
- **Audio:** headset output and spatial-audio foundation.

## Windows modules

- **Host UI:** pairing, display selection, quality presets, and session controls.
- **Capture:** desktop/display capture.
- **Encoder:** versioned media pipeline; hardware-accelerated H.264 encoding is planned, with software fallback where practical.
- **Video framing:** SVF1 envelope carries codec ID and capture timestamp so JPEG and future H.264 payloads are unambiguous.
- **Session server:** discovery, pairing, capability negotiation, and stream lifecycle.
- **Transport:** Wi-Fi first, USB adapter behind the same interface.

## Initial implementation order

1. Establish buildable Android and Windows shells.
2. Define protocol messages, versioning, and secure pairing.
3. Implement Wi-Fi discovery and connection.
4. Implement head tracking and Fake Gyroscope.
5. Implement desktop capture and a low-latency video stream.
6. Add stereoscopic presentation and headset calibration.
7. Add environments, cinema mode, spatial audio, and virtual controls.
8. Add USB transport and installer packaging.
9. Validate on the actual Shinecon headset and target Windows hardware.

## Quality and safety requirements

- Pairing must require explicit user approval.
- Do not expose the desktop stream to unpaired devices.
- Validate message sizes, versions, and session state.
- Prefer hardware video encoding/decoding, but expose quality controls for weaker devices.
- Provide a clear disconnect path and recover cleanly from network loss.
- Distinguish implemented, experimental, and planned features in the UI and documentation.

## Important limitation

A phone headset such as Shinecon is a passive optical holder. Tracking quality depends on the phone's actual sensors. Fake Gyroscope is an interaction fallback, not equivalent to physical 3DoF tracking. Full 6DoF positional tracking requires additional hardware/sensors and is not assumed by this baseline.


## Experimental SteamVR bridge

The Windows package now contains a native OpenVR server-driver prototype under `openvr-driver/`. It registers a virtual HMD with SteamVR, exposes two eye viewports, and receives the phone orientation from the Windows companion over localhost UDP (127.0.0.1:8766). This is an OpenVR driver, not an OpenXR runtime. OpenXR applications may route through it only when SteamVR is installed and selected as the active OpenXR runtime.

The next integration boundary is SteamVR compositor output: acquire the left/right compositor eye frames, encode them, and stream them to Android. Until that is implemented, the existing desktop capture and procedural SBS test paths remain separate. The prototype is rotational-only and requires physical runtime testing.
