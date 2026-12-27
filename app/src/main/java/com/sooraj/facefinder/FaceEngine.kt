package com.sooraj.facefinder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.tasks.await
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A face found in a photo. [box] is (left, top, right, bottom) as fractions of the image. */
class DetectedFace(val box: FloatArray, val embedding: FloatArray, val crop: Bitmap?)

/**
 * Finds faces (ML Kit, on-device) and turns each into a 512-number fingerprint (FaceNet-512, on-device).
 * Faces are rotated upright using the eye positions before fingerprinting, which makes tilted faces match.
 * One engine per worker thread; not safe to share between threads.
 */
class FaceEngine(context: Context, thorough: Boolean, threads: Int = 2) : Closeable {
    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(
                if (thorough) FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE
                else FaceDetectorOptions.PERFORMANCE_MODE_FAST
            )
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(if (thorough) 0.04f else 0.08f)
            .build()
    )
    private val interpreter: Interpreter
    private val input = ByteBuffer.allocateDirect(4 * SIZE * SIZE * 3).order(ByteOrder.nativeOrder())
    private val pixels = IntArray(SIZE * SIZE)
    private val values = FloatArray(SIZE * SIZE * 3)
    private val output = Array(1) { FloatArray(EMB_DIM) }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    init {
        val model = context.assets.openFd(MODEL).use { afd ->
            FileInputStream(afd.fileDescriptor).channel
                .map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        }
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
    }

    suspend fun detect(bmp: Bitmap, withCrops: Boolean = false): List<DetectedFace> {
        val faces = detector.process(InputImage.fromBitmap(bmp, 0)).await()
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        return faces
            .filter { min(it.boundingBox.width(), it.boundingBox.height()) >= MIN_FACE_PX }
            .sortedByDescending { it.boundingBox.width() * it.boundingBox.height() }
            .take(MAX_FACES)
            .map { f ->
                val crop = alignedCrop(bmp, f)
                val emb = embed(crop)
                val b = f.boundingBox
                val box = floatArrayOf(
                    (b.left / w).coerceIn(0f, 1f), (b.top / h).coerceIn(0f, 1f),
                    (b.right / w).coerceIn(0f, 1f), (b.bottom / h).coerceIn(0f, 1f),
                )
                DetectedFace(box, emb, if (withCrops) crop else null)
            }
    }

    /** Square crop around the face, rotated so the eyes are level, scaled to the model's 160x160 input. */
    private fun alignedCrop(src: Bitmap, face: Face): Bitmap {
        val b = face.boundingBox
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val side = max(b.width(), b.height()) * MARGIN
        // Subject's right eye is on the image's left.
        val re = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val le = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val angle = if (re != null && le != null && le.x > re.x) {
            Math.toDegrees(atan2((le.y - re.y).toDouble(), (le.x - re.x).toDouble())).toFloat()
        } else 0f
        val m = Matrix()
        m.postTranslate(-cx, -cy)
        m.postRotate(-angle)
        val s = SIZE / side
        m.postScale(s, s)
        m.postTranslate(SIZE / 2f, SIZE / 2f)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, paint)
        return out
    }

    /** FaceNet input: RGB, standardized per image ((x - mean) / std). Output is scaled to unit length. */
    private fun embed(face: Bitmap): FloatArray {
        face.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        var sum = 0.0
        var j = 0
        for (p in pixels) {
            val r = ((p shr 16) and 0xFF).toFloat()
            val g = ((p shr 8) and 0xFF).toFloat()
            val bl = (p and 0xFF).toFloat()
            values[j++] = r
            values[j++] = g
            values[j++] = bl
            sum += r + g + bl
        }
        val n = values.size
        val mean = (sum / n).toFloat()
        var sq = 0.0
        for (v in values) {
            val d = v - mean
            sq += (d * d).toDouble()
        }
        val std = max(sqrt(sq / n).toFloat(), 1f / sqrt(n.toFloat()))
        input.rewind()
        for (v in values) input.putFloat((v - mean) / std)
        input.rewind()
        interpreter.run(input, output)
        return Matcher.normalize(output[0])
    }

    override fun close() {
        detector.close()
        interpreter.close()
    }

    companion object {
        private const val MODEL = "facenet_512.tflite"
        private const val SIZE = 160
        private const val MARGIN = 1.1f
        private const val MIN_FACE_PX = 32
        private const val MAX_FACES = 20
    }
}
