// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A photo ready for the model: upright, reduced in size, and compressed. */
class Photo(val jpeg: ByteArray, val isTooDark: Boolean)

/**
 * Owns the camera and turns what it sees into [Photo]s.
 *
 * It knows nothing about the model. [MainActivity] passes the photos on to [AssistantViewModel].
 */
class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val preview = Preview.Builder().build()

    private val imageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        // The user may not know that the room is dark.
        .setFlashMode(ImageCapture.FLASH_MODE_AUTO)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1600, 1200),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                    )
                )
                .build()
        )
        .build()

    /** The phone may be held at any angle, but the model needs an upright photo. */
    private val orientation = object : OrientationEventListener(application) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            imageCapture.targetRotation = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
        }
    }

    /** Guards against a second photo while one is being taken or converted. */
    private var capturing = false

    /** Runs the camera while [owner] is on screen. Suspends until the camera is ready. */
    suspend fun bind(owner: LifecycleOwner, surface: Preview.SurfaceProvider) {
        val provider = ProcessCameraProvider.awaitInstance(getApplication<Application>())
        preview.surfaceProvider = surface
        provider.unbindAll()
        provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
        orientation.enable()
    }

    /** Takes one photo and passes it on, or null if that failed. Ignored while one is being taken. */
    fun capture(onPhoto: (Photo?) -> Unit) {
        if (capturing) return
        capturing = true
        imageCapture.takePicture(
            ContextCompat.getMainExecutor(getApplication()),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    viewModelScope.launch {
                        val photo = runCatching {
                            withContext(Dispatchers.Default) { image.use(::toPhoto) }
                        }.getOrNull()
                        capturing = false
                        onPhoto(photo)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    onPhoto(null)
                }
            },
        )
    }

    /** Shrinks, straightens and compresses a capture. Call it off the main thread. */
    private fun toPhoto(image: ImageProxy): Photo {
        val raw = image.toBitmap()
        val scale = MAX_SIDE.toFloat() / max(raw.width, raw.height)
        val transform = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            postRotate(image.imageInfo.rotationDegrees.toFloat())
        }
        val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, true)
        val jpeg = ByteArrayOutputStream().use {
            upright.compress(Bitmap.CompressFormat.JPEG, 90, it)
            it.toByteArray()
        }
        return Photo(jpeg, isTooDark(upright))
    }

    /** Judges the brightness from a tiny copy, which is enough and much faster. */
    private fun isTooDark(bitmap: Bitmap): Boolean {
        val pixels = IntArray(16 * 16)
        bitmap.scale(16, 16).getPixels(pixels, 0, 16, 0, 0, 16, 16)
        return Brightness.isTooDark(pixels)
    }

    override fun onCleared() = orientation.disable()

    private companion object {
        /** Longest side in pixels. The model shrinks photos anyway, so more only costs time. */
        const val MAX_SIDE = 1024
    }
}

object Brightness {
    /** Average brightness from 0 to 255 below which a photo shows next to nothing. */
    private const val DARKEST_USEFUL = 10

    /** True if [argb] pixels are so dark that the lens is probably covered. */
    fun isTooDark(argb: IntArray): Boolean {
        val average = argb.map { pixel ->
            val red = pixel shr 16 and 0xFF
            val green = pixel shr 8 and 0xFF
            val blue = pixel and 0xFF
            (red * 299 + green * 587 + blue * 114) / 1000
        }.average()
        return average < DARKEST_USEFUL
    }
}
