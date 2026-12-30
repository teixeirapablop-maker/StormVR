# StormVR wire protocol — draft 0.1

Status: **draft**. The wire format may change before the first stable release.

## Envelope

Control messages are UTF-8 JSON objects with these required fields:

```json
{
  "version": 1,
  "type": "message_name",
  "sessionId": "opaque-session-id",
  "timestampMs": 0,
  "payload": {}
}
```

- `version`: integer protocol major version.
- `type`: message discriminator.
- `sessionId`: opaque identifier; empty only for discovery and initial pairing.
- `timestampMs`: sender monotonic timestamp in milliseconds.
- `payload`: message-specific object.

## Initial message types

- `discover`
- `host_announcement`
- `pair_request`
- `pair_approved`
- `pair_rejected`
- `capabilities`
- `session_start`
- `session_stop`
- `tracking_sample`
- `stream_info`
- `heartbeat`
- `error`

## Tracking sample

The initial orientation representation is a normalized quaternion:

```json
{
  "version": 1,
  "type": "tracking_sample",
  "sessionId": "session-id",
  "timestampMs": 123456,
  "payload": {
    "mode": "gyro",
    "orientation": { "x": 0, "y": 0, "z": 0, "w": 1 }
  }
}
```

Allowed modes: `gyro` and `fake`. Samples must be timestamped and rate-limited. Implementations must validate quaternion values and reject NaN/infinite components.

## Transport and media

The first control transport target is WebSocket over a local Wi-Fi network. Media transport will be selected after latency and device compatibility testing; it must not be assumed that sending large video frames as JSON is acceptable.

USB will implement the same logical session contract through a separate transport adapter.

## Security

Pairing must use a user-visible approval step and a short-lived pairing secret. Do not transmit permanent credentials in discovery broadcasts. Production pairing and media encryption requirements must be finalized before public release.
