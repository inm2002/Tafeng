package cn.roadmeter

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.abs

class TerrainElevationTest {
    @get:Rule val folder = TemporaryFolder()
    private fun route(vararg points: RoutePoint) = BikeCourse("测试路线", listOf(points.toList()))

    @Test fun rectangularCoverageIncludesInterpolationNeighboursAndWrapsAtTheDateLine() {
        val bounds=TerrainBounds(179.96,29.99,-179.96,30.01)
        val area=TerrainArea("crossing","日界线",bounds)
        assertEquals(setOf(4095,0),area.tiles.map { it.x }.toSet())
        for(lat in listOf(bounds.south,bounds.north)) for(lon in listOf(-180.0,bounds.west,bounds.east)) {
            terrainPixel(lat,lon)!!.visitPixels { tile,_,_,_ -> assertTrue(tile in area.tiles) }
        }
        // An exact tile edge still needs both neighbours to interpolate a boundary pixel.
        val edge=area.copy(bounds=TerrainBounds(0.0,0.0,.01,.01))
        assertTrue(edge.tiles.containsAll(listOf(TerrainTile(2047,2048),TerrainTile(2048,2047))))
        for(b in listOf(TerrainBounds(-180.0,-80.0,180.0,80.0),bounds.copy(north=91.0),
                bounds.copy(west=Double.NaN),bounds.copy(south=bounds.north))) {
            val result=terrainAreaManifest(area.copy(bounds=b))
            assertNotNull(result.issue);assertTrue(result.tiles.isEmpty())
        }
    }

    @Test fun savedAreaBorrowsOldCacheAndRoutesSurviveRemovingItsCoverage() = runBlocking {
        val library=CourseLibrary(folder.newFolder())
        val dir=folder.newFolder()
        val course=route(RoutePoint(30.01,120.05),RoutePoint(30.01,120.15))
        val entry=library.save(course)
        val area=TerrainArea("westlake","西湖",TerrainBounds(120.0,29.95,120.22,30.10),"zhejiang")
        val other=area.copy(id="east",name="东部",bounds=TerrainBounds(120.2,30.05,120.35,30.12))
        val bytes=png(opaque(128,7,0))
        fun store()=TerrainElevationStore(dir,::decode,{_,_->bytes})
        val s=store()
        val legacy=terrainManifest(course).tiles.first()
        java.io.File(dir,"${legacy.x}_${legacy.y}.png").writeBytes(bytes)
        assertTrue(s.inventory(library).areas.isEmpty())
        val plan=s.inspect(area)
        assertEquals(area.tiles.size-1,plan.missingTiles)
        assertEquals(plan.missingTiles*bytes.size.toLong(),plan.estimatedDownloadBytes)
        s.download(plan);s.download(s.inspect(other))
        val reopened=store()
        assertEquals(setOf(area,other),reopened.inventory(library).areas.toSet())
        assertTrue(reopened.inspect(area).managed)
        val borrowed=reopened.inspect(course,entry.id)
        assertEquals(0,borrowed.missingTiles)
        reopened.download(borrowed)
        val unlistRoute=reopened.inventory(library).removal(entry.id)
        assertTrue(unlistRoute.canRemove);assertEquals(0,unlistRoute.estimatedBytes)
        reopened.remove(library,unlistRoute)
        assertTrue(reopened.inspect(area).managed)
        // The route and the second area both protect existing files, even before the
        // rider chooses to add that route to the explicit download list.
        val inventory=reopened.inventory(library)
        val remove=inventory.removalForArea(area.id)
        assertEquals(area.tiles.intersect(terrainManifest(course).tiles+other.tiles),remove.common.keys)
        assertTrue(remove.files.isNotEmpty())
        reopened.remove(library,remove)
        assertEquals(0,reopened.inspect(course).missingTiles)
        assertEquals(0,reopened.inspect(other).missingTiles)
        assertFalse(reopened.inspect(area).managed)
        try { reopened.download(plan);fail("removed area must invalidate earlier approved requests") } catch (_:IOException) {}
    }

