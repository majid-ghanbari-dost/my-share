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
    readonly string id = Guid.NewGuid().ToString("N");
    readonly UdpClient discovery = new(47777);
    readonly TcpListener server = new(IPAddress.Any, 47778);
    readonly Dictionary<string, Peer> found = new();
    public MainForm()
    {
        Text = "My Share"; Width = 420; Height = 520;
        Controls.Add(peers); Controls.Add(send); Controls.Add(status);
        send.Click += async (_, _) => await SendFile();
        FormClosing += (_, _) => { try { server.Stop(); discovery.Close(); } catch { } };
        Shown += async (_, _) => await StartNetwork();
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
        using(client) {
            try {
                var stream=client.GetStream(); var line=await ReadLine(stream); var req=JsonDocument.Parse(line).RootElement;
                if(req.GetProperty("type").GetString()!="PAIR") return;
                var remote=req.GetProperty("name").GetString() ?? "Unknown device";
                var accepted=false;
                var done=new TaskCompletionSource<bool>();
                BeginInvoke(() => { accepted=MessageBox.Show(this,$"Allow {remote} to connect and send a file?", "My Share",MessageBoxButtons.YesNo,MessageBoxIcon.Question)==DialogResult.Yes; done.SetResult(accepted); });
                if(!await done.Task) { await WriteLine(stream,"{\"ok\":false}"); return; }
                await WriteLine(stream,"{\"ok\":true}");
                var meta=JsonDocument.Parse(await ReadLine(stream)).RootElement;
                var name=Path.GetFileName(meta.GetProperty("name").GetString() ?? "received.bin");
                var size=meta.GetProperty("size").GetInt64();
                if(size<0 || size>2L*1024*1024*1024) throw new InvalidDataException("File exceeds 2 GB limit.");
                var digest=meta.GetProperty("sha256").GetString()!;
                using var dialog=new SaveFileDialog { FileName=name, Title="Save received file" };
                var choice=DialogResult.None; BeginInvoke(() => { choice=dialog.ShowDialog(this); });
                while(choice==DialogResult.None) await Task.Delay(50);
                if(choice!=DialogResult.OK) { await WriteLine(stream,"{\"ok\":false}"); return; }
                await WriteLine(stream,"{\"ok\":true}");
                using var output=new FileStream(dialog.FileName,FileMode.Create,FileAccess.Write,FileShare.None);
                using var hash=System.Security.Cryptography.SHA256.Create();
                var buffer=new byte[128*1024]; long remaining=size;
                while(remaining>0) { var n=await stream.ReadAsync(buffer.AsMemory(0,(int)Math.Min(buffer.Length,remaining))); if(n==0) throw new EndOfStreamException(); await output.WriteAsync(buffer.AsMemory(0,n)); hash.TransformBlock(buffer,0,n,null,0); remaining-=n; }
                hash.TransformFinalBlock([],0,0);
                if(!Convert.ToHexString(hash.Hash!).Equals(digest,StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("SHA-256 mismatch.");
                BeginInvoke(()=>MessageBox.Show(this,"File received successfully.","My Share"));
            } catch(Exception ex) { try { BeginInvoke(()=>MessageBox.Show(this,ex.Message,"Transfer failed")); } catch{} }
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
            await input.CopyToAsync(stream); MessageBox.Show("File sent.","My Share");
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