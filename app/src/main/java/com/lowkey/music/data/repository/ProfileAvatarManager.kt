package com.lowkey.music.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Singleton
class ProfileAvatarManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: UserPreferencesRepository
) {
    private val avatarFile: File
        get() = File(context.filesDir, AVATAR_FILENAME)

    suspend fun saveProfilePhoto(sourceUri: Uri): Result<LocalProfilePhoto> = withContext(Dispatchers.IO) {
        runCatching {
            val decoded = decodeBitmap(sourceUri)
                ?: throw IllegalStateException("Could not decode selected image.")

            val size = min(decoded.width, decoded.height).coerceAtLeast(1)
            val left = ((decoded.width - size) / 2).coerceAtLeast(0)
            val top = ((decoded.height - size) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(decoded, left, top, size, size)
            if (cropped !== decoded) decoded.recycle()

            val scaled = if (cropped.width != TARGET_SIZE_PX || cropped.height != TARGET_SIZE_PX) {
                Bitmap.createScaledBitmap(cropped, TARGET_SIZE_PX, TARGET_SIZE_PX, true).also {
                    if (it !== cropped) cropped.recycle()
                }
            } else {
                cropped
            }

            val target = avatarFile
            val tmp = File(context.filesDir, "$AVATAR_FILENAME.tmp")
            FileOutputStream(tmp).use { out ->
                val compressed = scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.flush()
                if (!compressed) throw IllegalStateException("Failed to compress avatar image.")
            }
            scaled.recycle()

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }

            val updatedAt = System.currentTimeMillis()
            preferencesRepository.setLocalProfilePhoto(target.absolutePath, updatedAt)
            LocalProfilePhoto(path = target.absolutePath, updatedAtMs = updatedAt)
        }
    }

    suspend fun removeProfilePhoto() = withContext(Dispatchers.IO) {
        runCatching {
            if (avatarFile.exists()) avatarFile.delete()
        }
        preferencesRepository.clearLocalProfilePhoto()
    }

    private fun decodeBitmap(uri: Uri): Bitmap? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxDim = maxOf(info.size.width, info.size.height)
                if (maxDim > 1024) {
                    val scale = 1024f / maxDim.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sampleSize = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sampleSize > 1024) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
    }

    companion object {
        private const val AVATAR_FILENAME = "profile_avatar.jpg"
        private const val TARGET_SIZE_PX = 512
        private const val JPEG_QUALITY = 90
    }
}
