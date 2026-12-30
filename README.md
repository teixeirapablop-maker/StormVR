# StormVR

StormVR is a mobile VR companion for phone-based headsets such as Shinecon, paired with a Windows desktop companion.

## Goals
- Stream a Windows desktop to Android over Wi-Fi; USB is planned.
- Render stereoscopic left/right views.
- Support physical phone gyroscope tracking and touch-based Fake Gyroscope fallback.
- Provide cinema environments, spatial-audio foundations, and a hybrid 2D/3D interface.
- Share a versioned protocol between Android and Windows.

## Structure
- `android/`: Android client.
- `desktop/`: Windows companion.
- `shared/protocol/`: protocol contract.
- `docs/`: architecture and roadmap.

## Status
Foundation stage. No finished APK or EXE exists yet. Features will be marked complete only after implementation and validation.


### Automatic PC discovery

On the Android app's connection card, tap **BUSCAR PC AUTOMATICAMENTE**. StormVR broadcasts a local UDP discovery request; a running Windows companion replies with its reachable local IP. Tap **Usar este IP**, then enter the six-digit code shown on the PC and connect. Discovery uses UDP port 8764; the actual session continues over WebSocket TCP port 8765. If the network blocks broadcast, use the IP displayed by StormVR Desktop manually. Allow the desktop app on Windows private networks.
