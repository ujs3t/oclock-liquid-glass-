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
    const val SIZE = 192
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
        return BitmapDrawable(resources,roundedSquare(result))
    }
    private fun roundedSquare(source: Bitmap): Bitmap {
        val out=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader=BitmapShader(source,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
        val radius=min(source.width,source.height)*.26f
        Canvas(out).drawRoundRect(0f,0f,source.width.toFloat(),source.height.toFloat(),radius,radius,paint)
        source.recycle()
        return out
    }
    /** Original installed artwork, including its own adaptive plate, with alpha-clipped inner light only. */
    fun original(resources: Resources, original: Drawable): BitmapDrawable {
        val bitmap=Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888)
        original.setBounds(0,0,SIZE,SIZE); original.draw(Canvas(bitmap))
        val masked=roundedSquare(bitmap)
        val pixels=IntArray(SIZE*SIZE); masked.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
        val result=originalWithInnerLight(pixels,SIZE,SIZE)
        masked.setPixels(result,0,SIZE,0,0,SIZE,SIZE)
        return BitmapDrawable(resources,masked)
    }
    fun originalWithInnerLight(pixels: IntArray,w:Int,h:Int): IntArray {
        require(w>0 && h>0 && pixels.size==w*h)
        // Subpixel-seeded 8-connected distance field. Smooth normals follow curved artwork,
        // unlike four independent axis scans which made diagonal highlights look stepped.
        val distance=FloatArray(pixels.size) { i ->
            val a=Color.alpha(pixels[i])/255f
            if(a==0f) 0f else if(a<1f) .5f+a*.5f else min(min(i%w+.5f,w-i%w-.5f),min(i/w+.5f,h-i/w-.5f))
        }
        val diagonal=1.41421356f
        for(y in 0 until h) for(x in 0 until w) {
            val i=y*w+x; var d=distance[i]
            if(x>0) d=min(d,distance[i-1]+1f)
            if(y>0) {
                d=min(d,distance[i-w]+1f)
                if(x>0) d=min(d,distance[i-w-1]+diagonal)
                if(x+1<w) d=min(d,distance[i-w+1]+diagonal)
            }
            distance[i]=d
        }
        for(y in h-1 downTo 0) for(x in w-1 downTo 0) {
            val i=y*w+x; var d=distance[i]
            if(x+1<w) d=min(d,distance[i+1]+1f)
            if(y+1<h) {
                d=min(d,distance[i+w]+1f)
                if(x>0) d=min(d,distance[i+w-1]+diagonal)
                if(x+1<w) d=min(d,distance[i+w+1]+diagonal)
            }
            distance[i]=d
        }
        val density=w/64f
        val limit=(ShortcutInnerLight.THICKNESS*4.8f+.45f)*density
        fun field(x:Int,y:Int)=if(x in 0 until w && y in 0 until h) distance[y*w+x] else 0f
        return IntArray(pixels.size) { i ->
            val color=pixels[i]; val x=i%w; val y=i/w
            if(Color.alpha(color)==0 || distance[i]-.5f>=limit) color else {
                val nx=field(x-1,y)-field(x+1,y); val ny=field(x,y-1)-field(x,y+1)
                val length=kotlin.math.sqrt(nx*nx+ny*ny).coerceAtLeast(.001f)
                val depth=(distance[i]-.5f).coerceAtLeast(.08f)
                val u=(x+.5f)/w; val v=(y+.5f)/h
                val blend=ShortcutInnerLight.alpha(depth,nx/length,ny/length,density)*((1-u)*(1-v)+u*v)
                fun channel(c:Int)=(c+(255-c)*blend).toInt().coerceIn(0,255)
                Color.argb(Color.alpha(color),channel(Color.red(color)),channel(Color.green(color)),channel(Color.blue(color)))
            }
        }
    }
    /** Uniform backplates become coverage masks, retaining subpixel edge alpha instead of hard thresholds. */
    fun mask(pixels: IntArray, w: Int, h: Int): IntArray {
        require(w>0 && h>0 && pixels.size==w*h)
        val corners=intArrayOf(pixels[0],pixels[w-1],pixels[(h-1)*w],pixels.last())
        fun distance(a:Int,b:Int)=max(abs(Color.red(a)-Color.red(b)),max(abs(Color.green(a)-Color.green(b)),abs(Color.blue(a)-Color.blue(b))))
        // Legacy artwork may be a square plate INSET inside transparent margins. Sample its
        // opaque bounds rather than the bitmap's transparent corners, so it is not a gray stamp.
        var left=w; var top=h; var right=-1; var bottom=-1
        for(y in 0 until h) for(x in 0 until w) if(Color.alpha(pixels[y*w+x])>230) {
            left=min(left,x); right=max(right,x); top=min(top,y); bottom=max(bottom,y)
        }
        val hasBounds=right>=left && bottom>=top
        val bx=if(hasBounds) left else 0; val by=if(hasBounds) top else 0
        val bw=if(hasBounds) right-left+1 else w; val bh=if(hasBounds) bottom-top+1 else h
        val ix=bx+(bw/12); val iy=by+(bh/12)
        val rx=(bx+bw-1-bw/12).coerceIn(0,w-1); val ry=(by+bh-1-bh/12).coerceIn(0,h-1)
        val edges=intArrayOf(pixels[iy*w+(bx+bw/2).coerceAtMost(w-1)],pixels[ry*w+(bx+bw/2).coerceAtMost(w-1)],
            pixels[(by+bh/2).coerceAtMost(h-1)*w+ix.coerceAtMost(w-1)],pixels[(by+bh/2).coerceAtMost(h-1)*w+rx])
        fun uniform(samples:IntArray)=samples.all { Color.alpha(it)>230 && distance(it,samples[0])<32 }
        val base=if(uniform(corners)) corners[0] else edges[0]
        val plateCandidate=uniform(corners) || (bw>=w*.55f && bh>=h*.55f && uniform(edges))
        var low=255; var high=0
        fun luma(c:Int)=(Color.red(c)*54+Color.green(c)*183+Color.blue(c)*19)/256
        var maxContrast=1
        for(i in pixels.indices) if(Color.alpha(pixels[i])>64) {
            val l=luma(pixels[i]); low=min(low,l); high=max(high,l)
            maxContrast=max(maxContrast,distance(pixels[i],base))
        }
        val opaquePlate=plateCandidate && maxContrast>40
        val tonal=high-low>70 && !opaquePlate
        return IntArray(pixels.size) { i ->
            val a=Color.alpha(pixels[i])
            if(opaquePlate) (a.toFloat()*distance(pixels[i],base)/maxContrast).toInt().coerceIn(0,255)
            else if (tonal) (a*(.34f+.66f*(luma(pixels[i])-low)/(high-low).coerceAtLeast(1))).toInt().coerceIn(0,255) else a
        }
    }
}
