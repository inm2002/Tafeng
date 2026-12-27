package cn.roadmeter

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/** Bounded ZIP reader, independent of Android. No archive entry is used as a destination unchecked. */
internal object VoicePackArchive {
    private fun spaceFor(folder: File) = ImportSpace(folder::freeImportBytes) {
        throw VoicePackException("pack_space","存储空间不足，请先释放空间")
    }
    private const val MANIFEST_LIMIT=2*1024*1024L
    private const val CLIP_LIMIT=VOICE_PACK_RATE*2L*30+65536
    private val audioPath=Regex("audio/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}\\.wav")
    private data class Entry(val name:String,val size:Long,val compressed:Long,val offset:Long,val method:Int,val flags:Int)
    internal fun safePath(name:String):Boolean = name=="manifest.json" ||
        audioPath.matches(name) && ".." !in name

    fun copy(source:InputStream,target:File,cancelled:()->Unit={},expected:Long?=null,progress:(Long)->Unit={}):Long {
        var bytes=0L
        val space=spaceFor(target.absoluteFile.parentFile ?: throw VoicePackException("pack_space","无法创建语音包临时文件"))
        // Unknown-length streams still need enough headroom to start importing.
        space.checkSize(maxOf(importReserveBytes,expected ?: 0L))
        try {
            target.outputStream().use {out ->
                val buffer=ByteArray(32768)
                while(true) {
                    cancelled();val n=source.read(buffer);if(n<0)break
                    bytes+=n
                    if(bytes>VOICE_PACK_MAX_BYTES)throw VoicePackException("pack_invalid","语音包不能超过 256 MB")
                    space.beforeWrite(n)
                    out.write(buffer,0,n);progress(bytes)
                }
            }
        } catch(e:Exception) {target.delete();throw e}
        return bytes
    }

