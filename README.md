# StormVR

StormVR is a mobile VR companion for phone-based headsets such as Shinecon, paired with a Windows desktop companion.

## Goals
- Stream a Windows desktop to Android over Wi-Fi; USB is a planned transport.
- Render stereoscopic left/right views.
- Support physical phone gyroscope tracking and touch-based Fake Gyroscope fallback.
- Provide cinema environments, spatial-audio foundations, and a hybrid 2D/3D interface.
- Share a versioned protocol between Android and Windows.

## Repository
- `android/`: Android VR client.
- `desktop/`: Windows companion host.
- `shared/protocol/`: transport-independent protocol contract.
- `docs/`: architecture and roadmap.

## Status
Foundation stage. This repository does not yet contain a finished APK or EXE. Features are marked complete only after implementation and validation.
