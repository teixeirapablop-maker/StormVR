# StormVR Windows host

## Build

Requires Windows 10/11 and the .NET 8 SDK.

```powershell
dotnet build .\StormVR.Desktop\StormVR.Desktop.csproj -c Release
```

## Wi-Fi pairing (alpha)

1. Start StormVR Desktop on the PC.
2. Allow StormVR through Windows Defender Firewall when Windows asks. Select **Private networks** only.
3. Keep the phone and PC on the same Wi-Fi network (guest Wi-Fi / client isolation can block device-to-device traffic).
4. Enter the IPv4 address and six-digit pairing code shown by the desktop app into StormVR on Android.
5. Move the phone. The desktop status should show incoming orientation samples.

The host listens on TCP port **8765** and WebSocket path **/stormvr/**. The current implementation uses a direct `TcpListener` WebSocket handshake, so it does not require an HTTP URL reservation or administrator URL-ACL setup.

If Windows Firewall did not show a prompt, create an inbound rule for the StormVR executable on TCP 8765, limited to Private profile. Do not expose this port to public networks or the internet.

## Current limitations

- Pairing and tracking transport are alpha and still require a real phone-to-PC runtime test.
- Tracking currently sends an approximate yaw/pitch quaternion; it is not full 6DoF tracking or a calibrated sensor-fusion solution.
- Desktop capture, video encoding, Android video decoding, stereoscopic rendering, and USB transport are not implemented yet.
