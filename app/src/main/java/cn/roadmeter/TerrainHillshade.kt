package cn.roadmeter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import kotlin.math.*

/** Northwest light, transparent on level ground so roads and labels remain legible. */
internal fun hillshade(pixels:IntArray, size:Int, metersPerPixel:Double):IntArray {
    require(size>1 && pixels.size==size*size && metersPerPixel>0)
    val heights=FloatArray(pixels.size) { i -> terrainElevation(pixels[i])?.toFloat() ?: Float.NaN }
    return IntArray(pixels.size) { i ->
        val x=i%size
        val y=i/size
        fun difference(left:Int,right:Int,meters:Double):Double {
            val a=heights[left]
            val b=heights[right]
            return if(a.isFinite() && b.isFinite()) (b-a)/meters else 0.0
        }
        val west=max(0,x-1)
        val east=min(size-1,x+1)
        val north=max(0,y-1)
        val south=min(size-1,y+1)
        if(!heights[i].isFinite()) 0 else {
            val dx=difference(y*size+west,y*size+east,(east-west)*metersPerPixel)
            val dy=difference(north*size+x,south*size+x,(south-north)*metersPerPixel)
            val light=(0.5*dx + 0.5*dy + 0.70710678)/sqrt(1 + dx*dx + dy*dy) - 0.70710678
            val alpha=(abs(light)*178).roundToInt().coerceIn(0,110)
            (alpha shl 24) or (if(light < 0) 0x25333a else 0xffefcb)
        }
    }
}

internal object TerrainShadeTiles {
    private data class Key(val x:Int,val y:Int,val updated:Long,val size:Long)
    private val cache=object:LruCache<Key,ByteArray>(4*1024*1024) {
        override fun sizeOf(key:Key,value:ByteArray)=value.size
    }
    private val transparent by lazy {
        val bitmap=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888)
        try { png(bitmap) } finally {bitmap.recycle()}
    }
    private fun png(bitmap:Bitmap)=ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.PNG,100,out)
        out.toByteArray()
    }
    @Synchronized fun read(store:TerrainElevationStore,x:Int,y:Int):ByteArray {
        if(x !in 0..4095 || y !in 0..4095)return transparent
        val file=store.cachedTile(x,y) ?: return transparent
        val key=Key(x,y,file.lastModified(),file.length())
        cache.get(key)?.let {return it}
        val bmp=BitmapFactory.decodeFile(file.path) ?: return transparent
        try {
            if(bmp.width!=256 || bmp.height!=256)return transparent
            val data=IntArray(256*256)
            bmp.getPixels(data,0,256,0,0,256,256)
            val scale=156543.03392804097/(4096.0*cosh(PI*(1-2*(y+.5)/4096.0)))
            val shade=Bitmap.createBitmap(hillshade(data,256,scale),256,256,Bitmap.Config.ARGB_8888)
            try { return png(shade).also {cache.put(key,it)} } finally {shade.recycle()}
        } finally {bmp.recycle()}
    }
}
