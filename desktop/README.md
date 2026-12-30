# StormVR Windows host

## Build

Requires Windows 10/11 and the .NET 8 SDK.

```powershell
dotnet build .\StormVR.Desktop\StormVR.Desktop.csproj -c Release
```

## Wi-Fi pairing and screen preview (alpha)

1. Start StormVR Desktop on the PC.
2. Allow StormVR through Windows Defender Firewall when Windows asks. Select **Private networks** only.
3. Keep the phone and PC on the same Wi-Fi network (guest Wi-Fi / client isolation can block device-to-device traffic).
4. Enter the IPv4 address and six-digit pairing code shown by the desktop app into StormVR on Android.
5. After pairing, the desktop host automatically sends a low-resolution JPEG preview of the primary display to the phone.

The host listens on TCP port **8765** and WebSocket path **/stormvr/**. The current implementation uses a direct `TcpListener` WebSocket handshake, so it does not require an HTTP URL reservation or administrator URL-ACL setup.

If Windows Firewall did not show a prompt, create an inbound rule for the StormVR executable on TCP 8765, limited to Private profile. Do not expose this port to public networks or the internet.

## H.264 preview (experimental)

The Android client advertises H.264 and JPEG support. The Windows host prefers H.264 when a compatible FFmpeg executable is available beside `StormVR.exe` or on `PATH`; otherwise it automatically falls back to JPEG.

The H.264 path uses FFmpeg's Windows Media Foundation encoder (`h264_mf`) and sends Annex-B access units in SVF1 frames. The Android app decodes them with `MediaCodec` directly to a `SurfaceView`. The encoder expects an FFmpeg build that includes the `h264_mf` encoder and the `h264_metadata` / `dump_extra` bitstream filters. Verify availability with:

```powershell
ffmpeg -hide_banner -encoders | findstr h264_mf
ffmpeg -hide_banner -bsfs | findstr h264_metadata
```

The Windows CI packaging workflow downloads a pinned BtbN LGPL shared FFmpeg build, checks that `h264_mf`, `h264_metadata`, and `dump_extra` are present, and places the executable plus its DLLs in the `ffmpeg` subfolder beside StormVR. The installer and portable ZIP are published as workflow artifacts. The FFmpeg binaries remain third-party components; see `ffmpeg/THIRD-PARTY-NOTICE.txt` in the package and the upstream notices. H.264 runtime behavior still requires testing on the actual PC and Android phone; CI validates packaging and encoder availability, not live video playback.

## SteamVR mirror capture (experimental)

Enable **Capture SteamVR window (VR View)** before pairing. Keep the SteamVR VR View mirror window open; StormVR searches for a visible window titled `VR View` (then falls back to a visible window containing `SteamVR`) and captures it as a JPEG source instead of the primary desktop. This mode forces the JPEG path because the current H.264 capture pipeline still reads the primary display. The captured window may be black or incomplete on some GPU/compositor configurations; window capture is a compatibility bridge, not direct access to SteamVR compositor textures. Configure the SteamVR mirror itself to show the desired eye layout.

## Current limitations

- Pairing and preview transport are alpha and still require a real phone-to-PC runtime test.
- JPEG fallback remains available (up to 960 px wide, target 12 FPS).
- Desktop capture currently targets the primary display.
- Tracking currently sends an approximate yaw/pitch quaternion; it is not full 6DoF tracking or a calibrated sensor-fusion solution.
- H.264 is integrated experimentally; end-to-end runtime behavior still requires physical testing.
- Adaptive bitrate, stereoscopic depth, lens correction, spatial audio, and USB transport are not implemented yet.


## Procedural stereo test mode

Enable **“Gerar cena de teste 3D estéreo real”** in the desktop host before pairing. The host renders a simple 3D scene from two separate virtual camera positions and streams the views as JPEG Side-by-Side. The camera orientation follows the latest phone tracking quaternion. Disable this option to return to desktop capture. The separate SBS passthrough checkbox remains for content that is already stereoscopic. This mode validates stereo separation and head-orientation transport; it is not a general-purpose OpenXR driver or 2D-to-3D converter.


## Experimental SteamVR / OpenXR application bridge

The Windows build now includes a native virtual HMD driver in `openvr-driver/`. It is compiled into the Windows package under `openvr-driver/stormvr`. After installing SteamVR, register the folder with SteamVR's `vrpathreg.exe adddriver <full-path-to-driver-folder>`, then restart SteamVR. To use OpenXR apps, SteamVR must be selected as the active OpenXR runtime.

StormVR Desktop forwards the phone's latest normalized orientation quaternion to the native driver over localhost UDP port 8766. The driver reports a virtual HMD with separate left/right eye viewports. This is an experimental OpenVR driver, not a standalone OpenXR runtime. It does not yet stream the SteamVR compositor's rendered eye textures to the phone; the desktop mirror capture path remains separate. See [the driver notes](../openvr-driver/README.md) before installing.


## Direct SteamVR compositor capture (experimental)

The Windows package includes `openvr-driver/bridge/StormVRCompositorBridge.exe` and its pinned `openvr_api.dll`. Enable **Capture directly from SteamVR compositor (D3D11)** to launch this helper. It requests the undistorted left/right mirror textures from `IVRCompositor::GetMirrorTextureD3D11`, copies them to CPU-readable staging textures, packs the eyes side-by-side, and sends raw BGRA frames to the desktop host over loopback TCP port 8767. The host converts them to JPEG and sends SVF1 frames to Android with `layout: side_by_side`.

This mode requires SteamVR and a VR application actively rendering. It is not zero-copy; GPU-to-CPU readback and JPEG encoding add overhead. If the compositor, graphics adapter, or mirror textures are unavailable, use the VR View window capture or desktop capture modes. The native bridge is experimental and has not been validated against every SteamVR runtime or GPU.


### Audio controls

The desktop companion lists active Windows playback endpoints in the **CAPTURAR ÁUDIO DE** selector. The selected endpoint is captured with WASAPI loopback; if no endpoint is selected, StormVR uses the Windows default multimedia output. On Android, the **Áudio do PC** panel controls playback volume and mute. Audio is buffered in a bounded queue to favor live playback over delayed audio. Android periodically estimates the PC-to-phone clock offset using a four-timestamp exchange. PCM playback uses a bounded queue and a small playback-speed correction to absorb clock drift. This is an alpha mechanism, not a measured A/V sync guarantee or a high-quality asynchronous resampler. Android also has an optional head-tracked binaural approximation for a virtual source fixed in front of the listener. It is not an individualized measured HRTF and should be treated as experimental.


## USB tethering

StormVR Desktop listens on all IPv4 interfaces on TCP port 8765. The connection panel automatically refreshes and lists the PC's Wi-Fi and USB/RNDIS IPv4 addresses. To connect by cable, connect the Android phone to Windows, enable **USB tethering / Compartilhamento USB** in Android network settings, then type the Windows address shown on the **USB/RNDIS** line into the StormVR Android app and use the regular pairing code. The protocol, video, tracking, and audio paths are unchanged.

This is USB tethering over RNDIS, not a direct USB serial link. Android requires the user to enable tethering; StormVR cannot switch it on silently. If Windows labels the interface differently, check **OUTRAS REDES**. Wi-Fi remains available as fallback. Test with the actual phone and PC before treating USB connectivity as validated.


## Automatic discovery

The desktop host listens for the exact UDP discovery marker `STORMVR_DISCOVER_V1` on port `8764` and responds only to the sender with the matching local IPv4 address and WebSocket port `8765`. Allow StormVR Desktop on **Private networks** in Windows Firewall so the Android app can discover it. Discovery does not expose the six-digit pairing code; the user still enters the code shown in the desktop app. If broadcast is blocked by a router, guest network, firewall, VPN, or USB tethering driver, enter the IP shown in the desktop app manually.


## Connection quality and adaptive streaming (alpha)

After pairing, the Android client echoes the monotonic timestamp in each heartbeat pong and calculates smoothed round-trip time (RTT) and jitter locally. It periodically reports those measurements with received FPS. The Windows host uses the combined signals to choose conservative JPEG quality/resolution/frame-rate profiles; the H.264 path keeps its negotiated resolution and encoder bitrate but adapts capture cadence. The desktop status line reports the latest client FPS, RTT, jitter, and selected quality tier. RTT is a round-trip control-message measurement, not one-way video latency or measured glass-to-glass delay. Thresholds are initial heuristics and must be tuned using the target phone, Wi-Fi router, and USB tethering link.


## Adaptive H.264 bitrate and resolution

Quality-tier selection uses hysteresis to avoid oscillation: two consecutive degraded feedback samples trigger a one-tier reduction, while five consecutive healthy samples are required for a one-tier increase. The controller considers FPS, RTT, jitter, and observed delivered video throughput. These thresholds are conservative starting heuristics and need tuning on real devices.

The Android client reports observed incoming SVF1 video throughput over a rolling feedback interval, alongside receive FPS, heartbeat RTT, and jitter. The throughput value is the rate of video bytes actually delivered to the app; it is not a speed test and does not reveal unused network capacity. The Windows host uses its feedback-driven quality tier to restart the FFmpeg H.264 encoder at a frame boundary with a matching resolution/bitrate profile:

- Low: 320 px wide, approximately 450 kbps, 160 ms capture interval.
- Medium: 480 px wide, approximately 900 kbps, 110 ms capture interval.
- High: up to 640 px wide, approximately 1600 kbps, 83 ms capture interval.

Each encoder restart announces updated dimensions and bitrate in `stream_info`; Android recreates MediaCodec when dimensions change. Expect a short interruption while the new encoder emits its first keyframe. This remains alpha behavior and requires physical Wi-Fi/USB testing; it is not yet a measured available-bandwidth controller.


### H.264 Side-by-Side passthrough

When the source desktop is already displaying Side-by-Side stereo content, enable the SBS input option. If the Android client advertises H.264 and the H.264 encoder is available, the host now encodes that existing SBS frame as H.264 and announces `layout: side_by_side`. Android decodes once and crops the two eye viewports in its OpenGL renderer. If H.264 startup or adaptive restart fails, the host falls back to JPEG while preserving the SBS layout. This does not generate depth from a mono desktop image. The stereo test scene and direct SteamVR compositor path continue to use their dedicated JPEG pipelines.


### Shinecon optical alignment controls

In the Android immersive viewer, the lens calibration panel now provides separate horizontal and vertical center offsets for the left and right eye. Adjust one eye at a time while viewing a centered calibration grid or high-contrast target; use small changes and stop if eye strain or discomfort occurs. The reset control restores neutral optical centers, 64 mm IPD, and 12% radial strength. These values are session-local and are not yet saved per headset; the correct calibration has to be verified on the actual Shinecon optics.

The immersive viewer's **GRADE ÓPTICA** toggle replaces the video with a grid, concentric ring, and center cross rendered inside the same OpenGL shader path as the video. This is useful for inspecting per-eye centering and distortion; return to **VÍDEO** to resume the stream. The calibration profile is saved locally on the Android device and restored at the next launch.


### Android headset optical profiles
The Android immersive calibration panel supports named local headset profiles. Each profile stores IPD, legacy radial strength, Brown–Conrady-style radial (K1/K2) and tangential (P1/P2) coefficients, plus independent optical centers for both eyes. The built-in Shinecon profile is a generic starting point, not measured device calibration. Advanced geometric correction currently applies to the H.264/OpenGL path; JPEG retains its earlier radial mesh correction.


### JPEG optical calibration parity
JPEG stereo rendering now uses a 40×40 bitmap mesh per eye with the same radial K1/K2, tangential P1/P2 and independent eye-center parameters as the H.264/OpenGL shader. This aligns calibration controls across codecs. JPEG rendering cost and edge quality still require physical-device testing.
