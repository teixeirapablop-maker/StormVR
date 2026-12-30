using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Net.NetworkInformation;
using System.Net.WebSockets;
using System.Drawing.Imaging;
using System.Security.Cryptography;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using NAudio.CoreAudioApi;

namespace StormVR.Desktop;

internal sealed record AudioDeviceChoice(string Name, string Id);

public sealed class MainForm : Form
{
    private const int Port = 8765;
    private const int DiscoveryPort = 8764;
    private const string DiscoveryRequest = "STORMVR_DISCOVER_V1";
    private const string Route = "/stormvr/";
    private static readonly SemaphoreSlim SocketSendGate = new(1, 1);
    private readonly Label _status;
    private readonly Label _address;
    private readonly Label _pairCode;
    private readonly Label _tracking;
    private readonly ComboBox _audioDevice;
    private string _audioDeviceId = "";
    private volatile bool _sideBySideInput;
    private volatile bool _stereoSceneEnabled;
    private volatile bool _steamVrMirrorEnabled;
    private volatile bool _steamVrCompositorEnabled;
    private readonly object _trackingGate = new();
    private (double X, double Y, double Z, double W) _latestOrientation = (0, 0, 0, 1);
    private readonly UdpClient _poseBridge = new();
    private readonly IPEndPoint _poseBridgeEndpoint = new(IPAddress.Loopback, 8766);
    private readonly TcpListener _listener = new(IPAddress.Any, Port);
    private readonly CancellationTokenSource _shutdown = new();
    private readonly string _code = Random.Shared.Next(100000, 1000000).ToString();

    public MainForm()
    {
        Text = "StormVR Desktop";
        Width = 800; Height = 720; MinimumSize = new Size(680, 660);
        BackColor = Color.FromArgb(8, 11, 22); ForeColor = Color.White;
        StartPosition = FormStartPosition.CenterScreen;

        var title = new Label { Text = "STORMVR", AutoSize = true, Font = new Font("Segoe UI", 25, FontStyle.Bold), ForeColor = Color.White, Location = new Point(28, 24) };
        var subtitle = new Label { Text = "DESKTOP COMPANION • WI-FI + USB", AutoSize = true, Font = new Font("Segoe UI", 9, FontStyle.Bold), ForeColor = Color.FromArgb(139, 124, 255), Location = new Point(32, 70) };
        _status = new Label { Text = "Iniciando servidor local...", AutoSize = true, Font = new Font("Segoe UI", 12), ForeColor = Color.White, Location = new Point(32, 130) };
        _address = new Label { Text = GetConnectionAddresses(), AutoSize = false, Width = 710, Height = 58, ForeColor = Color.LightGray, Location = new Point(32, 165) };
        _pairCode = new Label { Text = $"CÓDIGO DE PAREAMENTO: {_code}", AutoSize = true, Font = new Font("Segoe UI", 16, FontStyle.Bold), ForeColor = Color.FromArgb(139, 124, 255), Location = new Point(32, 235) };
        _tracking = new Label { Text = "Aguardando dados de movimento...", AutoSize = true, ForeColor = Color.LightGray, Location = new Point(32, 290) };
        var sbsInput = new CheckBox { Text = "A tela do PC já está em Side-by-Side (SBS) — enviar estéreo", AutoSize = true, Location = new Point(32, 330), ForeColor = Color.FromArgb(190, 180, 255), BackColor = BackColor };
        sbsInput.CheckedChanged += (_, _) => _sideBySideInput = sbsInput.Checked;
        var stereoScene = new CheckBox { Text = "Gerar cena de teste 3D estéreo real (duas câmeras / dois olhos)", AutoSize = true, Location = new Point(32, 365), ForeColor = Color.FromArgb(110, 220, 255), BackColor = BackColor };
        stereoScene.CheckedChanged += (_, _) => _stereoSceneEnabled = stereoScene.Checked;
        var steamVrMirror = new CheckBox { Text = "Capturar janela do SteamVR (VR View) em vez da área de trabalho", AutoSize = true, Location = new Point(32, 400), ForeColor = Color.FromArgb(100, 220, 190), BackColor = BackColor };
        steamVrMirror.CheckedChanged += (_, _) => _steamVrMirrorEnabled = steamVrMirror.Checked;
        var steamVrCompositor = new CheckBox { Text = "Capturar diretamente as texturas dos dois olhos pelo compositor SteamVR (D3D11)", AutoSize = true, Location = new Point(32, 435), ForeColor = Color.FromArgb(255, 190, 110), BackColor = BackColor };
        steamVrCompositor.CheckedChanged += (_, _) => _steamVrCompositorEnabled = steamVrCompositor.Checked;
        var audioLabel = new Label { Text = "CAPTURAR ÁUDIO DE:", AutoSize = true, Location = new Point(32, 470), ForeColor = Color.LightGray, Font = new Font("Segoe UI", 9, FontStyle.Bold) };
        _audioDevice = new ComboBox { Location = new Point(32, 495), Width = 710, DropDownStyle = ComboBoxStyle.DropDownList, BackColor = Color.FromArgb(21, 29, 48), ForeColor = Color.White };
        try
        {
            using var enumerator = new MMDeviceEnumerator();
            var devices = new List<AudioDeviceChoice> { new("Padrão do Windows", "") };
            devices.AddRange(enumerator.EnumerateAudioEndPoints(DataFlow.Render, DeviceState.Active)
                .Select(device => new AudioDeviceChoice(device.FriendlyName, device.ID)));
            _audioDevice.DataSource = devices;
            _audioDevice.DisplayMember = nameof(AudioDeviceChoice.Name);
            _audioDevice.SelectedIndexChanged += (_, _) => _audioDeviceId = (_audioDevice.SelectedItem as AudioDeviceChoice)?.Id ?? "";
            if (devices.Count > 0) _audioDevice.SelectedIndex = 0;
            _audioDeviceId = (_audioDevice.SelectedItem as AudioDeviceChoice)?.Id ?? "";
        }
        catch (Exception ex) { SetStatus($"Não foi possível listar saídas de áudio: {ex.Message}"); }
        var note = new Label { Text = "A captura do compositor usa uma ponte OpenVR/D3D11 separada e envia os olhos esquerdo e direito em SBS. Requer SteamVR ativo e um aplicativo VR renderizando. A captura VR View continua disponível como alternativa.", AutoSize = false, Width = 710, Height = 90, Location = new Point(32, 535), ForeColor = Color.Gray };
        Controls.AddRange([title, subtitle, _status, _address, _pairCode, _tracking, sbsInput, stereoScene, steamVrMirror, steamVrCompositor, audioLabel, _audioDevice, note]);
        var addressRefresh = new System.Windows.Forms.Timer { Interval = 2000 };
        addressRefresh.Tick += (_, _) => _address.Text = GetConnectionAddresses();
        addressRefresh.Start();
        Shown += (_, _) => StartHost();
        FormClosing += (_, _) => { _shutdown.Cancel(); _listener.Stop(); _poseBridge.Dispose(); };
    }