    @Test fun overlappingAreasCanBeUnlistedAtZeroBytesAndScopedCleanupRechecksOwners() = runBlocking {
        val dir=folder.newFolder();val library=CourseLibrary(folder.newFolder())
        val bytes=png(opaque(128,7,0))
        val s=TerrainElevationStore(dir,::decode,{_,_->bytes})
        val area=TerrainArea("lake","湖区",TerrainBounds(120.0,30.0,120.13,30.10))
        val others=area.copy(id="shore",name="湖岸")
        val far=TerrainTile(11,211)
        for(tile in area.tiles+far) java.io.File(dir,"${tile.x}_${tile.y}.png").writeBytes(bytes)
        val stale=s.inventory(library).removalForTiles(area.tiles)
        s.download(s.inspect(area));s.download(s.inspect(others))
        try {s.remove(library,stale);fail("new explicit owner must prevent a confirmed cache delete")} catch (_:IOException) {}
        val clean=s.inventory(library).removalForTiles(area.tiles)
        assertFalse(clean.canRemove);assertEquals(area.tiles,clean.common.keys)
        s.remove(library,s.inventory(library).removalForTiles(setOf(far)))
        assertNull(s.cachedTile(far.x,far.y))
        val unlist=s.inventory(library).removalForArea(area.id)
        assertTrue(unlist.canRemove);assertEquals(0,unlist.estimatedBytes)
        s.remove(library,unlist)
        assertEquals(listOf(others),s.inventory(library).areas)
        assertEquals(area.tiles,s.cachedTiles().toSet())
    }

    @Test fun interruptedAreaCanResumeOnReopenAndEmptyAreaCanBeUnlisted() = runBlocking {
        val dir=folder.newFolder();val library=CourseLibrary(folder.newFolder())
        val bytes=png(opaque(128,7,0))
        val area=TerrainArea("hill","山地",TerrainBounds(120.0,30.0,120.24,30.09))
        var fetched=0
        val partial=TerrainElevationStore(dir,::decode,{_,_-> if(++fetched==1) bytes else throw CancellationException("stop") })
        try {partial.download(partial.inspect(area));fail("cancel")} catch (_:CancellationException) {}
        var retry=0
        val resumed=TerrainElevationStore(dir,::decode,{_,_->retry++;bytes})
        val remaining=resumed.inspect(area)
        assertTrue(remaining.managed);assertEquals(area.tiles.size-1,remaining.missingTiles)
        resumed.download(remaining)
        assertEquals(remaining.missingTiles,retry);assertEquals(0,resumed.inspect(area).missingTiles)
        val empty=area.copy(id="overseas",bounds=TerrainBounds(32.2,1.0,32.24,1.02))
        try {partial.download(partial.inspect(empty));fail("cancel first tile")} catch (_:CancellationException) {}
        val removal=resumed.inventory(library).removalForArea(empty.id)
        assertTrue(removal.canRemove);assertTrue(removal.files.isEmpty())
        resumed.remove(library,removal)
        assertEquals(listOf(area),resumed.inventory(library).areas)
    }

    @Test fun profileCursorUsesTheDrawnHeightsAndTheSignedLocalGradient() {
        val samples=listOf(TerrainSample(0.0,100.0,0),TerrainSample(100.0,110.0,0),TerrainSample(200.0,100.0,0))
        val profile=TerrainProfile(samples,10.0,1.0,listOf(TerrainClimb(0.0,100.0,10.0,10.0)),
            doubleArrayOf(0.0,10.0,10.0),doubleArrayOf(0.0,100.0,200.0))
        assertEquals(TerrainReading(25.0,102.5,10.0,1),profile.readingAt(25.0))
        assertEquals(TerrainReading(150.0,105.0,-10.0,null),profile.readingAt(150.0))
        assertEquals(0.0,profile.readingAt(100.0)!!.gradePct!!,0.001)
        assertEquals(200.0,profile.readingAt(900.0)!!.distanceM,0.001)
    }

