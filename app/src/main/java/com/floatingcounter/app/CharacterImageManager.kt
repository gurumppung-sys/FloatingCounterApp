package com.floatingcounter.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * 사용자가 앱 안에서 선택한 캐릭터 이미지를 내부 저장소에 안전하게 복사·축소하여 관리합니다.
 */
object CharacterImageManager {
    private const val FILE_NAME = "custom_character.png"
    private const val MAX_DIMENSION = 512

    private fun imageFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun hasCustomImage(context: Context): Boolean =
        imageFile(context).exists()

    fun saveFromUri(context: Context, uri: Uri): Boolean {
        val resolver = context.contentResolver
        return try {
            // 1) 원본 크기만 먼저 읽어 안전한 샘플링 배율 계산
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            } ?: return false

            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return false

            val sampleSize = calculateInSampleSize(
                boundsOpts.outWidth,
                boundsOpts.outHeight,
                MAX_DIMENSION
            )

            // 2) 디코딩
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bitmap = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return false

            // 3) EXIF 회전 정보 보정 (사진이 옆으로 눕는 현상 방지)
            val orientation = try {
                resolver.openInputStream(uri)?.use { stream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            bitmap = applyExifRotation(bitmap, orientation)

            // 4) 최대 512px 비율 유지 축소
            val maxSide = max(bitmap.width, bitmap.height)
            if (maxSide > MAX_DIMENSION) {
                val scale = MAX_DIMENSION.toFloat() / maxSide
                val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
                val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
            }

            // 5) PNG로 저장 (투명 배경 유지)
            val outFile = imageFile(context)
            val tmpFile = File(outFile.parentFile, "$FILE_NAME.tmp")
            FileOutputStream(tmpFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bitmap.recycle()

            if (outFile.exists()) outFile.delete()
            tmpFile.renameTo(outFile)

            CounterStorage.bumpImageVersion(context)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clearCustomImage(context: Context) {
        val file = imageFile(context)
        if (file.exists()) {
            file.delete()
        }
        CounterStorage.bumpImageVersion(context)
    }

    fun applyTo(context: Context, imageView: ImageView) {
        val file = imageFile(context)
        if (file.exists()) {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) {
                imageView.setImageBitmap(bitmap)
                return
            }
        }
        imageView.setImageResource(R.drawable.character_image)
    }

    private fun calculateInSampleSize(width: Int, height: Int, targetMax: Int): Int {
        var inSampleSize = 1
        var halfW = width
        var halfH = height
        while (max(halfW, halfH) / 2 >= targetMax) {
            halfW /= 2
            halfH /= 2
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun applyExifRotation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (_: OutOfMemoryError) {
            bitmap
        }
    }
}
