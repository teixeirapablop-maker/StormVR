# StormVR shared protocol

This folder defines the transport-independent contract used by Android and Windows.

## Baseline requirements

- Every message carries a protocol version, message type, and session identifier.
- Pairing is explicit and must be approved on both sides.
- Capability negotiation happens before a stream starts.
- Control messages and media packets use separate channels.
- Implementations must reject unknown mandatory protocol versions and malformed payloads.

## Planned message families

- Discovery: host announcement and client discovery.
- Pairing: pairing request, approval, rejection, and session token exchange.
- Capabilities: supported transports, codecs, resolutions, refresh rates, and tracking modes.
- Session: start, pause, resume, stop, and disconnect.
- Tracking: timestamped orientation samples and tracking mode.
- Media: video/audio stream metadata and packet framing.
- Diagnostics: latency, dropped frames, decode time, and connection quality.

See [PROTOCOL.md](PROTOCOL.md) for the initial wire contract.