    @Test fun profileCursorLeavesGapsBlankAndDoesNotBridgeTrackBoundaries() {
        val profile=analyzeTerrain(listOf(TerrainSample(0.0,100.0,0),TerrainSample(50.0,null,0),
            TerrainSample(100.0,120.0,0),TerrainSample(100.0,200.0,1),TerrainSample(150.0,205.0,1)))
        assertNull(profile.readingAt(25.0)!!.elevationM)
        assertNull(profile.readingAt(75.0)!!.gradePct)
        assertEquals(200.0,profile.readingAt(100.0)!!.elevationM!!,0.001)
        assertEquals(10.0,profile.readingAt(100.0)!!.gradePct!!,0.001)
        assertNull(analyzeTerrain(emptyList()).readingAt(0.0))
    }

    @Test fun oldCacheOnReconstructedSectionsIsProtectedButDoesNotInventADownload() = runBlocking {
        val library = CourseLibrary(folder.newFolder())
        val raw = route(RoutePoint(30.241,120.11), RoutePoint(30.241,120.12))
        val entry = library.save(raw)
        val navigable = route(raw.segments.first().first(), RoutePoint(30.241,120.4))
        val extra = (terrainManifest(navigable).tiles - terrainManifest(raw).tiles).first()
        val directory = folder.newFolder()
        java.io.File(directory,"${extra.x}_${extra.y}.png").writeBytes(png(opaque(128,3,0)))
        val store = TerrainElevationStore(directory, ::decode, { _,_ -> error("local read") },
            courseForTerrain = { _, id -> navigable.takeIf { id == entry.id } })
        val inventory = store.inventory(library)
        assertTrue(inventory.removal(null).files.isEmpty())
        assertEquals(setOf(extra), inventory.removal(null).common.keys)
        assertEquals(1,inventory.unassignedTiles)
        assertTrue(inventory.managedRoutes.isEmpty())
        assertFalse(inventory.removal(entry.id).canRemove)
    }

    @Test fun explicitOwnersShareDataUnlistAtZeroBytesAndStillWorkOnReopen() = runBlocking {
        val library=CourseLibrary(folder.newFolder("library"))
        val short=route(RoutePoint(30.241,120.11),RoutePoint(30.241,120.12)).copy(name="短线")
        val long=route(RoutePoint(30.241,120.11),RoutePoint(30.241,120.4)).copy(name="长线")
        val shortEntry=library.save(short)
        val longEntry=library.save(long)
        val dir=folder.newFolder("existing-tiles")
        val tiles=terrainManifest(long).tiles
        val other=TerrainTile(10,11)
        val sample=png(opaque(128,3,0))
        for(tile in tiles+other) java.io.File(dir,"${tile.x}_${tile.y}.png").writeBytes(sample)
        val store=TerrainElevationStore(dir,::decode,{_,_->error("inventory never needs the network")})
        val snapshot=store.inventory(library)
        assertEquals(tiles+other,store.cachedTiles().toSet())
        assertEquals((tiles.size+1)*sample.size.toLong(),snapshot.totalBytes)
        val shared=terrainManifest(short).tiles
        assertTrue(shared.isNotEmpty() && tiles.containsAll(shared) && shared.size<tiles.size)
        assertEquals(setOf(other),snapshot.removal(null).files.keys)
        assertTrue(snapshot.managedRoutes.isEmpty())
        assertEquals(0L,store.download(store.inspect(long,longEntry.id)))
        assertEquals(0L,store.download(store.inspect(short,shortEntry.id)))
        val managed=store.inventory(library)
        assertEquals(2,managed.managedRoutes.size)
        assertEquals(sample.size.toLong(),managed.unassignedBytes)
        val removal=managed.removal(longEntry.id)
        assertEquals(shared,removal.common.keys)
        assertEquals(listOf("短线"),removal.usedBy)
        store.remove(library,removal)
        val after=store.inventory(library)
        assertEquals(shared+other,after.sizes.keys)
        assertEquals(0,store.inspect(short).missingTiles)
        val allShared=after.removal(shortEntry.id)
        assertTrue(allShared.canRemove)
        assertEquals(0L,allShared.estimatedBytes)
        store.remove(library,allShared)
        val restarted=TerrainElevationStore(dir,::decode,{_,_->error("must remain offline")})
        assertTrue(restarted.inventory(library).managedRoutes.isEmpty())
        assertFalse(restarted.inspect(short,shortEntry.id).managed)
        assertEquals(0,restarted.inspect(short,shortEntry.id).missingTiles)
        assertEquals(1.0,restarted.profile(restarted.inspect(short)).coverage,0.0)
        assertEquals(shared+other,restarted.inventory(library).sizes.keys)
        store.remove(library,store.inventory(library).removal(null))
        assertEquals(shared,store.cachedTiles().toSet())
        assertFalse(store.inventory(library).removal(null).canRemove)
    }

