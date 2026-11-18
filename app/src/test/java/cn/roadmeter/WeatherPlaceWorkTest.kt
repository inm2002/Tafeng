package cn.roadmeter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class WeatherPlaceWorkTest {
    private fun forecast(id:Long,lat:Double=30.24)=WeatherSnapshot(lat,120.14,id,
        WeatherHour(id,16.0,null,null,null,0),emptyList())

    @Test fun olderLookupCannotOverwriteNewWeatherAndNewestForecastIsNamedWithoutAnotherRefresh()=runBlocking {
        val old=forecast(1000)
        val newest=forecast(3000,31.2)
        var current=old
        val first=CompletableDeferred<WeatherSnapshot>()
        val calls=mutableListOf<Long>()
        val applied=mutableListOf<Long>()
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            drainLatestWeatherPlace({current},{true},{ target ->
                calls+=target.fetchedAtMs
                if(target==old)first.await() else target.copy(placeLabel="新地点")
            },{ value -> current=value;applied+=value.fetchedAtMs },{ throw AssertionError(it) })
        }
        current=forecast(2000)
        current=newest
        first.complete(old.copy(placeLabel="旧地点"))
        withTimeout(2000) { job.join() }
        assertEquals(listOf(1000L,3000L),calls)
        assertEquals(listOf(3000L),applied)
        assertEquals(newest.copy(placeLabel="新地点"),current)
    }

    @Test fun missingNameAndThrownErrorEachStopAfterOneAttemptForTheSameSnapshot()=runBlocking {
        val current=forecast(1000)
        var missingAttempts=0
        drainLatestWeatherPlace({current},{true},{missingAttempts++;it},{},{throw AssertionError(it)})
        assertEquals(1,missingAttempts)
        var thrownAttempts=0
        var failures=0
        drainLatestWeatherPlace({current},{true},{thrownAttempts++;throw IllegalStateException("offline")},{},{failures++})
        assertEquals(1,thrownAttempts)
        assertEquals(1,failures)
    }

    @Test fun failureOfOldLookupStillAllowsTheNewForecastToResolve()=runBlocking {
        var current=forecast(1000)
        val first=CompletableDeferred<Unit>()
        val calls=mutableListOf<Long>()
        var failures=0
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            drainLatestWeatherPlace({current},{true},{ target ->
                calls+=target.fetchedAtMs
                if(target.fetchedAtMs==1000L) { first.await();throw IllegalStateException("old lookup failed") }
                target.copy(placeLabel="已识别")
            },{current=it},{failures++})
        }
        current=forecast(2000)
        first.complete(Unit)
        withTimeout(2000) { job.join() }
        assertEquals(listOf(1000L,2000L),calls)
        assertEquals(1,failures)
        assertEquals("已识别",current.placeLabel)
    }

    @Test fun revokedPermissionStopsPublishingAndDoesNotStartQueuedLocation()=runBlocking {
        var current=forecast(1000)
        var allowed=true
        val first=CompletableDeferred<WeatherSnapshot>()
        var calls=0
        var applied=0
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            drainLatestWeatherPlace({current},{allowed},{calls++;first.await()},{applied++},{throw AssertionError(it)})
        }
        current=forecast(2000)
        allowed=false
        first.complete(forecast(1000).copy(placeLabel="旧地点"))
        withTimeout(2000) { job.join() }
        assertEquals(1,calls)
        assertEquals(0,applied)
    }

    @Test fun cancellationDoesNotTurnIntoALookupFailureOrStartAnotherRequest()=runBlocking {
        var current=forecast(1000)
        var calls=0
        var failures=0
        var applied=0
        val pending=CompletableDeferred<WeatherSnapshot>()
        val job=launch(start=CoroutineStart.UNDISPATCHED) {
            drainLatestWeatherPlace({current},{true},{calls++;pending.await()},{applied++},{failures++})
        }
        current=forecast(2000)
        job.cancelAndJoin()
        assertEquals(1,calls)
        assertEquals(0,failures)
        assertEquals(0,applied)
    }

    @Test fun wronglyIdentifiedResolverResultIsNotPublishedAndCannotSpin()=runBlocking {
        val current=forecast(1000)
        var calls=0
        var applied=0
        drainLatestWeatherPlace({current},{true},{calls++;forecast(2000).copy(placeLabel="错误结果")},{applied++},{throw AssertionError(it)})
        assertEquals(1,calls)
        assertEquals(0,applied)
    }
}
