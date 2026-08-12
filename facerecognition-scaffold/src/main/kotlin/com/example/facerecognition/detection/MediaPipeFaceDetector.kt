package com.example.facerecognition.detection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult
import timber.log.Timber

/**
 * MediaPipe-gebaseerde gezichtsdetector.
 * Detecteert gezichten in afbeeldingen en geeft bounding boxes + landmarks.
 */
class MediaPipeFaceDetector(private val context: Context) {

    private var faceDetector: FaceDetector? = null

    /**
     * Initialiseer de detector met het standaard MediaPipe-model.
     */
    fun initialize() {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("face_detection_short_range.tflite") // MediaPipe standaard model
                .build()

            val options = FaceDetector.FaceDetectorOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setMinDetectionConfidence(0.5f)
                .build()

            faceDetector = FaceDetector.createFromOptions(context, options)
            Timber.d("FaceDetector geïnitialiseerd")
        } catch (e: Exception) {
            Timber.e(e, "Fout bij initialiseren FaceDetector")
            throw RuntimeException("Kan FaceDetector niet laden", e)
        }
    }

    /**
     * Detecteer gezichten in een bitmap.
     *
     * @param bitmap Invoer-afbeelding
     * @return List van gedetecteerde gezichten met bounding boxes en landmarks
     */
    fun detectFaces(bitmap: Bitmap): List<DetectedFace> {
        if (faceDetector == null) {
            throw IllegalStateException("FaceDetector niet geïnitialiseerd. Roep initialize() aan.")
        }

        return try {
            val mpImage = com.google.mediapipe.framework.image.BitmapImageBuilder(bitmap).build()
            val result = faceDetector!!.detect(mpImage)

            result.detections().mapIndexed { index, detection ->
                DetectedFace(
                    id = index,
                    boundingBox = detection.boundingBox().let {
                        Rect(
                            (it.left() * bitmap.width).toInt(),
                            (it.top() * bitmap.height).toInt(),
                            (it.right() * bitmap.width).toInt(),
                            (it.bottom() * bitmap.height).toInt()
                        )
                    },
                    confidence = detection.categories()
                        .firstOrNull()?.score() ?: 0.5f,
                    landmarks = detection.keypoints().map { keypoint ->
                        Landmark(
                            x = keypoint.position().x() * bitmap.width,
                            y = keypoint.position().y() * bitmap.height,
                            z = keypoint.position().z() // Diepte-informatie
                        )
                    }
                )
            }
        } catch (e: Exception) {
            Timber.e(e, "Fout bij gezichtsdetectie")
            emptyList()
        }
    }

    /**
     * Crop een gezicht uit de originele afbeelding.
     *
     * @param bitmap Originele afbeelding
     * @param face Gedetecteerd gezicht met bounding box
     * @param padding Extra ruimte rond het gezicht (in pixels)
     * @return Gecropte gezichtsbitmab
     */
    fun cropFace(bitmap: Bitmap, face: DetectedFace, padding: Int = 10): Bitmap {
        val rect = face.boundingBox
        val left = (rect.left - padding).coerceAtLeast(0)
        val top = (rect.top - padding).coerceAtLeast(0)
        val right = (rect.right + padding).coerceAtMost(bitmap.width)
        val bottom = (rect.bottom + padding).coerceAtMost(bitmap.height)

        val width = (right - left).coerceAtLeast(1)
        val height = (bottom - top).coerceAtLeast(1)

        return Bitmap.createBitmap(bitmap, left, top, width, height)
    }

    /**
     * Bereid een gezichtscrop voor voor FaceNet.
     * - Schaal naar 112x112 (standaard FaceNet-invoer)
     * - Normaliseer pixelwaarden naar [-1, 1]
     *
     * @param faceBitmap Gezichtscrop
     * @return Genormaliseerde 3D-array (1, 112, 112, 3) voor FaceNet
     */
    fun preprocessFaceForFaceNet(faceBitmap: Bitmap): Array<Array<Array<FloatArray>>> {
        val size = 112
        val scaled = Bitmap.createScaledBitmap(faceBitmap, size, size, true)

        val input = Array(1) { Array(size) { Array(size) { FloatArray(3) } } }

        for (y in 0 until size) {
            for (x in 0 until size) {
                val pixel = scaled.getPixel(x, y)
                val r = ((pixel shr 16) and 0xFF).toFloat() / 127.5f - 1.0f
                val g = ((pixel shr 8) and 0xFF).toFloat() / 127.5f - 1.0f
                val b = (pixel and 0xFF).toFloat() / 127.5f - 1.0f

                input[0][y][x][0] = r
                input[0][y][x][1] = g
                input[0][y][x][2] = b
            }
        }

        return input
    }

    /**
     * Maak de detector schoon (belangrijk voor resource-beheer).
     */
    fun close() {
        faceDetector?.close()
        faceDetector = null
        Timber.d("FaceDetector gesloten")
    }
}

/**
 * Gedetecteerd gezicht met alle metadata.
 */
data class DetectedFace(
    val id: Int,
    val boundingBox: Rect,
    val confidence: Float,
    val landmarks: List<Landmark>
)

/**
 * Gezichtskenmerk (oog, mond, enz).
 */
data class Landmark(
    val x: Float,
    val y: Float,
    val z: Float // Diepte-informatie
)
