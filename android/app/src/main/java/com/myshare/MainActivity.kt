package com.myshare

import android.app.Activity
import android.os.Bundle
import android.content.Context
import android.net.wifi.WifiManager
import android.widget.*
import android.app.AlertDialog
import java.net.*
import java.io.*
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity() {
 private val peers = mutableListOf<Peer>()
 private lateinit var list: ListView
 private lateinit var status: TextView
 private lateinit var adapter: ArrayAdapter<String>
 private val id = java.util.UUID.randomUUID().toString()
 private var multicast: WifiManager.MulticastLock? = null
 data class Peer(val name:String,val address:InetAddress,val port:Int)
 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(18,18,18,18)}
  status=TextView(this).apply{text="Searching on this Wi-Fi…"}
  list=ListView(this); adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1, mutableListOf<String>());list.adapter=adapter
  val send=Button(this).apply{text="Send file"}
  layout.addView(status);layout.addView(list,LinearLayout.LayoutParams(-1,0,1f));layout.addView(send)
  setContentView(layout)
  list.setOnItemClickListener { _,_,position,_ -> chooseFile(peers[position]) }
  send.setOnClickListener { Toast.makeText(this,"Tap a discovered device to send a file.",Toast.LENGTH_SHORT).show() }
  val wifi=getSystemService(Context.WIFI_SERVICE) as WifiManager
  multicast=wifi.createMulticastLock("myshare-discovery").apply{setReferenceCounted(true);acquire()}
  startNetwork()
 }
 private fun startNetwork() {
  thread {
   try {
    val server=ServerSocket(47778)
    thread { while(true) try { val socket=server.accept(); thread { receive(socket) } } catch(_:Exception){break} }
    val udp=DatagramSocket(47777,InetAddress.getByName("0.0.0.0")).apply{reuseAddress=true}
    val group=InetAddress.getByName("239.255.77.77"); udp.joinGroup(group)
    thread { val data=ByteArray(4096);while(true)try{val p=DatagramPacket(data,data.size);udp.receive(p);val j=JSONObject(String(p.data,0,p.length));if(j.optString("id")!=id){val peer=Peer(j.optString("name"),p.address,j.optInt("port",47778));runOnUiThread{if(peers.none{it.address==peer.address}){peers.add(peer);adapter.add(peer.name+" ("+peer.address.hostAddress+")");status.text="Devices on this Wi-Fi"}}}}catch(_:Exception){} }
    val announce=DatagramSocket()
    while(true){val bytes=JSONObject().put("version",1).put("id",id).put("name",android.os.Build.MODEL).put("port",47778).toString().toByteArray();announce.send(DatagramPacket(bytes,bytes.size,group,47777));Thread.sleep(2000)}
   } catch(e:Exception){runOnUiThread{status.text="Network error: "+e.message}}
  }
 }
 private fun receive(s:Socket) {
  s.use { socket ->
   try {
    val input=socket.getInputStream();val output=socket.getOutputStream()
    val req=JSONObject(readLine(input));if(req.optString("type")!="PAIR")return
    val accepted=java.util.concurrent.CountDownLatch(1);var yes=false
    runOnUiThread{AlertDialog.Builder(this).setTitle("Connection request").setMessage("Allow "+req.optString("name")+" to send a file?").setPositiveButton("Accept"){_,_->yes=true;accepted.countDown()}.setNegativeButton("Reject"){_,_->accepted.countDown()}.setOnCancelListener{accepted.countDown()}.show()}
    accepted.await()
    output.write((JSONObject().put("ok",yes).toString()+"\n").toByteArray());output.flush();if(!yes)return
    val meta=JSONObject(readLine(input));val size=meta.getLong("size");if(size<0||size>2147483648L)throw Exception("File exceeds 2 GB")
    val latch=java.util.concurrent.CountDownLatch(1);var uri:android.net.Uri?=null
    runOnUiThread{val name=meta.optString("name","received.bin");val intent=android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply{addCategory(android.content.Intent.CATEGORY_OPENABLE);type="*/*";putExtra(android.content.Intent.EXTRA_TITLE,name)};startActivityForResult(intent,701);pendingSocket=socket;pendingMeta=meta;latch.countDown()}
    latch.await()
   } catch(e:Exception){runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}}
  }
 }
 private var pendingSocket:Socket?=null
 private var pendingMeta:JSONObject?=null
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){super.onActivityResult(requestCode,resultCode,data);if(requestCode==702 && resultCode==Activity.RESULT_OK && data?.data!=null){val peer=selectedPeer?:return;sendSelected(data.data!!,peer);selectedPeer=null};if(requestCode==701){val s=pendingSocket;val meta=pendingMeta;if(s==null||meta==null)return;thread{try{val out=s.getOutputStream();out.write("{\"ok\":true}\n".toByteArray());out.flush();val size=meta.getLong("size");val stream=contentResolver.openOutputStream(data!!.data!!)!!;stream.use{var left=size;val b=ByteArray(131072);while(left>0){val n=s.getInputStream().read(b,0,minOf(b.size.toLong(),left).toInt());if(n<0)throw EOFException();it.write(b,0,n);left-=n}};runOnUiThread{Toast.makeText(this,"File received",Toast.LENGTH_LONG).show()}}catch(e:Exception){runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}}finally{s.close();pendingSocket=null;pendingMeta=null}}}}
 private fun chooseFile(peer:Peer){val intent=android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(android.content.Intent.CATEGORY_OPENABLE);type="*/*"};selectedPeer=peer;startActivityForResult(intent,702)}
 private var selectedPeer:Peer?=null
 private fun sendSelected(uri:android.net.Uri, peer:Peer) {
  thread {
   try {
    val name=uri.lastPathSegment?.substringAfterLast('/') ?: "shared-file"
    val digest=java.security.MessageDigest.getInstance("SHA-256")
    contentResolver.openInputStream(uri)!!.use { input -> val b=ByteArray(131072); while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)} }
    val sha=digest.digest().joinToString("") { "%02x".format(it) }
    val size=contentResolver.openFileDescriptor(uri,"r")!!.use { it.statSize }
    if(size<0 || size>2147483648L) throw Exception("File exceeds 2 GB")
    val s=Socket();s.connect(InetSocketAddress(peer.address,peer.port),10000)
    val out=s.getOutputStream()
    out.write((JSONObject().put("type","PAIR").put("name",android.os.Build.MODEL).toString()+"\\n").toByteArray());out.flush()
    if(!JSONObject(readLine(s.getInputStream())).optBoolean("ok")) throw Exception("Connection rejected")
    out.write((JSONObject().put("name",name).put("size",size).put("sha256",sha).toString()+"\\n").toByteArray());out.flush()
    if(!JSONObject(readLine(s.getInputStream())).optBoolean("ok")) throw Exception("File not accepted")
    contentResolver.openInputStream(uri)!!.use { it.copyTo(out,131072) }
    s.close();runOnUiThread{Toast.makeText(this,"File sent",Toast.LENGTH_LONG).show()}
   } catch(e:Exception){runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}}
  }
 }
 private fun readLine(input:InputStream):String{val out=ByteArrayOutputStream();while(out.size()<8192){val b=input.read();if(b<0)throw EOFException();if(b==10)break;if(b!=13)out.write(b)};return out.toString("UTF-8")}
 override fun onDestroy(){super.onDestroy();try{multicast?.release()}catch(_:Exception){}}
}