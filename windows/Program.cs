using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

internal static class Program
{
    [STAThread]
    static void Main()
    {
        ApplicationConfiguration.Initialize();
        Application.Run(new MainForm());
    }
}

sealed class MainForm : Form
{
    readonly ListBox peers = new() { Dock = DockStyle.Fill };
    readonly Button send = new() { Text = "Send file", Dock = DockStyle.Bottom, Height = 42 };
    readonly Label status = new() { Text = "Searching on this Wi-Fi…", Dock = DockStyle.Top, Height = 28 };
    readonly ProgressBar transferProgress = new() { Dock = DockStyle.Bottom, Height = 22, Minimum = 0, Maximum = 100 };
    readonly Label progressText = new() { Text = "No transfer in progress", Dock = DockStyle.Bottom, Height = 25, TextAlign = ContentAlignment.MiddleLeft };
    readonly Button openLocation = new() { Text = "Open received files", Dock = DockStyle.Bottom, Height = 36, Visible = true, Enabled = true };
    readonly string id = Guid.NewGuid().ToString("N");
    readonly UdpClient discovery = new(47777);
    readonly TcpListener server = new(IPAddress.Any, 47778);
    readonly Dictionary<string, Peer> found = new();
    readonly string receivedFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "MyShare");

    public MainForm()
    {
        Directory.CreateDirectory(receivedFolder);
        Text = "My Share"; Width = 440; Height = 560;
        Controls.Add(peers); Controls.Add(send); Controls.Add(openLocation);
        Controls.Add(progressText); Controls.Add(transferProgress); Controls.Add(status);
        send.Click += async (_, _) => await SendFile();
        openLocation.Click += (_, _) => OpenSavedLocation();
        FormClosing += (_, _) => { try { server.Stop(); discovery.Close(); } catch { } };
        Shown += async (_, _) => await StartNetwork();
    }

    void UpdateProgress(long transferred, long total, string operation)
    {
        if (IsDisposed) return;
        var percent = total > 0 ? (int)Math.Clamp(transferred * 100L / total, 0, 100) : 0;
        if (InvokeRequired) { try { BeginInvoke(() => UpdateProgress(transferred, total, operation)); } catch { } return; }
        transferProgress.Style = ProgressBarStyle.Continuous;
        transferProgress.Value = percent;
        progressText.Text = total > 0
            ? $"{operation}: {percent}%  ({FormatBytes(transferred)} / {FormatBytes(total)})"
            : operation;
    }

    static string FormatBytes(long value)
    {
        if (value < 1024) return $"{value} B";
        string[] units = ["KB", "MB", "GB"];
        double n = value / 1024d; int i = 0;
        while (n >= 1024 && i < units.Length - 1) { n /= 1024; i++; }
        return $"{n:0.0} {units[i]}";
    }

    void OpenSavedLocation()
    {
        try
        {
            Directory.CreateDirectory(receivedFolder);
            Process.Start(new ProcessStartInfo("explorer.exe") { Arguments = "\"" + receivedFolder + "\"", UseShellExecute = true });
        }
        catch (Exception ex) { MessageBox.Show(this, ex.Message, "Could not open received files"); }
    }

    string GetAvailableReceivePath(string fileName)
    {
        Directory.CreateDirectory(receivedFolder);
        var safeName = Path.GetFileName(fileName);
        if (string.IsNullOrWhiteSpace(safeName)) safeName = "received.bin";
        var candidate = Path.Combine(receivedFolder, safeName);
        if (!File.Exists(candidate)) return candidate;
        var name = Path.GetFileNameWithoutExtension(safeName);
        var extension = Path.GetExtension(safeName);
        for (var index = 2; ; index++)
        {
            candidate = Path.Combine(receivedFolder, name + " (" + index + ")" + extension);
            if (!File.Exists(candidate)) return candidate;
        }
    }
    async Task StartNetwork()
    {
        try {
            server.Start();
            _ = Task.Run(AcceptLoop);
            discovery.JoinMulticastGroup(IPAddress.Parse("239.255.77.77"));
            _ = Task.Run(DiscoveryLoop);
            _ = Task.Run(AnnounceLoop);
            status.Text = "Searching on your local Wi-Fi";
        } catch (Exception ex) { status.Text = ex.Message; }
    }

    async Task AnnounceLoop()
    {
        using var udp = new UdpClient();
        var data = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { version=1, id, name=Environment.MachineName, port=47778 }));
        while (!IsDisposed) { try { await udp.SendAsync(data, data.Length, new IPEndPoint(IPAddress.Parse("239.255.77.77"),47777)); await Task.Delay(2000); } catch { break; } }
    }

    async Task DiscoveryLoop()
    {
        while (!IsDisposed) {
            try {
                var packet = await discovery.ReceiveAsync();
                using var doc = JsonDocument.Parse(packet.Buffer);
                var root = doc.RootElement; var peerId=root.GetProperty("id").GetString()!;
                if (peerId == id) continue;
                var peer = new Peer(peerId, root.GetProperty("name").GetString()!, packet.RemoteEndPoint.Address, root.GetProperty("port").GetInt32());
                BeginInvoke(() => { found[peerId]=peer; peers.Items.Clear(); foreach(var p in found.Values) peers.Items.Add(p); });
            } catch { break; }
        }
    }

    async Task AcceptLoop()
    {
        while (!IsDisposed) {
            TcpClient client;
            try { client=await server.AcceptTcpClientAsync(); } catch { break; }
            _ = Task.Run(() => HandleIncoming(client));
        }
    }

    async Task HandleIncoming(TcpClient client)
    {
        string? receivePath = null;
        using(client) {
            try {
                var stream=client.GetStream(); var line=await ReadLine(stream); using var request=JsonDocument.Parse(line);
                if(request.RootElement.GetProperty("type").GetString()!="PAIR") return;
                var remote=request.RootElement.GetProperty("name").GetString() ?? "Unknown device";
                var accepted=false;
                var done=new TaskCompletionSource<bool>();
                BeginInvoke(() => { accepted=MessageBox.Show(this,$"Allow {remote} to connect and send a file?", "My Share",MessageBoxButtons.YesNo,MessageBoxIcon.Question)==DialogResult.Yes; done.SetResult(accepted); });
                if(!await done.Task) { await WriteLine(stream,"{\"ok\":false}"); return; }
                await WriteLine(stream,"{\"ok\":true}");
                using var meta=JsonDocument.Parse(await ReadLine(stream));
                var name=Path.GetFileName(meta.RootElement.GetProperty("name").GetString() ?? "received.bin");
                var size=meta.RootElement.GetProperty("size").GetInt64();
                if(size<0 || size>2L*1024*1024*1024) throw new InvalidDataException("File exceeds 2 GB limit.");
                var digest=meta.RootElement.GetProperty("sha256").GetString()!;
                var chosenPath = GetAvailableReceivePath(name);
                receivePath = chosenPath;
                await WriteLine(stream,"{\"ok\":true}");
                using var output=new FileStream(chosenPath,FileMode.CreateNew,FileAccess.Write,FileShare.None);
                using var hash=System.Security.Cryptography.SHA256.Create();
                var buffer=new byte[128*1024]; long remaining=size; long received=0;
                while(remaining>0) {
                    var n=await stream.ReadAsync(buffer.AsMemory(0,(int)Math.Min(buffer.Length,remaining)));
                    if(n==0) throw new EndOfStreamException();
                    await output.WriteAsync(buffer.AsMemory(0,n));
                    hash.TransformBlock(buffer,0,n,null,0);
                    remaining-=n; received+=n; UpdateProgress(received,size,"Receiving");
                }
                hash.TransformFinalBlock([],0,0);
                if(!Convert.ToHexString(hash.Hash!).Equals(digest,StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("SHA-256 mismatch.");
                BeginInvoke(() => {
                    transferProgress.Value=100;
                    progressText.Text=$"Received and verified: 100% ({FormatBytes(size)} / {FormatBytes(size)})";
                    openLocation.Visible=true; openLocation.Enabled=true;
                    MessageBox.Show(this,$"File received successfully and saved in {receivedFolder}.","My Share");
                });
            } catch(Exception ex) { if(receivePath is not null) try { File.Delete(receivePath); } catch { } try { BeginInvoke(()=>MessageBox.Show(this,ex.Message,"Transfer failed")); } catch{} }
        }
    }

    async Task SendFile()
    {
        if(peers.SelectedItem is not Peer peer) { MessageBox.Show("Select a device first."); return; }
        using var dialog=new OpenFileDialog(); if(dialog.ShowDialog()!=DialogResult.OK)return;
        var info=new FileInfo(dialog.FileName); if(info.Length>2L*1024*1024*1024){MessageBox.Show("Maximum file size is 2 GB.");return;}
        send.Enabled=false;
        try {
            using var sha=System.Security.Cryptography.SHA256.Create(); using var input=File.OpenRead(dialog.FileName);
            var digest=Convert.ToHexString(await sha.ComputeHashAsync(input)); input.Position=0;
            using var client=new TcpClient(); await client.ConnectAsync(peer.Address,peer.Port); var stream=client.GetStream();
            await WriteLine(stream,JsonSerializer.Serialize(new {type="PAIR",name=Environment.MachineName}));
            var reply=JsonDocument.Parse(await ReadLine(stream)).RootElement;
            if(!reply.GetProperty("ok").GetBoolean())return;
            await WriteLine(stream,JsonSerializer.Serialize(new {name=info.Name,size=info.Length,sha256=digest}));
            reply=JsonDocument.Parse(await ReadLine(stream)).RootElement;
            if(!reply.GetProperty("ok").GetBoolean())return;
            var buffer=new byte[128*1024]; long sent=0; int n;
            while((n=await input.ReadAsync(buffer))>0) {
                await stream.WriteAsync(buffer.AsMemory(0,n));
                sent+=n; UpdateProgress(sent,info.Length,"Sending");
            }
            await stream.FlushAsync();
            transferProgress.Value=100;
            progressText.Text=$"Sent: 100% ({FormatBytes(info.Length)} / {FormatBytes(info.Length)})";
            MessageBox.Show("File sent.","My Share");
        } catch(Exception ex){MessageBox.Show(ex.Message,"Transfer failed");}
        finally{send.Enabled=true;}
    }

    static async Task<string> ReadLine(NetworkStream s)
    {
        using var ms=new MemoryStream(); var b=new byte[1];
        while(ms.Length<8192){var n=await s.ReadAsync(b);if(n==0)throw new EndOfStreamException();if(b[0]==10)break;if(b[0]!=13)ms.WriteByte(b[0]);}
        return Encoding.UTF8.GetString(ms.ToArray());
    }
    static Task WriteLine(NetworkStream s,string value){var b=Encoding.UTF8.GetBytes(value+"\n");return s.WriteAsync(b).AsTask();}
    record Peer(string Id,string Name,IPAddress Address,int Port){public override string ToString()=>Name+" ("+Address+")";}
}