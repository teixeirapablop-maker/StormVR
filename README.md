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