    @Test fun aNewRouteProtectsPreviouslyUnassociatedLegacyFilesBeforeConfirmation() = runBlocking {
        val library=CourseLibrary(folder.newFolder("library"))
        val dir=folder.newFolder("tiles")
        val course=route(RoutePoint(30.241,120.11),RoutePoint(30.241,120.12))
        val tile=terrainManifest(course).tiles.first()
        val legacy=java.io.File(dir,"${tile.x}_${tile.y}.png")
        legacy.writeBytes(png(opaque(128,3,0)))
        val store=TerrainElevationStore(dir,::decode,{_,_->error("local operation")})
        val stale=store.inventory(library).removal(null)
        library.save(course)
        try {store.remove(library,stale);fail("must re-confirm changed references")} catch(_:IOException){}
        assertTrue(legacy.exists())
    }

    @Test fun movingANeighbourOntoOwnedTilesWhileConfirmationIsOpenProtectsNewCoverage() = runBlocking {
        val library=CourseLibrary(folder.newFolder())
        val original=route(RoutePoint(30.241,120.11),RoutePoint(30.241,120.38))
        val elsewhere=route(RoutePoint(25.0,110.0),RoutePoint(25.0,110.13))
        val first=library.save(original)
        val second=library.save(elsewhere)
        var neighbour=elsewhere
        val sample=png(opaque(128,10,0))
        val store=TerrainElevationStore(folder.newFolder(),::decode,{_,_->sample},
            courseForTerrain={_,id-> if(id==second.id) neighbour else original})
        store.download(store.inspect(original,first.id))
        val stale=store.inventory(library).removal(first.id)
        assertTrue(stale.files.isNotEmpty())
        neighbour=original
        try { store.remove(library,stale);fail("changed geometry must require confirmation") } catch(_:IOException){}
        assertEquals(0,store.inspect(neighbour,second.id).missingTiles)
        assertTrue(store.inspect(original,first.id).managed)
        val updated=store.inventory(library).removal(first.id)
        assertEquals(0L,updated.estimatedBytes)
        store.remove(library,updated)
        assertEquals(0,store.inspect(neighbour,second.id).missingTiles)
    }

    @Test fun failedDownloadKeepsPartialOwnershipAndAPreviouslyApprovedSaveCannotIncreaseNetworkUse() = runBlocking {
        val library=CourseLibrary(folder.newFolder())
        val dir=folder.newFolder()
        val course=route(RoutePoint(30.05,120.0),RoutePoint(30.05,120.2))
        val id=library.save(course).id
        val good=png(opaque(128,12,0))
        var attempts=0
        val failing=TerrainElevationStore(dir,::decode,{_,_->if(++attempts==1) good else throw IOException("offline")})
        try { failing.download(failing.inspect(course,id));fail("partial transfer") } catch(_:IOException){}
        val loaded=mutableListOf<TerrainTile>()
        val retry=TerrainElevationStore(dir,::decode,{tile,_-> loaded+=tile; good})
        val partial=retry.inspect(course,id)
        assertTrue(partial.managed)
        val inventory=retry.inventory(library)
        assertEquals(partial.estimatedDownloadBytes,inventory.estimatedMissingBytes(inventory.managedRoutes.single()))
        assertEquals(partial.totalTiles-1,partial.missingTiles)
        val existing=retry.cachedTiles().toSet()
        retry.download(partial)
        assertEquals(partial.missingTiles,loaded.size)
        assertTrue(existing.intersect(loaded.toSet()).isEmpty())
        val complete=retry.inspect(course,id)
        retry.remove(library,retry.inventory(library).removal(id))
        val calls=loaded.size
        try { retry.download(complete);fail("no transfer was approved") } catch(_:IOException){}
        assertEquals(calls,loaded.size)
        assertFalse(retry.inspect(course,id).managed)
    }

