# StormVR SteamVR / OpenVR bridge (prototype)

This native Windows driver registers StormVR as a virtual HMD in SteamVR. OpenXR applications can use it **through the SteamVR OpenXR runtime** after the user selects SteamVR as the active OpenXR runtime.

## Build

The Windows CI job configures this folder with CMake and downloads the pinned Valve OpenVR driver header (SDK commit `89a78f2224fae83a99334ee87609be92daed17f1`). The resulting driver folder is `stormvr` with `bin/win64/driver_stormvr.dll` and the driver manifest.

## Install (manual prototype)

1. Install SteamVR.
2. Copy the generated `stormvr` driver folder to a permanent location.
3. Run `Install-StormVR-OpenVRDriver.ps1` from the packaged driver folder in PowerShell. It locates SteamVR's `vrpathreg.exe` and registers the driver. Alternatively, run `vrpathreg.exe adddriver <full-path-to-stormvr-folder>` manually.
4. Restart SteamVR and check its headset status.
5. Select SteamVR as the active OpenXR runtime if you want OpenXR apps to route through it.

The driver exposes a virtual 1920×1080 display target with two 960×1080 eye viewports and a nominal 64 mm IPD. It listens for four little-endian float quaternion components over UDP on 127.0.0.1:8766. StormVR Desktop forwards the latest phone orientation to this local bridge.

## Important prototype limits

- This is an early OpenVR server-driver bridge, not a certified headset or a complete OpenXR runtime.
- OpenXR apps reach the device only through SteamVR's OpenXR runtime.
- It currently exposes display metadata and head pose; it does not yet transfer SteamVR compositor eye textures to the phone. The existing desktop capture path remains separate until compositor-frame capture is implemented.
- The driver uses rotational tracking only. It does not provide 6DoF positional tracking, controllers, guardian/boundary, or calibrated optical geometry.
- A physical SteamVR installation and headset runtime test is required. CI only compiles and packages the native driver.
- The OpenVR header is Valve's BSD-licensed SDK interface; see Valve's upstream OpenVR repository and license.
