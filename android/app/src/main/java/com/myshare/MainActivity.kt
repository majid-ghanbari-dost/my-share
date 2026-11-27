package com.myshare

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.widget.*
import java.net.*
import java.io.*
import org.json.JSONObject
import kotlin.concurrent.thread
import java.security.MessageDigest

class MainActivity : Activity() {
 data class Peer(val name:String,val address:InetAddress,val port:Int)
 private val peers=mutableListOf<Peer>()
 private lateinit var adapter:ArrayAdapter<String>
 private lateinit var status:TextView
 private val id=java.util.UUID.randomUUID().toString()
 private var multicast:WifiManager.MulticastLock?=null
 private var pendingSocket:Socket?=null
 private var pendingMeta:JSONObject?=null
 private var selectedPeer:Peer?=null

 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(18,18,18,18)}
  status=TextView(this).apply{text="Searching on this Wi-Fi…"}
  val list=ListView(this)
  adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,mutableListOf<String>())
  list.adapter=adapter
  layout.addView(status)
  layout.addView(list,LinearLayout.LayoutParams(-1,0,1f))
  setContentView(layout)
  list.setOnItemClickListener { _,_,position,_->chooseFile(peers[position]) }
  val wifi=getSystemService(Context.WIFI_SERVICE) as WifiManager
  multicast=wifi.createMulticastLock("myshare-discovery").apply{setReferenceCounted(true);acquire()}
  startNetwork()
 }

 private fun startNetwork() {
  thread {
   try {
    val server=ServerSocket(47778)
    thread { while(true) try { val socket=server.accept();thread{receive(socket)} } catch(_:Exception){break} }
    val udp=MulticastSocket(null).apply{reuseAddress=true;bind(InetSocketAddress(47777))}
    val group=InetAddress.getByName("239.255.77.77")
    udp.joinGroup(group)
    thread {
     val data=ByteArray(4096)
     while(true) try {
      val packet=DatagramPacket(data,data.size);udp.receive(packet)
      val j=JSONObject(String(packet.data,0,packet.length))
      if(j.optString("id")!=id) {
       val peer=Peer(j.optString("name","Device"),packet.address,j.optInt("port",47778))
       runOnUiThread {
        if(peers.none{it.address==peer.address}) {
         peers.add(peer);adapter.add(peer.name+" ("+peer.address.hostAddress+")")
         status.text="Devices found — tap one to send"
        }
       }
      }
     } catch(_:Exception) {}
    }
    val announce=DatagramSocket()
    while(true) {
     val bytes=JSONObject().put("version",1).put("id",id).put("name",android.os.Build.MODEL).put("port",47778).toString().toByteArray()
     announce.send(DatagramPacket(bytes,bytes.size,group,47777));Thread.sleep(2000)
    }
   } catch(e:Exception){runOnUiThread{status.text="Network error: "+e.message}}
  }
 }

 private fun receive(socket:Socket) {
  try {
   val input=socket.getInputStream();val output=socket.getOutputStream()
   val req=JSONObject(readLine(input))
   if(req.optString("type")!="PAIR"){socket.close();return}
   val accepted=java.util.concurrent.CountDownLatch(1)
   var yes=false
   runOnUiThread {
    AlertDialog.Builder(this).setTitle("Connection request")
     .setMessage("Allow "+req.optString("name","Device")+" to send a file?")
     .setPositiveButton("Accept"){_,_->yes=true;accepted.countDown()}
     .setNegativeButton("Reject"){_,_->accepted.countDown()}
     .setOnCancelListener{accepted.countDown()}.show()
   }
   accepted.await()
   output.write((JSONObject().put("ok",yes).toString()+"\n").toByteArray());output.flush()
   if(!yes){socket.close();return}
   val meta=JSONObject(readLine(input))
   val size=meta.getLong("size")
   if(size<0 || size>2147483648L)throw Exception("File exceeds 2 GB")
   pendingSocket=socket;pendingMeta=meta
   runOnUiThread {
    val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
     addCategory(Intent.CATEGORY_OPENABLE);type="*/*"
     putExtra(Intent.EXTRA_TITLE,meta.optString("name","received.bin"))
    }
    startActivityForResult(intent,701)
   }
  } catch(e:Exception) {
   try{socket.close()}catch(_:Exception){}
   runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}
  }
 }

 private fun chooseFile(peer:Peer) {
  selectedPeer=peer
  val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="*/*"}
  startActivityForResult(intent,702)
 }

 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
  super.onActivityResult(requestCode,resultCode,data)
  if(requestCode==702) {
   val peer=selectedPeer;selectedPeer=null
   if(resultCode==Activity.RESULT_OK && data?.data!=null && peer!=null) sendSelected(data.data!!,peer)
  }
  if(requestCode==701) {
   val socket=pendingSocket;val meta=pendingMeta
   pendingSocket=null;pendingMeta=null
   if(socket==null||meta==null)return
   if(resultCode!=Activity.RESULT_OK||data?.data==null) {
    try{socket.getOutputStream().write("{\"ok\":false}\n".toByteArray());socket.close()}catch(_:Exception){}
    return
   }
   thread {
    try {
     val output=socket.getOutputStream()
     output.write("{\"ok\":true}\n".toByteArray());output.flush()
     val expected=meta.getLong("size")
     val hash=MessageDigest.getInstance("SHA-256")
     val target=contentResolver.openOutputStream(data.data!!)!!
     target.use {
      var left=expected;val buffer=ByteArray(131072)
      while(left>0) {
       val n=socket.getInputStream().read(buffer,0,minOf(buffer.size.toLong(),left).toInt())
       if(n<0)throw EOFException()
       it.write(buffer,0,n);hash.update(buffer,0,n);left-=n
      }
     }
     val actual=hash.digest().joinToString(""){"%02x".format(it)}
     if(!actual.equals(meta.getString("sha256"),true))throw Exception("SHA-256 verification failed")
     runOnUiThread{Toast.makeText(this,"File received and verified",Toast.LENGTH_LONG).show()}
    } catch(e:Exception){runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}}
    finally{try{socket.close()}catch(_:Exception){}}
   }
  }
 }

 private fun sendSelected(uri:android.net.Uri,peer:Peer) {
  thread {
   try {
    val name=uri.lastPathSegment?.substringAfterLast('/')?:"shared-file"
    val hash=MessageDigest.getInstance("SHA-256")
    contentResolver.openInputStream(uri)!!.use { input ->
     val b=ByteArray(131072);while(true){val n=input.read(b);if(n<0)break;hash.update(b,0,n)}
    }
    val sha=hash.digest().joinToString(""){"%02x".format(it)}
    val size=contentResolver.openFileDescriptor(uri,"r")!!.use{it.statSize}
    if(size<0||size>2147483648L)throw Exception("File exceeds 2 GB")
    val socket=Socket();socket.connect(InetSocketAddress(peer.address,peer.port),10000)
    val output=socket.getOutputStream()
    output.write((JSONObject().put("type","PAIR").put("name",android.os.Build.MODEL).toString()+"\n").toByteArray());output.flush()
    if(!JSONObject(readLine(socket.getInputStream())).optBoolean("ok"))throw Exception("Connection rejected")
    output.write((JSONObject().put("name",name).put("size",size).put("sha256",sha).toString()+"\n").toByteArray());output.flush()
    if(!JSONObject(readLine(socket.getInputStream())).optBoolean("ok"))throw Exception("File not accepted")
    contentResolver.openInputStream(uri)!!.use{it.copyTo(output,131072)}
    socket.close()
    runOnUiThread{Toast.makeText(this,"File sent",Toast.LENGTH_LONG).show()}
   } catch(e:Exception){runOnUiThread{Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}}
  }
 }

 private fun readLine(input:InputStream):String {
  val out=ByteArrayOutputStream()
  while(out.size()<8192){val b=input.read();if(b<0)throw EOFException();if(b==10)break;if(b!=13)out.write(b)}
  return out.toString("UTF-8")
 }

 override fun onDestroy(){super.onDestroy();try{multicast?.release()}catch(_:Exception){}}
}