    @Test fun deletingTheLibraryEntryLeavesReusableFilesAndDropsItsObsoleteClaim() = runBlocking {
        val dir=folder.newFolder()
        val library=CourseLibrary(folder.newFolder(),dir)
        val course=route(RoutePoint(30.241,120.11),RoutePoint(30.241,120.27))
        val id=library.save(course).id
        val good=png(opaque(128,12,0))
        val store=TerrainElevationStore(dir,::decode,{_,_->good},libraryForWrites=library)
        val oldPlan=store.inspect(course,id)
        store.download(oldPlan)
        assertTrue(library.remove(id))
        // Reimport immediately, without opening the storage or offline management screen.
        assertEquals(id,library.save(course).id)
        try { store.download(oldPlan);fail("outstanding request from deleted course") } catch(_:IOException){}
        assertFalse(store.inspect(course,id).managed)
        assertEquals(0,store.inspect(course,id).missingTiles)
        val unassigned=store.inventory(library)
        assertEquals(unassigned.totalBytes,unassigned.unassignedBytes)
        assertFalse(unassigned.removal(null).canRemove)
        assertEquals(0L,store.download(store.inspect(course,id)))
    }

    @Test fun removalWaitsForAnInFlightDownloadAndRechecksTheNewFiles() = runBlocking {
        val library=CourseLibrary(folder.newFolder())
        val dir=folder.newFolder()
        val course=route(RoutePoint(30.05,120.0),RoutePoint(30.05,120.25))
        val id=library.save(course).id
        val good=png(opaque(128,12,0))
        var calls=0
        val first=TerrainElevationStore(dir,::decode,{_,_->if(++calls==1)good else throw CancellationException()})
        try { first.download(first.inspect(course,id));fail() } catch(_:CancellationException){}
        val stale=first.inventory(library).removal(id)
        val started=CompletableDeferred<Unit>()
        val resume=CompletableDeferred<Unit>()
        val retry=TerrainElevationStore(dir,::decode,{_,_-> started.complete(Unit); resume.await(); good })
        val download=async { retry.download(retry.inspect(course,id)) }
        started.await()
        val clearing=async(start=CoroutineStart.UNDISPATCHED) { runCatching { first.remove(library,stale) } }
        resume.complete(Unit)
        download.await()
        assertTrue(clearing.await().exceptionOrNull() is IOException)
        val complete=first.inspect(course,id)
        assertEquals(0,complete.missingTiles)
        assertTrue(complete.managed)
    }

