package com.oclock.liquidglass

import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Keeps the actual app's glyph. No invented logos, downloaded packs or UI-thread pixel work. */
internal object LauncherIconStyler {
    const val SIZE = 128
    fun create(resources: Resources, original: Drawable): BitmapDrawable {
        val glyph = if (original is AdaptiveIconDrawable) {
            if (Build.VERSION.SDK_INT >= 33) original.monochrome ?: original.foreground else original.foreground
        } else original
        val raw = Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888)
        glyph.setBounds(0,0,SIZE,SIZE); glyph.draw(Canvas(raw))
        val pixels = IntArray(SIZE*SIZE); raw.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
        val alpha = mask(pixels,SIZE,SIZE)
        var left=SIZE; var top=SIZE; var right=0; var bottom=0
        for (y in 0 until SIZE) for (x in 0 until SIZE) if (alpha[y*SIZE+x] > 24) {
            left=min(left,x); right=max(right,x+1); top=min(top,y); bottom=max(bottom,y+1)
        }
        for (i in pixels.indices) {
            val y=i/SIZE
            // A small white-to-pearl tonal roll gives the glyph its own embossed light.
            val shade=(255-y*30/SIZE).coerceIn(225,255)
            pixels[i]=Color.argb(alpha[i],shade,shade,shade)
        }
        raw.setPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
        val result=Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888)
        if (right>left && bottom>top) {
            val scale=(SIZE*.91f)/max(right-left,bottom-top)
            val dw=(right-left)*scale; val dh=(bottom-top)*scale
            Canvas(result).drawBitmap(raw,Rect(left,top,right,bottom),RectF((SIZE-dw)/2,(SIZE-dh)/2,(SIZE+dw)/2,(SIZE+dh)/2),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        raw.recycle()
        return BitmapDrawable(resources,result)
    }
    /** Edge-connected, near-uniform legacy backplates are removed, never the enclosed glyph. */
    fun mask(pixels: IntArray, w: Int, h: Int): IntArray {
        require(w>0 && h>0 && pixels.size==w*h)
        val background=BooleanArray(pixels.size)
        val corners=intArrayOf(pixels[0],pixels[w-1],pixels[(h-1)*w],pixels.last())
        fun distance(a:Int,b:Int)=max(abs(Color.red(a)-Color.red(b)),max(abs(Color.green(a)-Color.green(b)),abs(Color.blue(a)-Color.blue(b))))
        val ix=(w/12).coerceAtMost(w-1); val iy=(h/12).coerceAtMost(h-1)
        val edges=intArrayOf(pixels[iy*w+w/2],pixels[(h-1-iy)*w+w/2],pixels[(h/2)*w+ix],pixels[(h/2)*w+w-1-ix])
        fun uniform(samples:IntArray)=samples.all { Color.alpha(it)>230 && distance(it,samples[0])<32 }
        val base=if(uniform(corners)) corners[0] else edges[0]
        val opaquePlate=uniform(corners) || uniform(edges)
        if (opaquePlate) {
            val queue=IntArray(pixels.size); var read=0; var end=0
            fun offer(i:Int) { if (!background[i] && distance(pixels[i],base)<42) { background[i]=true; queue[end++]=i } }
            for (x in 0 until w) { offer(x); offer((h-1)*w+x) }
            for (y in 0 until h) { offer(y*w); offer(y*w+w-1) }
            while (read<end) {
                val i=queue[read++]; val x=i%w; val y=i/w
                if(x>0) offer(i-1); if(x<w-1) offer(i+1); if(y>0) offer(i-w); if(y<h-1) offer(i+w)
            }
        }
        var low=255; var high=0
        fun luma(c:Int)=(Color.red(c)*54+Color.green(c)*183+Color.blue(c)*19)/256
        for(i in pixels.indices) if(!background[i] && Color.alpha(pixels[i])>64) { val l=luma(pixels[i]); low=min(low,l); high=max(high,l) }
        val tonal=high-low>70 && !opaquePlate
        return IntArray(pixels.size) { i ->
            if(background[i] || (opaquePlate && distance(pixels[i],base)<42)) 0 else {
                val a=Color.alpha(pixels[i])
                if (tonal) (a*(.34f+.66f*(luma(pixels[i])-low)/(high-low).coerceAtLeast(1))).toInt().coerceIn(0,255) else a
            }
        }
    }
}
