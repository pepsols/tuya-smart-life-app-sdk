package com.example.facerecognition.embedding

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import timber.log.Timber
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * FaceNet TensorFlow Lite-gebaseerde embedding-generator.
 * Voegt een gezichtscrop in en geeft een 128D of 512D vector (embedding) terug.
 */
class FaceNetEmbedder(private val context: Context) {

    private var interpreter: Interpreter? = null
    private var embeddingDimension = 128 // Default: FaceNet MobileNetV3 geeft 128D embeddings

    /**
     * Initialiseer FaceNet met het gegeven TFLite-model.
     *
     * @param modelAssetPath Pad naar het TFLite-model in assets (bv. "facenet_mobilenetv3.tflite")
     * @param useGPU Gebruik GPU-versnelling (if beschikbaar)
     */
    fun initialize(
        modelAssetPath: String = "facenet_mobilenetv3.tflite",
        useGPU: Boolean = true
    ) {
        try {
            val modelBuffer = loadModelFile(modelAssetPath)
            val options = Interpreter.Options().apply {
                setNumThreads(4)

                if (useGPU && CompatibilityList().isDelegateSupportedOnThisDevice) {
                    addDelegate(com.google.mediapipe.tasks.core.TasksGpu.Delegate())
                    Timber.d("FaceNet: GPU-acceleratie ingeschakeld")
                } else {
                    Timber.d("FaceNet: CPU-verwerking")
                }
            }

            interpreter = Interpreter(modelBuffer, options)
            Timber.d("FaceNet geïnitialiseerd (dimensie: ${embeddingDimension}D)")
        } catch (e: Exception) {
            Timber.e(e, "Fout bij laden FaceNet-model")
            throw RuntimeException("Kan FaceNet-model niet laden", e)
        }
    }

    /**
     * Bereken embedding voor een gezichtscrop.
     *
     * @param faceBitmap Gezicht (112x112 pixels), al genormaliseerd door MediaPipeFaceDetector
     * @return FloatArray van lengte 128 (of 512, afhankelijk van model)
     */
    fun computeEmbedding(faceBitmap: Bitmap): FloatArray {
        if (interpreter == null) {
            throw IllegalStateException("FaceNet niet geïnitialiseerd. Roep initialize() aan.")
        }

        return try {
            // Zet bitmap om naar 112x112 RGB genormaliseerd input
            val input = preprocessBitmap(faceBitmap)

            // Maak output array aan (1, embeddingDimension)
            val output = Array(1) { FloatArray(embeddingDimension) }

            // Run inferentie
            interpreter!!.run(input, output)

            // Geef terug eerste (en enige) embedding
            output[0]
        } catch (e: Exception) {
            Timber.e(e, "Fout bij berekenen embedding")
            FloatArray(embeddingDimension) // Fallback: lege embedding
        }
    }

    /**
     * Bereken embeddings voor meerdere gezichten in bulk.
     *
     * @param faceBitmaps List van gezichtcropjes
     * @return List van embeddings
     */
    fun computeEmbeddingsBatch(faceBitmaps: List<Bitmap>): List<FloatArray> {
        return faceBitmaps.map { computeEmbedding(it) }
    }

    /**
     * Prep gezichtsbittest voor FaceNet-invoer.
     * - Schaal naar 112x112
     * - Normaliseer pixelwaarden naar [-1, 1]
     *
     * @param bitmap Invoer-bitmap
     * @return 4D array: (1, 112, 112, 3)
     */
    private fun preprocessBitmap(bitmap: Bitmap): Array<Array<Array<FloatArray>>> {
        val size = 112
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)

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
     * Laad TFLite-model vanuit assets in memory.
     *
     * @param assetPath Relatief pad in assets/ folder
     * @return MappedByteBuffer met model-inhoud
     */
    private fun loadModelFile(assetPath: String): MappedByteBuffer {
        val assetFileDescriptor = context.assets.openFd(assetPath)
        val inputStream = FileInputStream(assetFileDescriptor.fileDescriptor)
        val fileChannel = inputStream.channel
        val startOffset = assetFileDescriptor.startOffset
        val declaredLength = assetFileDescriptor.declaredLength

        return fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
    }

    /**
     * Maak de interpreter schoon.
     */
    fun close() {
        interpreter?.close()
        interpreter = null
        Timber.d("FaceNet gesloten")
    }
}