    @Test fun inFlightNetworkReplyCannotPublishAfterItsCourseIsDeleted() = runBlocking {
        val dir=folder.newFolder()
        val library=CourseLibrary(folder.newFolder(),dir)
        val course=route(RoutePoint(30.05,120.0),RoutePoint(30.05,120.25))
        val id=library.save(course).id
        val started=CompletableDeferred<Unit>()
        val resume=CompletableDeferred<Unit>()
        val good=png(opaque(128,12,0))
        val store=TerrainElevationStore(dir,::decode,{_,_-> started.complete(Unit);resume.await();good },libraryForWrites=library)
        val download=async { runCatching { store.download(store.inspect(course,id)) } }
        started.await()
        assertTrue(library.remove(id))
        assertEquals(id,library.save(course).id)
        resume.complete(Unit)
        assertTrue(download.await().exceptionOrNull() is IOException)
        assertTrue(store.cachedTiles().isEmpty())
        assertFalse(store.inspect(course,id).managed)
    }
    private fun opaque(red: Int, green: Int, blue: Int) = (255 shl 24) or (red shl 16) or (green shl 8) or blue
    private fun png(color: Int, size: Int = 256): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        output.writeLong(-8552249625308161526L)
        fun block(name: String, body: ByteArray) {
            val kind = name.toByteArray(Charsets.US_ASCII)
            output.writeInt(body.size)
            output.write(kind)
            output.write(body)
            val crc = CRC32().apply { update(kind); update(body) }
            output.writeInt(crc.value.toInt())
        }
        val ihdr = ByteArrayOutputStream()
        DataOutputStream(ihdr).use { header ->
            header.writeInt(size)
            header.writeInt(size)
            header.write(byteArrayOf(8, 2, 0, 0, 0))
        }
        block("IHDR", ihdr.toByteArray())
        val compressed = ByteArrayOutputStream()
        val row = ByteArray(1 + size * 3)
        for (x in 0 until size) {
            row[1 + 3 * x] = (color ushr 16).toByte()
            row[2 + 3 * x] = (color ushr 8).toByte()
            row[3 + 3 * x] = color.toByte()
        }
        DeflaterOutputStream(compressed).use { stream -> repeat(size) { stream.write(row) } }
        block("IDAT", compressed.toByteArray())
        block("IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    /** Test tiles use one constant RGB colour, one IDAT and PNG filter zero. */
    private fun decode(bytes: ByteArray): IntArray? {
        if (!validTerrainPng(bytes)) return null
        val input = DataInputStream(ByteArrayInputStream(bytes, 33, bytes.size - 33))
        val length = input.readInt()
        if (input.readInt() != 0x49444154) return null
        val compressed = ByteArray(length).also { input.readFully(it) }
        val data = InflaterInputStream(ByteArrayInputStream(compressed))
        return data.use {
            if (it.read() != 0) return null
            val color = opaque(it.read(), it.read(), it.read())
            IntArray(256 * 256) { color }
        }
    }

    @Test fun pngChecksDimensionsWholePayloadCrcAndEncodedHeight() {
        val good = png(opaque(137, 219, 68))
        assertTrue(validTerrainPng(good))
        assertEquals(2523.265625, terrainElevation(opaque(137, 219, 68))!!, 0.0)
        assertEquals(0.0, terrainElevation(opaque(128, 0, 0))!!, 0.0)
        assertNull(terrainElevation(0))
        assertNull(terrainElevation(opaque(0, 0, 0)))
        assertFalse(validTerrainPng(good.copyOf(good.size - 1)))
        assertFalse(validTerrainPng(good.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }))
        assertFalse(validTerrainPng(png(opaque(128, 0, 0), 32)))
    }

    @Test fun manifestSamplesSparseEdgesAcrossDatelineAndHonorsLimits() {
        val short = terrainManifest(route(RoutePoint(30.0, 179.995), RoutePoint(30.0, -179.995)))
        assertNull(short.issue)
        assertTrue(short.points.size in 25..50)
        assertEquals(setOf(0, 4095), short.tiles.map { it.x }.toSet())
        assertTrue(short.points.zipWithNext().all { (a,b) -> b.distanceM - a.distanceM in 0.0..30.01 })
        assertNotNull(terrainManifest(route(RoutePoint(30.0, 0.0), RoutePoint(30.0, 170.0))).issue)
        val polar = terrainManifest(route(RoutePoint(87.0, 1.0), RoutePoint(87.0, 1.01)))
        assertNotNull(polar.issue)
        assertTrue(polar.tiles.isEmpty())
        val discontinuous = terrainManifest(BikeCourse("断轨", listOf(
            listOf(RoutePoint(1.0, 1.0), RoutePoint(1.001, 1.0)),
            listOf(RoutePoint(30.0, 120.0), RoutePoint(30.001, 120.0)))))
        assertTrue(discontinuous.points.last().distanceM in 215.0..230.0)
        assertEquals(discontinuous.points.last { it.segment == 0 }.distanceM,
            discontinuous.points.first { it.segment == 1 }.distanceM, .001)
    }