    fun extract(archive:File,destination:File,parse:(String)->VoicePackManifest,
                cancelled:()->Unit={},progress:(Long)->Unit={}):VoicePackManifest {
        val entries=centralDirectory(archive,cancelled)
        val root=destination.canonicalFile
        require(root.isDirectory && root.listFiles().orEmpty().isEmpty()) {"导入临时目录不可用"}
        ZipFile(archive).use { zip ->
            val manifestEntry=entries.singleOrNull {it.name=="manifest.json"}
                ?: throw VoicePackException("pack_invalid","语音包缺少清单")
            val manifestBytes=zip.getInputStream(zip.getEntry(manifestEntry.name)).use { readBounded(it,MANIFEST_LIMIT,cancelled) }
            if(manifestBytes.size.toLong()!=manifestEntry.size)invalid()
            val text=Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(manifestBytes)).toString()
            val manifest=parse(text)
            val clipsByPath=manifest.clips.values.associateBy {it.path}
            if(clipsByPath.size!=manifest.clips.size || clipsByPath.keys!=entries.filterNot {it.name=="manifest.json"}.map {it.name}.toSet())
                throw VoicePackException("pack_invalid","语音包片段与清单不一致")
            val required=entries.sumOf {it.size}
            val space=spaceFor(root)
            space.checkSize(required)
            File(root,"audio").mkdirs()
            space.beforeWrite(manifestBytes.size)
            File(root,"manifest.json").writeBytes(manifestBytes)
            var total=manifestBytes.size.toLong()
            for(entry in entries) {
                if(entry.name=="manifest.json")continue
                cancelled()
                val clip=clipsByPath.getValue(entry.name)
                val file=File(root,entry.name).canonicalFile
                if(!file.toPath().startsWith(root.toPath()) || file==root)invalid()
                val digest=MessageDigest.getInstance("SHA-256")
                zip.getInputStream(zip.getEntry(entry.name)).use { input ->
                    file.outputStream().use { out ->
                        val buffer=ByteArray(32768);var count=0L
                        while(true) {
                            cancelled();val n=input.read(buffer);if(n<0)break
                            count+=n;total+=n
                            if(count>entry.size || count>CLIP_LIMIT || total>VOICE_PACK_MAX_BYTES)invalid()
                            space.beforeWrite(n)
                            digest.update(buffer,0,n);out.write(buffer,0,n);progress(total)
                        }
                        if(count!=entry.size)invalid()
                    }
                }
                val hash=digest.digest().joinToString("") {"%02x".format(it.toInt() and 255)}
                if(hash!=clip.sha256)throw VoicePackException("pack_invalid","语音片段校验失败，请重新导入原始语音包")
                if(VoicePackWav.inspect(file).frames!=clip.frames)throw VoicePackException("pack_invalid","语音片段时长与清单不一致")
            }
            if (total != required) invalid()
            return manifest
        }
    }

    private fun readBounded(input:InputStream,limit:Long,cancelled:()->Unit):ByteArray {
        val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(16384)
        while(true) {cancelled();val n=input.read(buffer);if(n<0)break;if(out.size()+n>limit)invalid();out.write(buffer,0,n)}
        return out.toByteArray()
    }
    private fun invalid():Nothing=throw VoicePackException("pack_invalid","语音包格式或文件结构不正确")

    /** Central metadata is checked explicitly because ZipEntry does not expose UNIX symlink bits. */
    private fun centralDirectory(file:File,cancelled:()->Unit):List<Entry> = RandomAccessFile(file,"r").use { input ->
        val length=input.length()
        if(length !in 22..VOICE_PACK_MAX_BYTES)invalid()
        val tailSize=minOf(length,65557).toInt();val tail=ByteArray(tailSize)
        input.seek(length-tailSize);input.readFully(tail)
        val b=ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(pos:Int)=b.getShort(pos).toInt() and 65535
        fun u32(pos:Int)=b.getInt(pos).toLong() and 0xffffffffL
        val eocd=(tailSize-22 downTo 0).firstOrNull {p ->
            b.getInt(p)==0x06054b50 && p+22+u16(p+20)==tailSize
        } ?: invalid()
        val count=u16(eocd+10);val size=u32(eocd+12);val offset=u32(eocd+16)
        if(u16(eocd+4)!=0 || u16(eocd+6)!=0 || u16(eocd+8)!=count || count !in 2..6001 ||
            offset+size!=length-tailSize+eocd || size>4L*1024*1024)invalid()
        input.seek(offset)
        val entries=ArrayList<Entry>(count);val names=HashSet<String>();var total=0L
        repeat(count) {
            cancelled()
            if(input.filePointer+46>offset+size)invalid()
            val raw=ByteArray(46);input.readFully(raw)
            val h=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            fun short(p:Int)=h.getShort(p).toInt() and 65535
            fun int(p:Int)=h.getInt(p).toLong() and 0xffffffffL
            val flags=short(8);val method=short(10);val compressed=int(20);val expanded=int(24)
            val nameLength=short(28);val extra=short(30);val comment=short(32);val attrs=int(38)
            val type=((attrs ushr 16).toInt() and 0xf000)
            if(h.getInt(0)!=0x02014b50 || short(34)!=0 || (flags and 1)!=0 || method !in listOf(0,8) ||
                type !in listOf(0,0x8000) || nameLength !in 1..128 || extra>4096 || comment>4096 ||
                input.filePointer+nameLength+extra+comment>offset+size)invalid()
            val nameBytes=ByteArray(nameLength);input.readFully(nameBytes)
            if(nameBytes.any {it.toInt() !in 32..126})invalid()
            val name=String(nameBytes,Charsets.US_ASCII)
            if(!safePath(name) || !names.add(name.lowercase(Locale.ROOT)))invalid()
            if(expanded<=0 || expanded>(if(name=="manifest.json")MANIFEST_LIMIT else CLIP_LIMIT) || compressed>length)invalid()
            total+=expanded;if(total>VOICE_PACK_MAX_BYTES)invalid()
            input.seek(input.filePointer+extra+comment)
            entries+=Entry(name,expanded,compressed,int(42),method,flags)
        }
        if(input.filePointer!=offset+size)invalid()
        val ranges=mutableListOf<LongRange>()
        for(entry in entries) {
            cancelled()
            if(entry.offset<0 || entry.offset+30>offset)invalid()
            input.seek(entry.offset)
            val raw=ByteArray(30);input.readFully(raw)
            val h=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val nameLength=h.getShort(26).toInt() and 65535;val extra=h.getShort(28).toInt() and 65535
            if(h.getInt(0)!=0x04034b50 || (h.getShort(6).toInt() and 65535)!=entry.flags ||
                (h.getShort(8).toInt() and 65535)!=entry.method || nameLength !in 1..128 || extra>4096)invalid()
            val nameBytes=ByteArray(nameLength);input.readFully(nameBytes)
            if(String(nameBytes,Charsets.US_ASCII)!=entry.name)invalid()
            val end=entry.offset+30+nameLength+extra+entry.compressed
            if(end>offset)invalid()
            ranges+=entry.offset until end
        }
        val sorted=ranges.sortedBy {it.first}
        if(sorted.zipWithNext().any {(a,c)->a.last>=c.first})invalid()
        entries
    }
}
