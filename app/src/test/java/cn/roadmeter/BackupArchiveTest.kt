package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BackupArchiveTest {
    @get:Rule val temp=TemporaryFolder()
    private val info=BackupSummary(1728000000000,3,1,0)

    @Test fun killedImportOrEditDoesNotBlockAnOtherwiseEmptyRestore() {
        val base=temp.newFolder()
        for (root in listOf(base,base.resolve("personal-segments"))) {
            val backup=BackupLibrary(root)
            assertTrue(backup.dir.mkdirs())
            backup.dir.resolve("import-731256.tmp").writeText("partial")
            backup.dir.resolve("edit-123.tmp").writeText("partial")
            backup.requireEmpty()
            assertTrue(backup.dir.listFiles()!!.isEmpty())
        }
    }

    @Test fun restoreKeepsTheEntireDirectoryWhenAnyEntryIsNotAnOrphan() {
        for(name in listOf("mine.course","import-mine.tmp","import-83.tmp.bak","edit-43.tmp")) {
            val backup=BackupLibrary(temp.newFolder())
            assertTrue(backup.dir.mkdirs())
            val item=backup.dir.resolve(name)
            if(name=="edit-43.tmp")assertTrue(item.mkdir()) else item.writeText("keep")
            val orphan=backup.dir.resolve("import-125.tmp").apply { writeText("partial") }
            assertThrows(BackupUnavailable::class.java) { backup.requireEmpty() }
            assertTrue(item.exists())
            assertTrue(orphan.exists())
        }
    }

    @Test fun emptyCheckCannotDeleteAnImportBeingWrittenByAnotherLibraryInstance() {
        val base=temp.newFolder()
        val backup=BackupLibrary(base)
        val writing=CountDownLatch(1)
        val resume=CountDownLatch(1)
        val points=listOf(RoutePoint(30.0,120.0),RoutePoint(30.0,120.01))
        val cues=object:AbstractList<CourseCue>() {
            override val size=1
            override fun get(index:Int):CourseCue {
                writing.countDown()
                check(resume.await(10,TimeUnit.SECONDS))
                return CourseCue(points.first(),"起点")
            }
        }
        val writer=Executors.newSingleThreadExecutor()
        try {
            val future=writer.submit<CourseEntry> { CourseLibrary(base).save(BikeCourse("晨骑",listOf(points),cues)) }
            assertTrue(writing.await(10,TimeUnit.SECONDS))
            assertTrue(backup.dir.listFiles()!!.single().name.endsWith(".tmp"))
            assertThrows(BackupUnavailable::class.java) { backup.requireEmpty() }
            resume.countDown()
            val id=future.get(10,TimeUnit.SECONDS).id
            assertEquals("晨骑",CourseLibrary(base).load(id)?.name)
        } finally {
            resume.countDown()
            writer.shutdownNow()
        }
    }

    @Test fun archivePreservesRiderSettingsAndCourseIdentityAcrossDevices() {
        val source=temp.newFolder()
        val old=CourseLibrary(source)
        val c=BikeCourse("山路",listOf(listOf(RoutePoint(30.0,120.0),RoutePoint(30.0,120.01))))
        val entry=old.save(c)
        old.updateDetails(entry.id,"周末爬坡","训练")
        val courses=BackupLibrary(source)
        val archive=temp.newFile()
        val destination=temp.newFolder()
        val restored=BackupLibrary(destination)
        val values=mapOf("theme" to "dark","ftp" to 235,"riderMassKg" to 63f,
            "dashboard.overview.count" to 4,"dashboard.overview.fields" to "grade,heart","autoPause" to true)
        BackupArchive.write(archive,info) { out ->
            BackupSettings.write(out,values+mapOf("weatherKey" to "private","pairedAddress" to "private",
                "batteryHistoryAfterMs" to 1234L,"customVoiceId" to "private","debug" to true))
            courses.write(out,courses.entries())
        }
        val copy=temp.newFile()
        assertEquals(info,archive.inputStream().use { BackupArchive.receive(it,copy) })
        BackupArchive.open(copy) { stream,meta ->
            assertEquals(info,meta)
            assertEquals(values,BackupSettings.read(stream))
            restored.stage(stream,meta.routes,false)
            assertEquals(-1,stream.read())
        }
        val library=CourseLibrary(destination)
        assertEquals(old.get(entry.id),library.get(entry.id))
        assertEquals(old.load(entry.id),library.load(entry.id))
        assertThrows(BackupUnavailable::class.java) {restored.requireEmpty()}
    }

    @Test fun alteredTruncatedOrAppendedDataNeverReachesTheConsumer() {
        val archive=temp.newFile()
        BackupArchive.write(archive,info) { it.writeUTF("内容") }
        val good=archive.readBytes()
        var invoked=false
        for(bytes in listOf(good.copyOf(4),good.copyOf(good.size-1),good+1.toByte(),
            good.copyOf().apply { this[8]=(this[8].toInt() xor 1).toByte() })) {
            archive.writeBytes(bytes)
            assertThrows(IOException::class.java) { BackupArchive.open(archive) { _,_ -> invoked=true } }
        }
        assertFalse(invoked)
    }

    private fun payload(block:DataOutputStream.()->Unit):DataInputStream {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use(block)
        return DataInputStream(bytes.toByteArray().inputStream())
    }

    @Test fun foreignPreferencesInvalidRangesAndDuplicateKeysRejected() {
        for(bytes in listOf(
            payload {writeInt(1);writeUTF("weatherKey");writeUTF("value")},
            payload {writeInt(1);writeUTF("ftp");writeInt(5000)},
            payload {writeInt(1);writeUTF("crr");writeFloat(Float.NaN)},
            payload {writeInt(2);repeat(2){writeUTF("theme");writeUTF("light")}},
            payload {writeInt(Int.MAX_VALUE)}
        ))assertThrows(IOException::class.java) {BackupSettings.read(bytes)}
    }

    @Test fun stagedCourseNamesAndLengthsAreBounded() {
        val id="01234567-0123-0123-0123-012345678901"
        for((name,size) in listOf("../outside" to 1,id to Int.MAX_VALUE,id to -1,id to 6)) {
            val root=temp.newFolder()
            val input=payload {writeUTF(name);writeInt(size);writeByte(1)}
            assertThrows(IOException::class.java) {BackupLibrary(root).stage(input,1,false)}
            assertFalse(root.resolve("outside.course").exists())
        }
    }

    @Test fun settingsSearchFindsMigration() {
        assertEquals(listOf(SettingItem.Backup),matchingSettings("换机"))
        assertEquals(listOf(SettingItem.Backup),matchingSettings("恢复 备份"))
    }
}
