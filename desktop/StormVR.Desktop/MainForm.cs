using System.Net;
using System.Net.WebSockets;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace StormVR.Desktop;

public sealed class MainForm : Form
{
    private readonly Label _status;
    private readonly Label _address;
    private readonly Label _pairCode;
    private readonly Label _tracking;
    private readonly HttpListener _listener = new();
    private readonly CancellationTokenSource _shutdown = new();
    private readonly string _code = Random.Shared.Next(100000, 999999).ToString();
    private bool _paired;

    public MainForm()
    {
        Text = "StormVR Desktop";
        Width = 760; Height = 500; MinimumSize = new Size(620, 440);
        BackColor = Color.FromArgb(8, 11, 22); ForeColor = Color.White;
        StartPosition = FormStartPosition.CenterScreen;

        var title = new Label { Text = "STORMVR", AutoSize = true, Font = new Font("Segoe UI", 25, FontStyle.Bold), ForeColor = Color.White, Location = new Point(28, 24) };
        var subtitle = new Label { Text = "DESKTOP COMPANION • WI-FI HOST", AutoSize = true, Font = new Font("Segoe UI", 9, FontStyle.Bold), ForeColor = Color.FromArgb(139, 124, 255), Location = new Point(32, 70) };
        _status = new Label { Text = "Iniciando servidor local...", AutoSize = true, Font = new Font("Segoe UI", 12), ForeColor = Color.White, Location = new Point(32, 130) };
        _address = new Label { Text = $"IP local: {GetLocalAddress()}:8765", AutoSize = true, ForeColor = Color.LightGray, Location = new Point(32, 175) };
        _pairCode = new Label { Text = $"CÓDIGO DE PAREAMENTO: {_code}", AutoSize = true, Font = new Font("Segoe UI", 16, FontStyle.Bold), ForeColor = Color.FromArgb(139, 124, 255), Location = new Point(32, 220) };
        _tracking = new Label { Text = "Aguardando dados de movimento...", AutoSize = true, ForeColor = Color.LightGray, Location = new Point(32, 275) };
        var note = new Label { Text = "Abra o StormVR no celular, informe o IP acima e este código. Autorize o acesso na rede privada do Windows, se solicitado.", AutoSize = false, Width = 660, Height = 65, Location = new Point(32, 330), ForeColor = Color.Gray };
        Controls.AddRange([title, subtitle, _status, _address, _pairCode, _tracking, note]);
        Shown += (_, _) => StartHost();
        FormClosing += (_, _) => { _shutdown.Cancel(); _listener.Close(); };
    }

    private async void StartHost()
    {
        try
        {
            _listener.Prefixes.Add("http://+:8765/stormvr/");
            _listener.Start();
            SetStatus("Servidor ativo • aguardando celular");
            while (!_shutdown.IsCancellationRequested)
            {
                var context = await _listener.GetContextAsync();
                _ = HandleClient(context, _shutdown.Token);
            }
        }
        catch (HttpListenerException) when (_shutdown.IsCancellationRequested) { }
        catch (Exception ex) { SetStatus($"Não foi possível iniciar: {ex.Message}"); }
    }

    private async Task HandleClient(HttpListenerContext context, CancellationToken token)
    {
        if (!context.Request.IsWebSocketRequest)
        {
            context.Response.StatusCode = 400; context.Response.Close(); return;
        }
        WebSocket socket;
        try { socket = (await context.AcceptWebSocketAsync(null)).WebSocket; }
        catch { context.Response.Abort(); return; }
        using (socket)
        {
            await Send(socket, new { version = 1, type = "host_announcement" }, token);
            var buffer = new byte[8192];
            while (socket.State == WebSocketState.Open && !token.IsCancellationRequested)
            {
                WebSocketReceiveResult result;
                using var ms = new MemoryStream();
                do
                {
                    result = await socket.ReceiveAsync(new ArraySegment<byte>(buffer), token);
                    if (result.MessageType == WebSocketMessageType.Close) return;
                    if (result.MessageType != WebSocketMessageType.Text || ms.Length + result.Count > 16384) return;
                    ms.Write(buffer, 0, result.Count);
                } while (!result.EndOfMessage);
                using var doc = JsonDocument.Parse(ms.ToArray());
                var root = doc.RootElement;
                var type = root.TryGetProperty("type", out var t) ? t.GetString() : "";
                if (type == "pair_request")
                {
                    var supplied = root.TryGetProperty("code", out var c) ? c.GetString() : "";
                    _paired = supplied == _code;
                    await Send(socket, new { version = 1, type = _paired ? "pair_approved" : "pair_rejected" }, token);
                    SetStatus(_paired ? "Celular pareado com sucesso" : "Tentativa de pareamento recusada");
                }
                else if (type == "tracking_sample" && _paired)
                {
                    var mode = root.TryGetProperty("mode", out var m) ? m.GetString() : "unknown";
                    if (root.TryGetProperty("orientation", out var q))
                    {
                        var x = q.GetProperty("x").GetDouble(); var y = q.GetProperty("y").GetDouble();
                        var z = q.GetProperty("z").GetDouble(); var w = q.GetProperty("w").GetDouble();
                        var norm = Math.Sqrt(x*x + y*y + z*z + w*w);
                        if (double.IsFinite(norm) && norm > 0.98 && norm < 1.02)
                            SetTracking($"Tracking recebido • {mode} • quaternion ({x:F2}, {y:F2}, {z:F2}, {w:F2})");
                    }
                }
            }
        }
    }

    private static Task Send(WebSocket socket, object message, CancellationToken token)
    {
        var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(message));
        return socket.SendAsync(new ArraySegment<byte>(bytes), WebSocketMessageType.Text, true, token);
    }

    private void SetStatus(string value)
    {
        if (IsDisposed) return;
        if (InvokeRequired) { BeginInvoke(new Action(() => _status.Text = value)); return; }
        _status.Text = value;
    }
    private void SetTracking(string value)
    {
        if (IsDisposed) return;
        if (InvokeRequired) { BeginInvoke(new Action(() => _tracking.Text = value)); return; }
        _tracking.Text = value;
    }
    private static string GetLocalAddress()
    {
        try {
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            socket.Connect("192.0.2.1", 9);
            return ((IPEndPoint)socket.LocalEndPoint!).Address.ToString();
        } catch { return "indisponível"; }
    }
}
