package cn.roadmeter

import cn.roadmeter.ProjectUpdates.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class ProjectUpdatesTest {
    @Test fun releaseNoteLinksOpenThePublishedVersion() {
        val tag = "v1.0.8"
        val manual = "${ProjectUpdates.repository}/blob/$tag/docs/riding.md"
        assertEquals(manual, releaseNoteLink(tag, manual))
        assertEquals(manual, releaseNoteLink(tag, "docs/riding.md"))
        assertEquals("${ProjectUpdates.releases}/tag/$tag#install", releaseNoteLink(tag, "#install"))
        assertNull(releaseNoteLink(tag, "file:///sdcard/private"))
        assertNull(releaseNoteLink(tag, "intent://open"))
        assertNull(releaseNoteLink(tag, ""))
    }
    @get:Rule val folder=TemporaryFolder()

    @Test fun installRequiresExactSignerSetPackageAndBothGreaterCodeAndPublishedVersion() {
        val local=ProjectUpdates.PackageIdentity("cn.roadmeter","1.0.9-beta8",43,setOf("release-A","release-B"))
        val next=local.copy(version="1.0.9",code=45,signers=setOf("release-B","release-A"))
        ProjectUpdates.verifyIdentity(local,next,"v1.0.9")
        for(bad in listOf(next.copy(name="cn.roadmeter.showcase"),next.copy(signers=setOf("debug")),
            next.copy(signers=setOf("release-A")),next.copy(signers=emptySet()),next.copy(code=43),
            next.copy(code=42),next.copy(version="1.0.8"),next.copy(version="1.0.9-beta9"))) {
            assertThrows(IOException::class.java) { ProjectUpdates.verifyIdentity(local,bad,"v1.0.9") }
        }
        assertThrows(IOException::class.java) {ProjectUpdates.verifyIdentity(local.copy(signers=emptySet()),next,"v1.0.9")}
        assertThrows(IOException::class.java) {ProjectUpdates.verifyIdentity(local.copy(version="1.1.0"),next,"v1.0.9")}
    }

    @Test fun startupBackoffManualRetryAndReminderUseIndependentClocks() {
        val start=86_400_000L*200
        val day=86_400_000L
        assertTrue(ProjectUpdates.shouldCheck(start,0,true,false))
        assertFalse(ProjectUpdates.shouldCheck(start+day-1,start,true,false))
        assertTrue(ProjectUpdates.shouldCheck(start+day,start,true,false))
        assertTrue(ProjectUpdates.shouldCheck(start+1,start,true,true))
        assertFalse(ProjectUpdates.shouldCheck(start+3_599_999,start,false,false))
        assertTrue(ProjectUpdates.shouldCheck(start+3_600_000,start,false,false))
        assertTrue(ProjectUpdates.shouldCheck(start-1,start,true,false))
        val until=ProjectUpdates.remindAfter(start)
        assertFalse(ProjectUpdates.shouldNotify("v1.2.0","v1.2.0",until,until-1))
        assertTrue(ProjectUpdates.shouldNotify("v1.2.0","v1.2.0",until,until))
        assertTrue(ProjectUpdates.shouldNotify("v1.2.1","v1.2.0",until,start))
    }

    @Test fun cancellationShortReadBadDigestAndRejectedSignaturePreserveOldFileAndAllowRetry()=runBlocking {
        val dir=folder.newFolder("update")
        val old=File(dir,"Tafeng.apk").apply{writeText("previous")}
        val payload=ByteArray(155_001){(it%251).toByte()}
        val digest=MessageDigest.getInstance("SHA-256").digest(payload).joinToString(""){"%02x".format(it)}
        val asset=ProjectUpdates.Asset("https://example.invalid/test.apk",payload.size.toLong(),digest)
        suspend fun receive(bytes:ByteArray=payload, selection:ProjectUpdates.Asset=asset,
                            rejectSigner:Boolean=false, cancel:Boolean=false) =
            ProjectUpdates.receiveApk(dir,selection,bytes.inputStream(),{ file ->
                ProjectUpdates.verifyBytes(file,selection)
                if(rejectSigner)throw IOException("签名不匹配")
            }) { if(cancel)throw CancellationException() }
        for(attempt in 0..4) {
            try {
                when(attempt) {
                    0->receive(cancel=true)
                    1->receive(payload.copyOf(400))
                    2->receive(selection=asset.copy(sha256="a".repeat(64)))
                    3->receive(rejectSigner=true)
                    else->receive(selection=asset.copy(size=payload.size-1L))
                }
                throw AssertionError("invalid transfer published")
            }catch(_:IOException){}catch(_:CancellationException){}
            assertEquals("previous",old.readText())
            assertEquals(listOf("Tafeng.apk"),dir.list()?.toList())
        }
        assertArrayEquals(payload,receive().readBytes())
        assertEquals(listOf("Tafeng.apk"),dir.list()?.toList())
    }
    @Test fun betaCanUpgradeToItsStableReleaseWithoutDowngradePrompts() {
        assertEquals(Status.AVAILABLE, ProjectUpdates.compare("1.0.9-beta1", "v1.0.9"))
        assertEquals(Status.AHEAD, ProjectUpdates.compare("1.0.9-beta1", "v1.0.8"))
        assertEquals(Status.CURRENT, ProjectUpdates.compare("1.0.9+36", "v1.0.9"))
    }

    @Test fun comparesNumericComponentsAndAcceptsOnlyStableRemoteVersions() {
        assertEquals(Status.AVAILABLE, ProjectUpdates.compare("1.9.19", "v1.10.0"))
        assertEquals(Status.AHEAD, ProjectUpdates.compare("2.0.0", "v1.99.99"))
        assertNull(ProjectUpdates.compare("dev", "v1.0.9"))
        assertNull(ProjectUpdates.compare("1.0.8", "1.0.9-rc.2"))
        assertNull(ProjectUpdates.compare("1.0.8", "v1.0.9/other"))
    }
    @Test fun acceptsOnlyOfficialVersionedAndroidAssetsWithValidMetadata() {
        val url="https://github.com/inm2002/Tafeng/releases/download/v1.1.0/Tafeng.apk"
        fun asset(link:String=url, size:Long=32, digest:String?=null)=
            ProjectUpdates.apkAsset("v1.1.0","Tafeng.apk",link,size,digest)
        assertEquals(32L,asset()?.size)
        assertEquals("a".repeat(64),asset(digest="sha256:"+"A".repeat(64))?.sha256)
        assertNull(asset(url.replace("https:","http:")))
        assertNull(asset(url.replace("github.com","github.com.example.org")))
        assertNull(asset(url.replace("v1.1.0","v1.0.0")))
        assertNull(asset(url+"?file=another"))
        assertNull(asset(size=0))
        assertNull(asset(digest="sha256:broken"))
    }
}
