package com.oclock.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/** Private local clip and poster. Invalid imports never replace the current wallpaper. */
class VideoWallpaperFiles(private val context: Context) {
    val video = File(context.filesDir, "wallpaper_video.mp4")
    private val poster = File(context.filesDir, "wallpaper_video.jpg")
    fun exists() = video.isFile && poster.isFile
    fun loadPoster(): Bitmap? = if (poster.exists()) BitmapFactory.decodeFile(poster.path) else null
    fun import(uri: Uri): Bitmap {
        val temp = File(context.filesDir, "wallpaper_video.pending")
        val tempPoster = File(context.filesDir, "wallpaper_video_poster.pending")
        var retriever: MediaMetadataRetriever? = null
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "تعذّر فتح الفيديو" }
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= VideoWallpaperPolicy.MAX_BYTES) { "اختر فيديو أصغر من ٤٠ ميجابايت" }
                        output.write(buffer, 0, n)
                    }
                }
            }
            retriever = MediaMetadataRetriever().also { it.setDataSource(temp.path) }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            require(duration in 1..VideoWallpaperPolicy.MAX_CLIP_MS) { "مدة الفيديو يجب ألا تتجاوز ٥ ثوانٍ" }
            require(VideoWallpaperPolicy.accepts(duration, width, height, temp.length())) { "اختر فيديو بدقة 1080p أو أقل لتوفير البطارية" }
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    if (width >= height) 1280 else 720, if (width >= height) 720 else 1280)
            } else {
                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { original ->
                    val scale = minOf(1f, 1280f / maxOf(original.width, original.height))
                    if (scale >= 1f) original else Bitmap.createScaledBitmap(original,
                        maxOf(1, (original.width * scale).toInt()), maxOf(1, (original.height * scale).toInt()), true)
                        .also { original.recycle() }
                }
            } ?: error("تعذّر قراءة الفيديو؛ جرّب مقطع MP4 آخر")
            FileOutputStream(tempPoster).use { require(frame.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            // rename within private storage is atomic on Android; keep existing files until validation succeeds.
            require(temp.renameTo(video)) { "تعذّر حفظ الفيديو" }
            require(tempPoster.renameTo(poster)) { "تعذّر حفظ معاينة الفيديو" }
            return frame
        } finally {
            try { retriever?.release() } catch (_: Exception) {}
            temp.delete()
            tempPoster.delete()
        }
    }
}
