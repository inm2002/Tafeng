package cn.roadmeter

import java.io.*
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal data class BackupSummary(val createdMs:Long,val rides:Int,val routes:Int,val segments:Int) {
    init {
        checkBackup(createdMs>0 && rides in 0..1_000_000 && routes in 0..50_000 && segments in 0..50_000)
    }
}

internal fun checkBackup(condition:Boolean) {
    if(!condition) throw BackupUnavailable("备份文件不完整或格式不正确。")
}

/** A fixed, versioned stream. The checksum covers the whole compressed payload before any import.
 * It detects transfer errors, not authorship. No filenames, SQL or serialized objects are executed. */
internal object BackupArchive {
    private const val header = "Tafeng Backup"
    private const val version = 1
    private const val digestSize = 32
    private const val maxArchive = 1024L*1024*1024
    private const val maxPayload = 6L*1024*1024*1024
    private const val buffer = 65536

    private class Budget(private val limit:Long) {
        private var size=0L
        fun charge(count:Int) {
            if(count>0) size+=count
            if(size>limit) throw IOException("备份文件过大，无法处理。")
        }
    }

    private class LimitedInput(source:InputStream, limit:Long):FilterInputStream(source) {
        private val budget=Budget(limit)
        override fun read()=super.read().also { if(it>=0)budget.charge(1) }
        override fun read(bytes:ByteArray,off:Int,len:Int)=super.read(bytes,off,len).also(budget::charge)
    }

    private class LimitedOutput(dest:OutputStream, limit:Long):FilterOutputStream(dest) {
        private val budget=Budget(limit)
        override fun write(b:Int) { budget.charge(1);out.write(b) }
        override fun write(bytes:ByteArray,off:Int,len:Int) { budget.charge(len);out.write(bytes,off,len) }
    }

    fun write(file:File,summary:BackupSummary,body:(DataOutputStream)->Unit) {
        val hash=MessageDigest.getInstance("SHA-256")
        val checked=DigestOutputStream(file.outputStream().buffered(buffer),hash)
        val compressed=GZIPOutputStream(LimitedOutput(checked,maxArchive-digestSize),buffer)
        DataOutputStream(LimitedOutput(compressed,maxPayload).buffered(buffer)).use { out ->
            out.writeUTF(header)
            out.writeInt(version)
            out.writeLong(summary.createdMs)
            out.writeInt(summary.rides)
            out.writeInt(summary.routes)
            out.writeInt(summary.segments)
            body(out)
        }
        file.outputStreamAppend(hash.digest())
    }

    private fun File.outputStreamAppend(bytes:ByteArray) = FileOutputStream(this,true).use { it.write(bytes);it.fd.sync() }

    fun receive(source:InputStream,file:File):BackupSummary {
        file.outputStream().use { out -> LimitedInput(source,maxArchive).copyTo(out,buffer) }
        return open(file) { _,info -> info }
    }

    /** Stage in the private sandbox. Recheck at commit time in case the cached selection changed. */
    fun <T> open(file:File,read:(DataInputStream,BackupSummary)->T):T {
        checkBackup(file.length() in (digestSize+1L)..maxArchive)
        val hash=MessageDigest.getInstance("SHA-256")
        val payload=file.length()-digestSize
        file.inputStream().use { raw ->
            val checked=DigestInputStream(raw,hash)
            val chunk=ByteArray(buffer)
            var remaining=payload
            while(remaining>0) {
                val n=checked.read(chunk,0,minOf(remaining,buffer.toLong()).toInt())
                checkBackup(n>0)
                remaining-=n
            }
            val expected=ByteArray(digestSize)
            DataInputStream(raw).readFully(expected)
            checkBackup(raw.read()==-1 && MessageDigest.isEqual(hash.digest(),expected))
        }
        val exact = object:FilterInputStream(file.inputStream()) {
            var left=payload
            override fun available()=minOf(left,super.available().toLong()).toInt()
            override fun read()=if(left==0L)-1 else super.read().also { if(it>=0)left-- }
            override fun read(b:ByteArray,off:Int,len:Int)=if(left==0L)-1 else
                super.read(b,off,minOf(left,len.toLong()).toInt()).also { if(it>0)left-=it }
        }
        return exact.use {
            val input=LimitedInput(GZIPInputStream(it,buffer),maxPayload).buffered(buffer)
            DataInputStream(input).use { stream ->
                checkBackup(stream.readUTF()==header)
                if(stream.readInt()!=version)throw BackupUnavailable("请用支持此备份版本的踏风恢复。")
                read(stream,BackupSummary(stream.readLong(),stream.readInt(),stream.readInt(),stream.readInt()))
            }
        }
    }
}
