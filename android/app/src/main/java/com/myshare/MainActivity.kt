package com.myshare

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.content.ContentValues
import android.content.ContentUris
import android.Manifest
import android.content.pm.PackageManager
import android.os.Environment
import android.os.Build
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
 private lateinit var progress:ProgressBar
 private lateinit var progressText:TextView
 private lateinit var openReceived:Button
 private lateinit var receivedAdapter:ArrayAdapter<String>
 private val receivedFiles=mutableListOf<ReceivedFile>()
 private val id=java.util.UUID.randomUUID().toString()
 private var multicast:WifiManager.MulticastLock?=null
 private var selectedPeer:Peer?=null

 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(18,18,18,18)}
  status=TextView(this).apply{text="Searching on this Wi-Fi…"}
  progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progress=0}
  progressText=TextView(this).apply{text="No transfer in progress"}
  openReceived=Button(this).apply {
   text="Refresh received files"
   isEnabled=true
   visibility=android.view.View.VISIBLE
   setOnClickListener{refreshReceivedFiles()}
  }
  val receivedTitle=TextView(this).apply {
   text="Received files — Download/MyShare"
   textSize=16f
   setPadding(0,12,0,4)
  }
  val receivedList=ListView(this)
  receivedAdapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,mutableListOf<String>())
  receivedList.adapter=receivedAdapter
  val list=ListView(this)
  adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,mutableListOf<String>())
  list.adapter=adapter
  layout.addView(status)
  layout.addView(progress,LinearLayout.LayoutParams(-1,32))
  layout.addView(progressText)
  layout.addView(receivedTitle)
  layout.addView(receivedList,LinearLayout.LayoutParams(-1,150))
  layout.addView(openReceived)
  layout.addView(TextView(this).apply{text="Nearby devices — tap one to send a file";setPadding(0,10,0,4)})
  layout.addView(list,LinearLayout.LayoutParams(-1,0,1f))
  setContentView(layout)
  receivedList.setOnItemClickListener { _,_,position,_->openReceivedFile(receivedFiles[position]) }
  list.setOnItemClickListener { _,_,position,_->chooseFile(peers[position]) }
  val wifi=getSystemService(Context.WIFI_SERVICE) as WifiManager
  multicast=wifi.createMulticastLock("myshare-discovery").apply{setReferenceCounted(true);acquire()}
  if(Build.VERSION.SDK_INT<29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,Manifest.permission.WRITE_EXTERNAL_STORAGE),703)
  refreshReceivedFiles()
  startNetwork()
 }

 private fun showProgress(done:Long,total:Long,label:String) {
  runOnUiThread {
   val percent=if(total>0)((done*100L/total).coerceIn(0,100)).toInt() else 0
   progress.isIndeterminate=total<=0
   progress.progress=percent
   progressText.text=if(total>0)"$label: $percent%  (${formatBytes(done)} / ${formatBytes(total)})" else label
  }
 }

 private fun formatBytes(value:Long):String {
  if(value<1024)return "$value B"
  val units=arrayOf("KB","MB","GB")
  var n=value.toDouble()/1024.0
  var i=0
  while(n>=1024 && i<units.lastIndex){n/=1024.0;i++}
  return String.format(java.util.Locale.US,"%.1f %s",n,units[i])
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
  var destination:Uri?=null
  try {
   val input=socket.getInputStream()
   val output=socket.getOutputStream()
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
   val expected=meta.getLong("size")
   if(expected<0 || expected>2147483648L)throw Exception("File exceeds 2 GB")
   val name=meta.optString("name","received.bin")
   val mime=java.net.URLConnection.guessContentTypeFromName(name)?:"application/octet-stream"
   destination=createReceivedUri(name,mime)
   val target=contentResolver.openOutputStream(destination!!)?:throw IOException("Could not open receive file")
   output.write("{\"ok\":true}\n".toByteArray());output.flush()
   val hash=MessageDigest.getInstance("SHA-256")
   target.use {
    var received=0L
    val buffer=ByteArray(131072)
    while(received<expected){
     val n=input.read(buffer,0,minOf(buffer.size.toLong(),expected-received).toInt())
     if(n<0)throw EOFException()
     it.write(buffer,0,n);hash.update(buffer,0,n);received+=n
     showProgress(received,expected,"Receiving")
    }
   }
   val actual=hash.digest().joinToString(""){"%02x".format(it)}
   if(!actual.equals(meta.getString("sha256"),true))throw Exception("SHA-256 verification failed")
   if(Build.VERSION.SDK_INT>=29){
    val values=ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)}
    contentResolver.update(destination!!,values,null,null)
   }
   runOnUiThread{
    progress.isIndeterminate=false;progress.progress=100
    progressText.text="Received and verified: 100% ("+formatBytes(expected)+" / "+formatBytes(expected)+")"
    openReceived.isEnabled=true;openReceived.visibility=android.view.View.VISIBLE
    refreshReceivedFiles()
    Toast.makeText(this,"File received and verified",Toast.LENGTH_LONG).show()
   }
  }catch(e:Exception){
   if(destination!=null)try{contentResolver.delete(destination!!,null,null)}catch(_:Exception){}
   try{socket.close()}catch(_:Exception){}
   runOnUiThread{progressText.text="Transfer failed";Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}
  }finally{try{socket.close()}catch(_:Exception){}}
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
 }

 private fun uniqueReceivedName(original:String):String {
  val safe=java.io.File(original).name.ifBlank{"received.bin"}
  val names=mutableSetOf<String>()
  if(Build.VERSION.SDK_INT>=29){
   contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),MediaStore.MediaColumns.RELATIVE_PATH+"=?",arrayOf(Environment.DIRECTORY_DOWNLOADS+"/MyShare/"),null)?.use{cur->while(cur.moveToNext())names.add(cur.getString(0))}
  }else{
   val folder=java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"MyShare")
   folder.listFiles()?.forEach{names.add(it.name)}
  }
  if(!names.contains(safe))return safe
  val dot=safe.lastIndexOf('.')
  val base=if(dot>0)safe.substring(0,dot)else safe
  val ext=if(dot>0)safe.substring(dot)else ""
  var index=2
  while(names.contains(base+" ("+index+")"+ext))index++
  return base+" ("+index+")"+ext
 }

 private fun createReceivedUri(name:String,mime:String):Uri {
  if(Build.VERSION.SDK_INT>=29){
   val values=ContentValues().apply{
    put(MediaStore.MediaColumns.DISPLAY_NAME,uniqueReceivedName(name))
    put(MediaStore.MediaColumns.MIME_TYPE,mime)
    put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/MyShare/")
    put(MediaStore.MediaColumns.IS_PENDING,1)
   }
   return contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)?:throw IOException("Could not create Download/MyShare")
  }
  if(checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED)throw IOException("Storage permission is required to receive files")
  val folder=java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"MyShare")
  if(!folder.exists()&&!folder.mkdirs())throw IOException("Could not create Download/MyShare")
  val file=java.io.File(folder,uniqueReceivedName(name))
  val values=ContentValues().apply{
   put(MediaStore.MediaColumns.DATA,file.absolutePath)
   put(MediaStore.MediaColumns.DISPLAY_NAME,file.name)
   put(MediaStore.MediaColumns.MIME_TYPE,mime)
  }
  return contentResolver.insert(MediaStore.Files.getContentUri("external"),values)?:throw IOException("Could not register received file")
 }

 private data class ReceivedFile(val name:String,val uri:Uri,val size:Long,val mime:String)

 private fun refreshReceivedFiles(){
  try{
   val collection=if(Build.VERSION.SDK_INT>=29)
    MediaStore.Downloads.EXTERNAL_CONTENT_URI
   else MediaStore.Files.getContentUri("external")
   val projection=arrayOf(
    MediaStore.MediaColumns._ID,
    MediaStore.MediaColumns.DISPLAY_NAME,
    MediaStore.MediaColumns.SIZE,
    MediaStore.MediaColumns.MIME_TYPE
   )
   val selection=if(Build.VERSION.SDK_INT>=29)
    MediaStore.MediaColumns.RELATIVE_PATH+"=? AND "+MediaStore.MediaColumns.IS_PENDING+"=0"
   else MediaStore.MediaColumns.DATA+" LIKE ?"
   val folder=java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"MyShare").absolutePath
   val args=if(Build.VERSION.SDK_INT>=29)
    arrayOf(Environment.DIRECTORY_DOWNLOADS+"/MyShare/")
   else arrayOf(folder+"/%")
   val found=mutableListOf<ReceivedFile>()
   contentResolver.query(collection,projection,selection,args,MediaStore.MediaColumns.DATE_ADDED+" DESC")?.use{cur->
    val idColumn=cur.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
    val nameColumn=cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
    val sizeColumn=cur.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
    val mimeColumn=cur.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
    while(cur.moveToNext()){
     val id=cur.getLong(idColumn)
     val name=cur.getString(nameColumn)?.takeIf{it.isNotBlank()}?: "Unnamed file"
     val size=if(cur.isNull(sizeColumn))0L else cur.getLong(sizeColumn)
     val mime=cur.getString(mimeColumn)?.takeIf{it.isNotBlank()}
      ?:java.net.URLConnection.guessContentTypeFromName(name)
      ?:"application/octet-stream"
     found.add(ReceivedFile(name,ContentUris.withAppendedId(collection,id),size,mime))
    }
   }
   receivedFiles.clear()
   receivedFiles.addAll(found)
   receivedAdapter.clear()
   if(found.isEmpty()){
    receivedAdapter.add("No received files yet. Files will appear here after a transfer.")
   }else{
    found.forEach{receivedAdapter.add(it.name+"   •   "+formatBytes(it.size))}
   }
   receivedAdapter.notifyDataSetChanged()
  }catch(e:Exception){
   receivedFiles.clear()
   receivedAdapter.clear()
   receivedAdapter.add("Could not load received files: "+(e.message?: "unknown error"))
   receivedAdapter.notifyDataSetChanged()
   Toast.makeText(this,"Could not read Download/MyShare: "+e.message,Toast.LENGTH_LONG).show()
  }
 }

 private fun openReceivedFile(file:ReceivedFile){
  try{
   val intent=Intent(Intent.ACTION_VIEW).apply{
    setDataAndType(file.uri,file.mime)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
   }
   startActivity(intent)
  }catch(e:android.content.ActivityNotFoundException){
   Toast.makeText(this,"No installed app can open "+file.name+" ("+file.mime+"). Install a compatible viewer.",Toast.LENGTH_LONG).show()
  }catch(e:Exception){
   Toast.makeText(this,"Could not open "+file.name+": "+e.message,Toast.LENGTH_LONG).show()
  }
 }

 private fun sendSelected(uri:Uri,peer:Peer) {
  openReceived.isEnabled=true;openReceived.visibility=android.view.View.VISIBLE
  thread {
   var cachedFile:java.io.File?=null
   try {
    var name=uri.lastPathSegment?.substringAfterLast('/')?: "shared-file"
    contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
     if(cursor.moveToFirst()) {
      val displayName=cursor.getString(0)
      if(!displayName.isNullOrBlank()) name=displayName
     }
    }
    name=java.io.File(name).name.ifBlank{"shared-file"}
    cachedFile=java.io.File(cacheDir,"myshare-send-"+java.util.UUID.randomUUID().toString()+".tmp")
    val hash=MessageDigest.getInstance("SHA-256")
    var size=0L
    contentResolver.openInputStream(uri)?.use { input ->
     java.io.FileOutputStream(cachedFile!!).use { cache ->
      val buffer=ByteArray(131072)
      while(true) {
       val n=input.read(buffer);if(n<0)break
       size+=n
       if(size>2147483648L)throw Exception("File exceeds 2 GB")
       cache.write(buffer,0,n);hash.update(buffer,0,n)
      }
      cache.flush()
     }
    } ?: throw IOException("Could not read selected file")
    if(size<=0L)throw IOException("Selected file is empty or could not be read")
    val sha=hash.digest().joinToString(""){"%02x".format(it)}
    val socket=Socket();socket.connect(InetSocketAddress(peer.address,peer.port),10000)
    try {
     val output=socket.getOutputStream()
     output.write((JSONObject().put("type","PAIR").put("name",android.os.Build.MODEL).toString()+"\n").toByteArray());output.flush()
     if(!JSONObject(readLine(socket.getInputStream())).optBoolean("ok"))throw Exception("Connection rejected")
     output.write((JSONObject().put("name",name).put("size",size).put("sha256",sha).toString()+"\n").toByteArray());output.flush()
     if(!JSONObject(readLine(socket.getInputStream())).optBoolean("ok"))throw Exception("File not accepted")
     java.io.FileInputStream(cachedFile!!).use { input ->
      val buffer=ByteArray(131072);var sent=0L
      while(true) {
       val n=input.read(buffer);if(n<0)break
       output.write(buffer,0,n);sent+=n
       showProgress(sent,size,"Sending")
      }
      output.flush()
     }
    } finally { socket.close() }
    runOnUiThread {
     progress.isIndeterminate=false;progress.progress=100
     progressText.text="Sent: 100% (${formatBytes(size)} / ${formatBytes(size)})"
     Toast.makeText(this,"File sent",Toast.LENGTH_LONG).show()
    }
   } catch(e:Exception){
    runOnUiThread{progressText.text="Transfer failed";Toast.makeText(this,e.message,Toast.LENGTH_LONG).show()}
   } finally {
    try{cachedFile?.delete()}catch(_:Exception){}
   }
  }
 }

 private fun readLine(input:InputStream):String {
  val out=ByteArrayOutputStream()
  while(out.size()<8192){val b=input.read();if(b<0)throw EOFException();if(b==10)break;if(b!=13)out.write(b)}
  return out.toString("UTF-8")
 }

 override fun onDestroy(){super.onDestroy();try{multicast?.release()}catch(_:Exception){}}
}