    @Test fun denseLegacyTrackAndZeroLengthSectionsDoNotInflateDownloads() {
        val dense = List(99_990) { i -> RoutePoint(30.0, 120.0 + i * .0000001) }
        val course = BikeCourse("密集采样", listOf(
            List(5) { RoutePoint(10.0, 10.0) }, dense, List(5) { dense.last() }))
        val manifest = terrainManifest(course)
        val sparse = terrainManifest(route(dense.first(), dense.last()))
        assertNull(manifest.issue)
        assertEquals(sparse.tiles, manifest.tiles)
        assertEquals(sparse.points.size, manifest.points.size)
        assertTrue(manifest.points.size in 25..50)
        assertTrue(manifest.points.all { it.segment == 1 })
        val join = terrainManifest(BikeCourse("连续端点", listOf(
            listOf(dense.first(), dense.last()), listOf(dense.last(), dense.first()))))
        assertEquals(join.points.last { it.segment == 0 }.distanceM, join.points.first { it.segment == 1 }.distanceM, .001)
        assertEquals(sparse.tiles, join.tiles)
    }

    @Test fun bilinearPixelsWrapAndFractionsSumToOne() {
        val p = terrainPixel(0.0, 180.0)!!
        var total = 0.0
        val columns = mutableSetOf<Int>()
        p.visitPixels { tile, x, y, weight ->
            columns += tile.x
            assertTrue(x in 0..255 && y in 0..255)
            total += weight
        }
        assertEquals(setOf(0, 4095), columns)
        assertEquals(1.0, total, 1e-9)
    }

    @Test fun computesSustainedClimbAndFractionalRemainingWithoutCountingJitter() {
        val sample = (0..30).map {
            TerrainSample(it * 30.0, if (it >= 20) 130.0 - (it - 20) * 2 else 100.0 + it * 1.5, 0)
        }
        val report = analyzeTerrain(sample)
        val climb = report.climbs.single()
        assertEquals(0.0, climb.startM, 0.0)
        assertEquals(600.0, climb.endM, 0.0)
        assertEquals(1.0, report.coverage, 0.0)
        assertEquals(5.0, climb.averageGradePct, .3)
        assertEquals(climb.gainM, report.remainingAscentM(0.0, climb.endM)!!, .001)
        val remainder = report.remainingAscentM(315.0, climb.endM)!!
        assertTrue(abs(remainder - 14) < 2)
        assertNull(report.currentClimb(climb.endM))
        assertEquals(climb, report.currentClimb(10.0))
        val flat = analyzeTerrain((0..80).map { TerrainSample(it * 30.0, 10.0 + it % 2, 0) })
        assertEquals(0.0, flat.totalAscentM!!, 0.0)
        assertTrue(flat.climbs.isEmpty())
    }

    @Test fun interpolatedGapsAndDisconnectedSegmentsNeverGainElevation() {
        val samples = listOf(TerrainSample(0.0, 2.0, 0), TerrainSample(30.0, 7.0, 0),
            TerrainSample(60.0, null, 0), TerrainSample(90.0, 110.0, 0), TerrainSample(90.0, 350.0, 1),
            TerrainSample(120.0, 356.0, 1))
        val report = analyzeTerrain(samples)
        assertEquals(11.0, report.totalAscentM!!, 0.0)
        assertEquals(.5, report.coverage, 0.0)
        assertNull(report.remainingAscentM(20.0, 100.0))
        assertEquals(3.0, report.remainingAscentM(105.0, 120.0)!!, 0.0)
        assertNull(analyzeTerrain(samples.map { it.copy(elevationM = null) }).totalAscentM)
    }

