using System.Net;
using System.Net.Sockets;

namespace StormVR.Desktop;

public sealed class MainForm : Form
{
    public MainForm()
    {
        Text = "StormVR Desktop";
        Width = 760;
        Height = 480;
        MinimumSize = new Size(620, 400);
        BackColor = Color.FromArgb(8, 11, 22);
        ForeColor = Color.White;
        StartPosition = FormStartPosition.CenterScreen;

        var title = new Label {
            Text = "STORMVR", AutoSize = true, Font = new Font("Segoe UI", 25, FontStyle.Bold),
            ForeColor = Color.White, Location = new Point(28, 24)
        };
        var subtitle = new Label {
            Text = "DESKTOP COMPANION", AutoSize = true, Font = new Font("Segoe UI", 9, FontStyle.Bold),
            ForeColor = Color.FromArgb(139, 124, 255), Location = new Point(32, 70)
        };
        var status = new Label {
            Text = "Aguardando conexão do dispositivo Android", AutoSize = true,
            Font = new Font("Segoe UI", 12), ForeColor = Color.White, Location = new Point(32, 140)
        };
        var address = new Label {
            Text = $"IP local: {GetLocalAddress()}", AutoSize = true,
            ForeColor = Color.LightGray, Location = new Point(32, 185)
        };
        var note = new Label {
            Text = "Host inicial. Captura de tela, codificação e streaming serão adicionados nos próximos marcos.",
            AutoSize = false, Width = 660, Height = 50, Location = new Point(32, 245),
            ForeColor = Color.Gray
        };
        Controls.AddRange([title, subtitle, status, address, note]);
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
