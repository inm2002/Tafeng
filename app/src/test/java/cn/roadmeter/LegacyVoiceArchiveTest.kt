package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class LegacyVoiceArchiveTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun duplicateNamesAndPunctuationPreserveEveryOriginal() {
        val first=CustomVoiceProfile("one","同名/录音","一段原文。",2.0,0)
        val second=first.copy(id="two",transcript="別の録音です。")
        val files=listOf(first,second).associate {profile->
            profile.id to folder.newFile(profile.id).also {it.writeText(profile.id)}
        }
        val out=ByteArrayOutputStream()
        exportRecordingArchive(listOf(first,second),files::getValue,out)
        val entries=mutableMapOf<String,ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use {zip->
            while(true) {
                val entry=zip.nextEntry ?: break
                entries[entry.name]=zip.readBytes()
            }
        }
        assertEquals(6,entries.size)
        listOf(first,second).forEachIndexed {index,profile->
            val dir="录音-${index+1}/"
            assertArrayEquals(files.getValue(profile.id).readBytes(),entries.getValue(dir+"参考录音.wav"))
            assertEquals(profile.transcript,entries.getValue(dir+"原文.txt").decodeToString())
            assertEquals(profile.name,entries.getValue(dir+"名称.txt").decodeToString())
        }
    }
}