    @Test fun cacheSurvivesCancellationAndRejectsInvalidRefresh() = runBlocking {
        val directory = folder.newFolder()
        val good = png(opaque(128, 96, 0))
        var cancelAfterFirst = true
        var invalid = false
        var calls = 0
        val store = TerrainElevationStore(directory, ::decode, load = { _, budget ->
            calls++
            if (cancelAfterFirst && calls == 2) throw CancellationException("中断")
            if (invalid) byteArrayOf(1, 2, 3) else good.also { budget.check(it.size.toLong()); budget.bytes += it.size }
        })
        val route = route(RoutePoint(30.05, 120.0), RoutePoint(30.05, 120.2))
        val plan = store.inspect(route)
        assertTrue(plan.totalTiles >= 2)
        val before = TerrainElevationStore.revision.value
        try { store.download(plan); fail("应当取消") } catch (_: CancellationException) {}
        assertTrue(TerrainElevationStore.revision.value > before)
        val partial = store.inspect(route)
        assertEquals(plan.totalTiles - 1, partial.missingTiles)
        assertEquals(good.size.toLong(), partial.cachedBytes)
        cancelAfterFirst = false
        assertEquals(partial.missingTiles * good.size.toLong(), store.download(partial))
        val all = store.inspect(route)
        assertEquals(0L, all.estimatedDownloadBytes)
        val callsAfterDownload = calls
        assertEquals(0L, store.download(all))
        val report = store.profile(all)
        assertEquals(callsAfterDownload, calls)
        assertEquals(1.0, report.coverage, 1e-9)
        assertEquals(96.0, report.samples.first().elevationM!!, 1e-8)
        invalid = true
        try { store.refresh(all); fail("应当拒绝坏图") } catch (_: IOException) {}
        assertEquals(0, store.inspect(route).missingTiles)
        assertEquals(0.0, store.profile(all).totalAscentM!!, .001)
        assertTrue(directory.listFiles()!!.all { it.extension == "png" })
    }
    @Test fun interruptedTransfersCountBytesAgainstOneRefreshBudgetAndPreservePreviousFiles() = runBlocking {
        val directory = folder.newFolder()
        val good = png(opaque(128, 10, 0))
        var attempts = 0
        var interrupt = false
        val store = TerrainElevationStore(directory, ::decode, load = { _, budget ->
            if (interrupt) {
                attempts++
                val size = if (attempts == 1) budget.limit else 1L
                budget.check(size)
                budget.bytes += size
                throw IOException("连接中断")
            } else good.also { budget.check(it.size.toLong()); budget.bytes += it.size }
        })
        val route = route(RoutePoint(30.05, 120.0),RoutePoint(30.05, 120.01))
        store.download(store.inspect(route))
        val before = store.inspect(route)
        assertEquals(0L, before.maxDownloadBytes)
        assertEquals(before.totalTiles.toLong() * terrainTileByteLimit, before.maxRefreshBytes)
        val bytes = before.cachedBytes
        interrupt = true
        try { store.refresh(before); fail("应当中断") } catch (_: IOException) {}
        assertEquals(2, attempts)
        assertEquals(bytes, store.inspect(route).cachedBytes)
        assertEquals(0, store.inspect(route).missingTiles)
    }

    @Test fun oneUnavailableHostSwitchesTheBatchToTheOfficialBackup() = runBlocking {
        val good = png(opaque(128, 10, 0))
        var mainRequests = 0
        var backupRequests = 0
        val store = TerrainElevationStore(folder.newFolder(), ::decode,
            load = { _, _ -> mainRequests++; throw IOException("DNS error") },
            backup = { _, budget -> backupRequests++; budget.check(good.size.toLong()); budget.bytes += good.size; good })
        val route = route(RoutePoint(30.05, 120.0), RoutePoint(30.05, 120.2))
        val plan = store.inspect(route)
        assertTrue(plan.totalTiles > 1)
        assertEquals(plan.totalTiles * good.size.toLong(), store.download(plan))
        assertEquals(1, mainRequests)
        assertEquals(plan.totalTiles, backupRequests)
        assertEquals(0, store.inspect(route).missingTiles)
    }

}
