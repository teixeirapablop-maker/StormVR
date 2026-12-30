# StormVR Android

The Android client is the phone-side VR application.

Planned responsibilities:

- Detect and use the physical gyroscope when present.
- Offer touch-drag Fake Gyroscope when physical tracking is unavailable.
- Receive the desktop stream over Wi-Fi.
- Present a stereoscopic view and calibration controls.
- Provide hybrid 2D setup UI and in-headset 3D panels.

The initial Android implementation must target a documented minimum SDK and verify sensor availability at runtime. Do not label Fake Gyroscope as real sensor tracking.