    private async void StartHost()
    {
        try
        {
            _listener.Start(16);
            _ = RunDiscoveryListener(_shutdown.Token);
            SetStatus($"Servidor ativo na porta {Port} • descoberta automática ativa");
            while (!_shutdown.IsCancellationRequested)
            {
                var client = await _listener.AcceptTcpClientAsync(_shutdown.Token);
                _ = HandleClient(client, _shutdown.Token);
            }
        }
        catch (OperationCanceledException) { }
        catch (ObjectDisposedException) when (_shutdown.IsCancellationRequested) { }
        catch (SocketException) when (_shutdown.IsCancellationRequested) { }
        catch (Exception ex) { SetStatus($"Não foi possível iniciar o servidor: {ex.Message}"); }
    }

    private async Task HandleClient(TcpClient client, CancellationToken token)
    {
        using (client)
        {
            client.NoDelay = true;
            try
            {
                var stream = client.GetStream();
                var headers = await ReadHttpHeaders(stream, token);
                if (!TryGetHeader(headers, "GET ", out var requestLine) ||
                    !requestLine.StartsWith($"{Route} ", StringComparison.Ordinal))
                    return;

                if (!TryGetHeader(headers, "Sec-WebSocket-Key:", out var key) ||
                    !TryGetHeader(headers, "Upgrade:", out var upgrade) ||
                    !upgrade.Equals("websocket", StringComparison.OrdinalIgnoreCase) ||
                    !TryGetHeader(headers, "Connection:", out var connection) ||
                    !connection.Split(',').Any(v => v.Trim().Equals("Upgrade", StringComparison.OrdinalIgnoreCase)) ||
                    !headers.Contains("Sec-WebSocket-Version: 13", StringComparison.OrdinalIgnoreCase))
                    return;

                var accept = Convert.ToBase64String(SHA1.HashData(Encoding.ASCII.GetBytes(
                    key.Trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
                var response = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                    $"Sec-WebSocket-Accept: {accept}\r\n\r\n";
                var responseBytes = Encoding.ASCII.GetBytes(response);
                await stream.WriteAsync(responseBytes, token);

                using var socket = WebSocket.CreateFromStream(stream, true, null, TimeSpan.FromSeconds(30));
                await Send(socket, new { version = 1, type = "host_announcement" }, token);
                SetStatus($"Celular conectado • {client.Client.RemoteEndPoint}");

                var buffer = new byte[8192];
                var paired = false;
                var jpegSettings = new AdaptiveStreamSettings();
                while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
                {
                    using var message = new MemoryStream();
                    WebSocketReceiveResult result;
                    do
                    {
                        result = await socket.ReceiveAsync(new ArraySegment<byte>(buffer), token);
                        if (result.MessageType == WebSocketMessageType.Close) return;
                        if (result.MessageType != WebSocketMessageType.Text || message.Length + result.Count > 16384)
                            return;
                        message.Write(buffer, 0, result.Count);
                    } while (!result.EndOfMessage);

                    using var doc = JsonDocument.Parse(message.ToArray());
                    var root = doc.RootElement;
                    if (root.ValueKind != JsonValueKind.Object || root.TryGetProperty("version", out var version) is false ||
                        version.GetInt32() != 1)
                        continue;

                    var type = root.TryGetProperty("type", out var t) ? t.GetString() : "";
                    if (type == "pair_request")
                    {
                        var supplied = root.TryGetProperty("code", out var c) ? c.GetString() : "";
                        paired = supplied == _code;
                        await Send(socket, new { version = 1, type = paired ? "pair_approved" : "pair_rejected" }, token);
                        SetStatus(paired ? "Celular pareado • iniciando transmissão da tela" : "Código incorreto • tentativa recusada");
                        if (paired)
                        {
                            var requestedCodecs = root.TryGetProperty("videoCodecs", out var codecs) && codecs.ValueKind == JsonValueKind.Array
                                ? codecs.EnumerateArray().Where(v => v.ValueKind == JsonValueKind.String).Select(v => v.GetString()).ToArray()
                                : [];
                            var stereoLayout = (_sideBySideInput || _stereoSceneEnabled) ? "side_by_side" : "mono";
                            if (requestedCodecs.Contains("h264", StringComparer.OrdinalIgnoreCase) && stereoLayout == "mono" && !_steamVrMirrorEnabled && !_steamVrCompositorEnabled)
                            {
                                var bounds = Screen.PrimaryScreen?.Bounds ?? new Rectangle(0, 0, 640, 360);
                                var width = Math.Min(640, bounds.Width) & ~1;
                                var height = Math.Max(2, (int)Math.Round(bounds.Height * (width / (double)bounds.Width)) & ~1);
                                var initialProfile = jpegSettings.SnapshotH264(width, height);
                                width = initialProfile.Width;
                                height = initialProfile.Height;
                                var encoder = CreateH264Encoder(socket, token, width, height, initialProfile.BitrateKbps);
                                if (encoder is not null)
                                {
                                    await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "h264", width, height, bitrateKbps = initialProfile.BitrateKbps, targetFps = 12 }, token);
                                    _ = StreamDesktopH264(socket, token, encoder, jpegSettings, width, height, initialProfile);
                                }
                                else
                                {
                                    await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = stereoLayout, source = _steamVrMirrorEnabled ? "steamvr_mirror_window" : "desktop", targetFps = 12, maxWidth = 960 }, token);
                                    _ = StreamDesktop(socket, token, jpegSettings, _steamVrMirrorEnabled);
                                }
                            }
                            else if (_steamVrCompositorEnabled)
                            {
                                await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = "side_by_side", source = "steamvr_compositor_d3d11", targetFps = 30, maxWidth = 960 }, token);
                                _ = StreamSteamVrCompositor(socket, token, jpegSettings);
                                SetStatus("SteamVR compositor • capturando os dois olhos via D3D11");
                            }
                            else if (_stereoSceneEnabled)
                            {
                                await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = "side_by_side", targetFps = 12, maxWidth = 960 }, token);
                                _ = StreamStereoScene(socket, token, jpegSettings);
                                SetStatus("Cena 3D estéreo ativa • duas perspectivas independentes");
                            }
                            else
                            {
                                await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = stereoLayout, source = _steamVrMirrorEnabled ? "steamvr_mirror_window" : "desktop", targetFps = 12, maxWidth = 960 }, token);
                                _ = StreamDesktop(socket, token, jpegSettings, _steamVrMirrorEnabled);
                            }
                            _ = StreamDesktopAudio(socket, token);
                        }
                    }
                    else if (type == "connection_ping" && paired)
                    {
                        var pingTimestamp = root.TryGetProperty("timestampMs", out var pingTimeValue) && pingTimeValue.TryGetInt64(out var parsedPingTime)
                            ? parsedPingTime : 0L;
                        await Send(socket, new { version = 1, type = "connection_pong", timestampMs = pingTimestamp }, token);
                    }
                    else if (type == "connection_pong" && paired)
                    {
                        // Reserved for host-initiated heartbeat in a future protocol revision.
                    }
                    else if (type == "clock_sync_request" && paired)
                    {
                        var hostReceiveMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                        var syncId = root.TryGetProperty("syncId", out var syncIdValue) && syncIdValue.TryGetInt64(out var parsedSyncId)
                            ? parsedSyncId : -1L;
                        var clientSendMs = root.TryGetProperty("clientSendMs", out var clientSendValue) && clientSendValue.TryGetInt64(out var parsedClientSend)
                            ? parsedClientSend : 0L;
                        var hostSendMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                        await Send(socket, new
                        {
                            version = 1,
                            type = "clock_sync_response",
                            syncId,
                            clientSendMs,
                            hostReceiveMs,
                            hostSendMs
                        }, token);
                    }
                    else if (type == "tracking_sample" && paired && TryReadQuaternion(root, out var x, out var y, out var z, out var w))
                    {
                        var mode = root.TryGetProperty("mode", out var m) ? m.GetString() : "unknown";
                        lock (_trackingGate) _latestOrientation = (x, y, z, w);
                        ForwardPoseToSteamVr(x, y, z, w);
                        SetTracking($"Tracking recebido • {mode} • quaternion ({x:F2}, {y:F2}, {z:F2}, {w:F2})");
                    }
                    else if (type == "stream_feedback" && paired)
                    {
                        var clientFps = root.TryGetProperty("clientFps", out var fpsValue) && fpsValue.TryGetDouble(out var parsedFps)
                            ? Math.Clamp(parsedFps, 0d, 60d) : 0d;
                        var requestedWidth = root.TryGetProperty("maxWidth", out var widthValue) && widthValue.TryGetInt32(out var parsedWidth)
                            ? Math.Clamp(parsedWidth, 320, 1280) : 640;
                        var rttMs = root.TryGetProperty("clientRttMs", out var rttValue) && rttValue.TryGetDouble(out var parsedRtt)
                            ? parsedRtt : -1d;
                        var jitterMs = root.TryGetProperty("clientJitterMs", out var jitterValue) && jitterValue.TryGetDouble(out var parsedJitter)
                            ? parsedJitter : -1d;
                        var receiveMbps = root.TryGetProperty("clientReceiveMbps", out var throughputValue) && throughputValue.TryGetDouble(out var parsedThroughput)
                            ? Math.Clamp(parsedThroughput, 0d, 1000d) : 0d;
                        var quality = clientFps < 8d || rttMs > 220d || jitterMs > 70d
                            ? StreamQuality.Low
                            : clientFps < 11d || rttMs > 120d || jitterMs > 35d
                                ? StreamQuality.Medium : StreamQuality.High;
                        jpegSettings.Update(requestedWidth, quality);
                        var link = rttMs >= 0d ? $" • RTT {rttMs:F0} ms • jitter {Math.Max(0d, jitterMs):F0} ms" : "";
                        SetTracking($"Vídeo adaptativo • {clientFps:F1} FPS • recebido {receiveMbps:F2} Mbps • {quality}{link}");
                    }
                }
            }
            catch (OperationCanceledException) { }
            catch (WebSocketException) { }
            catch (IOException) { }
            catch (JsonException) { SetStatus("Mensagem inválida recebida do celular"); }
            catch (Exception ex) { SetStatus($"Conexão encerrada: {ex.Message}"); }
            finally
            {
                if (!_shutdown.IsCancellationRequested)
                    SetStatus("Celular desconectado • aguardando nova conexão");
            }
        }
    }


    private async Task StreamSteamVrCompositor(WebSocket socket, CancellationToken token, AdaptiveStreamSettings settings)
    {
        try
        {
            using var capture = await SteamVrCompositorCapture.StartAsync(token);
            var metricsClock = Stopwatch.StartNew();
            var frames = 0;
            double lastCaptureMs = 0;
            double lastSendMs = 0;
            while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
            {
                var profile = settings.Snapshot();
                var captureClock = Stopwatch.StartNew();
                var jpeg = await capture.ReadJpegAsync(profile.MaxWidth, profile.JpegQuality, token);
                captureClock.Stop();
                lastCaptureMs = captureClock.Elapsed.TotalMilliseconds;
                if (jpeg.Length > 1500000) continue;

                var packet = new byte[16 + jpeg.Length];
                packet[0] = (byte)'S'; packet[1] = (byte)'V'; packet[2] = (byte)'F'; packet[3] = (byte)'1';
                packet[4] = 1;
                BinaryPrimitives.WriteUInt64LittleEndian(packet.AsSpan(8, 8), (ulong)DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                Buffer.BlockCopy(jpeg, 0, packet, 16, jpeg.Length);

                var sendClock = Stopwatch.StartNew();
                await SendBinary(socket, packet, token);
                sendClock.Stop();
                lastSendMs = sendClock.Elapsed.TotalMilliseconds;
                frames++;
                if (metricsClock.ElapsedMilliseconds >= 1000)
                {
                    var fps = frames / metricsClock.Elapsed.TotalSeconds;
                    SetTracking($"SteamVR SBS • {fps:F1} FPS • captura/conversão {lastCaptureMs:F0} ms • envio {lastSendMs:F0} ms");
                    frames = 0;
                    metricsClock.Restart();
                }
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        catch (Exception ex)
        {
            SetStatus($"Compositor indisponível • voltando para a tela do PC: {ex.Message}");
            if (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
            {
                await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = "mono", source = "desktop_fallback", targetFps = 12, maxWidth = 960 }, token);
                await StreamDesktop(socket, token, settings, false);
            }
        }
    }

    private async Task StreamStereoScene(WebSocket socket, CancellationToken token, AdaptiveStreamSettings settings)
    {
        // True stereo demo: render two independent eye cameras, then pack them side by side.
        while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
        {
            try
            {
                var profile = settings.Snapshot();
                (double X, double Y, double Z, double W) pose;
                lock (_trackingGate) pose = _latestOrientation;
                var width = Math.Min(960, profile.MaxWidth) & ~1;
                var height = Math.Max(360, (int)Math.Round(width * 9d / 16d)) & ~1;
                var jpeg = StereoSceneRenderer.RenderJpeg(width, height, pose.X, pose.Y, pose.Z, pose.W);
                if (jpeg.Length > 1500000)
                {
                    await Task.Delay(200, token);
                    continue;
                }
                var packet = new byte[16 + jpeg.Length];
                packet[0] = (byte)'S'; packet[1] = (byte)'V'; packet[2] = (byte)'F'; packet[3] = (byte)'1';
                packet[4] = 1;
                BinaryPrimitives.WriteUInt64LittleEndian(packet.AsSpan(8, 8),
                    (ulong)DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                Buffer.BlockCopy(jpeg, 0, packet, 16, jpeg.Length);
                await SendBinary(socket, packet, token);
                await Task.Delay(Math.Max(83, profile.FrameIntervalMs), token);
            }
            catch (OperationCanceledException) { return; }
            catch (WebSocketException) { return; }
            catch (IOException) { return; }
            catch (Exception) { await Task.Delay(300, token); }
        }
    }

    private static async Task StreamDesktop(WebSocket socket, CancellationToken token, AdaptiveStreamSettings settings, bool steamVrMirror)
    {
        // Alpha preview: JPEG binary frames, low resolution and frame rate.
        while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
        {
            try
            {
                var profile = settings.Snapshot();
                var jpeg = steamVrMirror ? SteamVrMirrorCapture.CaptureJpeg(profile.MaxWidth, profile.JpegQuality) : CaptureDesktopJpeg(profile.MaxWidth, profile.JpegQuality);
                if (jpeg.Length > 1500000)
                {
                    await Task.Delay(250, token);
                    continue;
                }
                // SVF1: magic[4], codec[1], flags[1], reserved[2], timestampMs[8], payload.
                var packet = new byte[16 + jpeg.Length];
                packet[0] = (byte)'S'; packet[1] = (byte)'V'; packet[2] = (byte)'F'; packet[3] = (byte)'1';
                packet[4] = 1; // JPEG; codec 2 is reserved for H.264.
                BinaryPrimitives.WriteUInt64LittleEndian(packet.AsSpan(8, 8), (ulong)DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                Buffer.BlockCopy(jpeg, 0, packet, 16, jpeg.Length);
                await SendBinary(socket, packet, token);
                await Task.Delay(profile.FrameIntervalMs, token);
            }
            catch (OperationCanceledException) { return; }
            catch (WebSocketException) { return; }
            catch (IOException) { return; }
            catch (Exception) { await Task.Delay(500, token); }
        }
    }

    private static FfmpegH264Encoder? CreateH264Encoder(WebSocket socket, CancellationToken token, int width, int height, int bitrateKbps)
    {
        Func<byte[], Task> sender = async accessUnit =>
        {
            if (accessUnit.Length > 1500000 || socket.State != WebSocketState.Open || token.IsCancellationRequested) return;
            var packet = new byte[16 + accessUnit.Length];
            packet[0] = (byte)'S'; packet[1] = (byte)'V'; packet[2] = (byte)'F'; packet[3] = (byte)'1';
            packet[4] = 2;
            BinaryPrimitives.WriteUInt64LittleEndian(packet.AsSpan(8, 8), (ulong)DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
            Buffer.BlockCopy(accessUnit, 0, packet, 16, accessUnit.Length);
            await SendBinary(socket, packet, token);
        };
        return FfmpegH264Encoder.TryStart(width, height, hardware: true, bitrateKbps: bitrateKbps, onAccessUnit: sender)
            ?? FfmpegH264Encoder.TryStart(width, height, hardware: false, bitrateKbps: bitrateKbps, onAccessUnit: sender);
    }

    private async Task StreamDesktopH264(WebSocket socket, CancellationToken token, FfmpegH264Encoder initialEncoder, AdaptiveStreamSettings settings, int sourceWidth, int sourceHeight, (int Width, int Height, int BitrateKbps, int FrameIntervalMs, StreamQuality Quality) initialProfile)
    {
        FfmpegH264Encoder? encoder = initialEncoder;
        var active = initialProfile;
        try
        {
            while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
            {
                var requested = settings.SnapshotH264(sourceWidth, sourceHeight);
                if (requested.Width != active.Width || requested.Height != active.Height ||
                    requested.BitrateKbps != active.BitrateKbps || requested.Quality != active.Quality)
                {
                    if (encoder is not null) await encoder.DisposeAsync();
                    encoder = CreateH264Encoder(socket, token, requested.Width, requested.Height, requested.BitrateKbps);
                    if (encoder is null)
                    {
                        SetStatus("H.264 não conseguiu aplicar o novo perfil • usando JPEG como segurança");
                        await Send(socket, new { version = 1, type = "stream_info", framing = "SVF1", codec = "jpeg", layout = "mono", source = "desktop_fallback", targetFps = 12, maxWidth = 960 }, token);
                        await StreamDesktop(socket, token, settings, false);
                        return;
                    }
                    active = requested;
                    await Send(socket, new
                    {
                        version = 1, type = "stream_info", framing = "SVF1", codec = "h264",
                        width = active.Width, height = active.Height, bitrateKbps = active.BitrateKbps,
                        targetFps = 1000 / active.FrameIntervalMs
                    }, token);
                    SetTracking($"H.264 adaptativo • {active.Width}×{active.Height} • {active.BitrateKbps} kbps");
                }

                var frame = CaptureDesktopBgr24(active.Width, active.Height);
                await encoder!.WriteFrameAsync(frame, token);
                await Task.Delay(active.FrameIntervalMs, token);
            }
        }
        catch (OperationCanceledException) { }
        catch (WebSocketException) { }
        catch (IOException) { }
        catch (Exception ex) { SetStatus($"Falha no streaming H.264: {ex.Message}"); }
        finally
        {
            if (encoder is not null) await encoder.DisposeAsync();
        }
    }

    private static byte[] CaptureDesktopBgr24(int width, int height)
    {
        var bounds = Screen.PrimaryScreen?.Bounds ?? throw new InvalidOperationException("Nenhuma tela disponível");
        using var source = new Bitmap(bounds.Width, bounds.Height);
        using (var graphics = Graphics.FromImage(source))
            graphics.CopyFromScreen(bounds.Left, bounds.Top, 0, 0, bounds.Size);

        using var scaled = new Bitmap(width, height, PixelFormat.Format24bppRgb);
        using (var graphics = Graphics.FromImage(scaled))
        {
            graphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
            graphics.DrawImage(source, 0, 0, width, height);
        }

        var rect = new Rectangle(0, 0, width, height);
        var locked = scaled.LockBits(rect, ImageLockMode.ReadOnly, PixelFormat.Format24bppRgb);
        try
        {
            var rowBytes = width * 3;
            var output = new byte[rowBytes * height];
            var row = new byte[rowBytes];
            for (var y = 0; y < height; y++)
            {
                Marshal.Copy(IntPtr.Add(locked.Scan0, y * locked.Stride), row, 0, rowBytes);
                Buffer.BlockCopy(row, 0, output, y * rowBytes, rowBytes);
            }
            return output;
        }
        finally { scaled.UnlockBits(locked); }
    }

    private static byte[] CaptureDesktopJpeg(int maxWidth, long quality)
    {
        var bounds = Screen.PrimaryScreen?.Bounds ?? throw new InvalidOperationException("Nenhuma tela disponível");
        var width = Math.Min(maxWidth, bounds.Width);
        var height = Math.Max(1, (int)Math.Round(bounds.Height * (width / (double)bounds.Width)));
        using var source = new Bitmap(bounds.Width, bounds.Height);
        using (var graphics = Graphics.FromImage(source))
            graphics.CopyFromScreen(bounds.Left, bounds.Top, 0, 0, bounds.Size);

        using var scaled = new Bitmap(width, height);
        using (var graphics = Graphics.FromImage(scaled))
        {
            graphics.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBilinear;
            graphics.DrawImage(source, 0, 0, width, height);
        }

        using var output = new MemoryStream();
        var encoder = ImageCodecInfo.GetImageEncoders().First(codec => codec.MimeType == "image/jpeg");
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, quality);
        scaled.Save(output, encoder, parameters);
        return output.ToArray();
    }

    private static async Task<string> ReadHttpHeaders(NetworkStream stream, CancellationToken token)
    {
        const int maxBytes = 16384;
        var bytes = new List<byte>(1024);
        var one = new byte[1];
        while (bytes.Count < maxBytes)
        {
            var read = await stream.ReadAsync(one, token);
            if (read == 0) throw new IOException("Conexão encerrada durante handshake");
            bytes.Add(one[0]);
            var n = bytes.Count;
            if (n >= 4 && bytes[n - 4] == 13 && bytes[n - 3] == 10 && bytes[n - 2] == 13 && bytes[n - 1] == 10)
                return Encoding.ASCII.GetString(bytes.ToArray());
        }
        throw new IOException("Cabeçalhos HTTP excederam o limite permitido");
    }

    private static bool TryGetHeader(string headers, string prefix, out string value)
    {
        foreach (var line in headers.Split("\r\n", StringSplitOptions.RemoveEmptyEntries))
        {
            if (line.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            {
                value = line[prefix.Length..].Trim();
                return true;
            }
        }
        value = "";
        return false;
    }

    private void ForwardPoseToSteamVr(double x, double y, double z, double w)
    {
        try
        {
            Span<byte> packet = stackalloc byte[16];
            BinaryPrimitives.WriteInt32LittleEndian(packet[0..4], BitConverter.SingleToInt32Bits((float)x));
            BinaryPrimitives.WriteInt32LittleEndian(packet[4..8], BitConverter.SingleToInt32Bits((float)y));
            BinaryPrimitives.WriteInt32LittleEndian(packet[8..12], BitConverter.SingleToInt32Bits((float)z));
            BinaryPrimitives.WriteInt32LittleEndian(packet[12..16], BitConverter.SingleToInt32Bits((float)w));
            _poseBridge.Send(packet, _poseBridgeEndpoint);
        }
        catch (ObjectDisposedException) { }
        catch (SocketException) { }
    }

    private static bool TryReadQuaternion(JsonElement root, out double x, out double y, out double z, out double w)
    {
        x = y = z = w = 0;
        if (!root.TryGetProperty("orientation", out var q) || q.ValueKind != JsonValueKind.Object ||
            !ReadNumber(q, "x", out x) || !ReadNumber(q, "y", out y) ||
            !ReadNumber(q, "z", out z) || !ReadNumber(q, "w", out w))
            return false;
        var norm = Math.Sqrt(x*x + y*y + z*z + w*w);
        return double.IsFinite(norm) && norm is > 0.98 and < 1.02;
    }

    private static bool ReadNumber(JsonElement obj, string name, out double value)
    {
        value = 0;
        return obj.TryGetProperty(name, out var item) && item.ValueKind == JsonValueKind.Number &&
            item.TryGetDouble(out value) && double.IsFinite(value);
    }

    private async Task StreamDesktopAudio(WebSocket socket, CancellationToken token)
    {
        try
        {
            using var capture = new DesktopAudioCapture(packet => SendBinary(socket, packet, token), _audioDeviceId);
            SetTracking("Áudio do PC ativo • WASAPI loopback • PCM 16-bit");
            while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
                await Task.Delay(100, token);
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        catch (Exception ex) { SetStatus($"Áudio do PC indisponível: {ex.Message}"); }
    }

    private static async Task SendBinary(WebSocket socket, byte[] packet, CancellationToken token)
    {
        await SocketSendGate.WaitAsync(token);
        try { await socket.SendAsync(new ArraySegment<byte>(packet), WebSocketMessageType.Binary, true, token); }
        finally { SocketSendGate.Release(); }
    }

    private static async Task Send(WebSocket socket, object message, CancellationToken token)
    {
        var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(message));
        await SocketSendGate.WaitAsync(token);
        try { await socket.SendAsync(new ArraySegment<byte>(bytes), WebSocketMessageType.Text, true, token); }
        finally { SocketSendGate.Release(); }
    }

    private void SetStatus(string value)
    {
        if (IsDisposed || !IsHandleCreated) return;
        if (InvokeRequired) { BeginInvoke(new Action(() => SetStatus(value))); return; }
        _status.Text = value;
    }

    private void SetTracking(string value)
    {
        if (IsDisposed || !IsHandleCreated) return;
        if (InvokeRequired) { BeginInvoke(new Action(() => SetTracking(value))); return; }
        _tracking.Text = value;
    }

    private async Task RunDiscoveryListener(CancellationToken token)
    {
        try
        {
            using var udp = new UdpClient(new IPEndPoint(IPAddress.Any, DiscoveryPort));
            while (!token.IsCancellationRequested)
            {
                var request = await udp.ReceiveAsync(token);
                if (!Encoding.UTF8.GetString(request.Buffer).Equals(DiscoveryRequest, StringComparison.Ordinal))
                    continue;

                var hostIp = FindHostAddressForClient(request.RemoteEndPoint.Address);
                if (hostIp is null) continue;
                var response = JsonSerializer.SerializeToUtf8Bytes(new
                {
                    version = 1,
                    type = "discovery_response",
                    hostIp,
                    port = Port,
                    hostName = Environment.MachineName
                });
                await udp.SendAsync(response, request.RemoteEndPoint, token);
            }
        }
        catch (OperationCanceledException) { }
        catch (ObjectDisposedException) when (token.IsCancellationRequested) { }
        catch (SocketException ex) when (!token.IsCancellationRequested)
        {
            SetStatus($"Descoberta UDP indisponível: {ex.Message} • conexão manual continua ativa");
        }
    }

    private static string? FindHostAddressForClient(IPAddress remoteAddress)
    {
        try
        {
            var remote = remoteAddress.GetAddressBytes();
            foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up &&
                    n.NetworkInterfaceType != NetworkInterfaceType.Loopback))
            {
                foreach (var address in adapter.GetIPProperties().UnicastAddresses)
                {
                    if (address.Address.AddressFamily != AddressFamily.InterNetwork || address.IPv4Mask is null)
                        continue;
                    var local = address.Address.GetAddressBytes();
                    var mask = address.IPv4Mask.GetAddressBytes();
                    var sameSubnet = true;
                    for (var i = 0; i < 4; i++)
                        if ((local[i] & mask[i]) != (remote[i] & mask[i])) { sameSubnet = false; break; }
                    if (sameSubnet) return address.Address.ToString();
                }
            }
            return null;
        }
        catch { return null; }
    }

    private static string GetConnectionAddresses()
    {
        try
        {
            var adapters = NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up &&
                    n.NetworkInterfaceType != NetworkInterfaceType.Loopback &&
                    n.NetworkInterfaceType != NetworkInterfaceType.Tunnel)
                .Select(n => new
                {
                    Name = n.Name,
                    Description = n.Description,
                    Addresses = n.GetIPProperties().UnicastAddresses
                        .Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork &&
                            !a.Address.ToString().StartsWith("169.254.", StringComparison.Ordinal))
                        .Select(a => a.Address.ToString()).ToArray()
                })
                .Where(n => n.Addresses.Length > 0)
                .ToArray();

            var usb = adapters.Where(n =>
                (n.Name + " " + n.Description).Contains("rndis", StringComparison.OrdinalIgnoreCase) ||
                (n.Name + " " + n.Description).Contains("remote ndis", StringComparison.OrdinalIgnoreCase) ||
                (n.Name + " " + n.Description).Contains("usb", StringComparison.OrdinalIgnoreCase))
                .SelectMany(n => n.Addresses).Distinct().ToArray();
            var wifi = adapters.Where(n =>
                n.Description.Contains("wi-fi", StringComparison.OrdinalIgnoreCase) ||
                n.Description.Contains("wireless", StringComparison.OrdinalIgnoreCase) ||
                n.Name.Contains("wi-fi", StringComparison.OrdinalIgnoreCase) ||
                n.Name.Contains("wlan", StringComparison.OrdinalIgnoreCase))
                .SelectMany(n => n.Addresses).Distinct().ToArray();
            var other = adapters.SelectMany(n => n.Addresses)
                .Except(usb).Except(wifi).Distinct().ToArray();

            static string Format(string label, string[] values) =>
                values.Length == 0 ? $"{label}: não detectado" :
                $"{label}: {string.Join(" / ", values.Select(ip => $"{ip}:8765"))}";

            return $"{Format("WI-FI", wifi)}\r\n{Format("USB/RNDIS", usb)}" +
                (other.Length > 0 ? $"\r\nOUTRAS REDES: {string.Join(" / ", other)}" : "");
        }
        catch { return "IPs de rede indisponíveis • porta 8765"; }
    }
}
