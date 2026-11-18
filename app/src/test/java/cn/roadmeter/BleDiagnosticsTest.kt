package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class BleDiagnosticsTest {
    private class Sink : DiagnosticSink {
        val records=mutableListOf<Pair<String,Map<String,Any?>>>()
        override fun event(category:String,action:String,fields:Map<String,Any?>) { records+=action to fields }
        fun event(action:String)=records.last { it.first==action }.second
    }
    private class Radio : BlePlatform {
        var time=1000L
        var advertisement:((Advertisement)->Unit)?=null
        val links=mutableListOf<GattEvents>()
        override fun now()=time
        override fun later(delayMs:Long,run:()->Unit)=Cancel {}
        override fun remembered(role:String):BleDevice?=null
        override fun remember(role:String,device:BleDevice?) {}
        override fun scan(result:(Advertisement)->Unit,failed:(Int)->Unit):Cancel { advertisement=result;return Cancel {} }
        override fun connect(profile:SensorProfile,address:String,events:GattEvents):GattConnection {
            links+=events
            return object:GattConnection {
                override fun discover() {}
                override fun enableNotifications() {}
                override fun writeCccd(value:ByteArray) {}
                override fun close() {}
            }
        }
    }

    @Test fun compatibleOnlyScanRawReceiptParsingAndStaleStateAreVisible() {
        val radio=Radio();val sink=Sink();val ble=Ble(radio,{},sink)
        ble.scan()
        radio.advertisement!!(Advertisement("Nearby speaker","AA:BB:CC:00:00:09",emptySet()))
        assertFalse(sink.records.any { it.first=="compatible_advertisement" })
        radio.advertisement!!(Advertisement("4iiii Precision","AA:BB:CC:00:00:01",setOf(powerProfile.service)))
        assertEquals("power",sink.event("compatible_advertisement")["role"])
        ble.select("power","AA:BB:CC:00:00:01")
        val events=radio.links.last()
        events.connected();events.services(true);events.subscribed(true)
        events.notificationAt(byteArrayOf(0,0,-19,0),998)
        assertEquals(237,ble.power)
        assertEquals("0000ED00",sink.event("notification")["rawHex"])
        assertEquals(998L,sink.event("measurement")["receivedElapsedMs"])
        assertEquals(237,sink.event("measurement")["powerW"])
        events.notification(byteArrayOf(0));assertTrue(sink.records.any { it.first=="invalid_packet" })
        radio.time=7000;assertEquals("数据中断",ble.powerStatus);assertEquals("数据中断",ble.powerStatus)
        assertEquals(1,sink.records.count { it.first=="stale" })
    }

    @Test fun oldCallbacksKeepOriginalDeviceIdentityAndThrowingSinkCannotBreakBle() {
        val radio=Radio();val sink=Sink();val ble=Ble(radio,{},sink)
        ble.select("power","AA:BB:CC:00:00:01");val old=radio.links.last()
        ble.select("power","AA:BB:CC:00:00:02")
        old.connected()
        assertEquals("AA:BB:CC:00:00:01",sink.event("old_callback")["address"])
        assertNotEquals(sink.event("old_callback")["callbackGeneration"],sink.event("old_callback")["generation"])
        val safe=Ble(radio,{},object:DiagnosticSink {
            override fun event(category:String,action:String,fields:Map<String,Any?>) { throw IllegalStateException("disk failure") }
        })
        safe.select("hr","AA:BB:CC:00:00:03")
        val heart=radio.links.last();heart.connected();heart.services(true);heart.subscribed(true)
        heart.notification(byteArrayOf(0,150.toByte()))
        assertEquals(150,safe.hr)
    }
}
