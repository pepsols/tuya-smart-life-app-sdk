package com.example.facerecognition

import android.content.Context
import android.graphics.Bitmap
import com.example.facerecognition.detection.DetectedFace
import com.example.facerecognition.detection.MediaPipeFaceDetector
import com.example.facerecognition.embedding.FaceNetEmbedder
import com.example.facerecognition.matching.FaceMatcher
import com.example.facerecognition.matching.KnownPerson
import com.example.facerecognition.matching.MatchResult
import com.example.facerecognition.matching.MatchingMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Volledige gezichtsherkenning-pipeline.
 * Stappen: detectie → preprocessing → embedding → matching
 */
class FaceRecognitionPipeline(context: Context) {

    private val faceDetector = MediaPipeFaceDetector(context)
    private val embedder = FaceNetEmbedder(context)
    private val matcher = FaceMatcher()

    private val configuration = RecognitionConfiguration()

    /**
     * Initialiseer alle onderdelen.
     *
     * @param faceNetModel Pad naar FaceNet TFLite-model in assets
     * @param useGPU GPU-versnelling gebruiken (if beschikbaar)
     */
    suspend fun initialize(
        faceNetModel: String = "facenet_mobilenetv3.tflite",
        useGPU: Boolean = true
    ) = withContext(Dispatchers.Default) {
        Timber.d("Initialiseer FaceRecognitionPipeline...")
        faceDetector.initialize()
        embedder.initialize(faceNetModel, useGPU)
        Timber.d("FaceRecognitionPipeline gereed")
    }

    /**
     * Voer volledige herkenning uit op een afbeelding.
     *
     * @param snapshotBitmap Foto van deurbel (bv. 1920x1080)
     * @param knownPersons Bekende personen met embeddings
     * @return RecognitionResult met naam (of "Unknown") en metadata
     */
    suspend fun recognizeFromSnapshot(
        snapshotBitmap: Bitmap,
        knownPersons: List<KnownPerson>
    ): RecognitionResult = withContext(Dispatchers.Default) {
        val startTime = System.currentTimeMillis()

        try {
            // Stap 1: Detecteer gezichten
            val detections = faceDetector.detectFaces(snapshotBitmap)
            Timber.d("Stap 1: %d gezicht(en) gedetecteerd", detections.size)

            if (detections.isEmpty()) {
                return@withContext RecognitionResult(
                    success = false,
                    personName = "Onbekend",
                    reason = "Geen gezicht gedetecteerd",
                    detectionCount = 0,
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }

            // Stap 2: Crop en preprocessing (gebruik meest vertrouwde gezicht)
            val primaryFace = detections.maxByOrNull { it.confidence }!!
            val faceCrop = faceDetector.cropFace(snapshotBitmap, primaryFace, padding = 10)
            Timber.d("Stap 2: Gezicht gecrop (vertrouwen: %.2f)", primaryFace.confidence)

            // Stap 3: Embedding berekenen
            val embedding = embedder.computeEmbedding(faceCrop)
            Timber.d("Stap 3: Embedding berekend (%dD vector)", embedding.size)

            // Stap 4: Matching
            val match = matcher.match(
                embedding,
                knownPersons,
                configuration.matchingMethod,
                configuration.matchThreshold
            )

            val result = if (match != null) {
                RecognitionResult(
                    success = true,
                    personName = match.personName,
                    matchScore = match.score,
                    confidence = matcher.computeConfidence(
                        match.allScores.map { it.second }
                    ),
                    detectionCount = detections.size,
                    detectionConfidence = primaryFace.confidence,
                    allMatches = match.allScores,
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            } else {
                RecognitionResult(
                    success = false,
                    personName = "Onbekend",
                    reason = "Geen match boven drempel (%.2f)".format(configuration.matchThreshold),
                    detectionCount = detections.size,
                    detectionConfidence = primaryFace.confidence,
                    processingTimeMs = System.currentTimeMillis() - startTime
                )
            }

            Timber.d("Stap 4: Matching voltooid → %s", result)
            result
        } catch (e: Exception) {
            Timber.e(e, "Fout bij gezichtsherkenning")
            RecognitionResult(
                success = false,
                personName = "Fout",
                reason = "Verwerking gefaald: ${e.message}",
                processingTimeMs = System.currentTimeMillis() - startTime
            )
        }
    }

    /**
     * Herken multiple gezichten in één afbeelding.
     * (Voor toekomstig gebruik: meerdere bezoekers tegelijk)
     *
     * @param snapshotBitmap Invoer-afbeelding
     * @param knownPersons Bekende personen
     * @return List van herkenningsresultaten (één per gezicht)
     */
    suspend fun recognizeAllFaces(
        snapshotBitmap: Bitmap,
        knownPersons: List<KnownPerson>
    ): List<RecognitionResult> = withContext(Dispatchers.Default) {
        val detections = faceDetector.detectFaces(snapshotBitmap)

        detections.map { face ->
            try {
                val faceCrop = faceDetector.cropFace(snapshotBitmap, face, padding = 10)
                val embedding = embedder.computeEmbedding(faceCrop)
                val match = matcher.match(
                    embedding,
                    knownPersons,
                    configuration.matchingMethod,
                    configuration.matchThreshold
                )

                if (match != null) {
                    RecognitionResult(
                        success = true,
                        personName = match.personName,
                        matchScore = match.score,
                        detectionConfidence = face.confidence,
                        processingTimeMs = 0
                    )
                } else {
                    RecognitionResult(
                        success = false,
                        personName = "Onbekend",
                        detectionConfidence = face.confidence,
                        processingTimeMs = 0
                    )
                }
            } catch (e: Exception) {
                Timber.e(e, "Fout bij verwerken gezicht")
                RecognitionResult(
                    success = false,
                    personName = "Fout",
                    reason = e.message,
                    processingTimeMs = 0
                )
            }
        }
    }

    /**
     * Configuratie-opties aanpassen.
     */
    fun configure(block: RecognitionConfiguration.() -> Unit) {
        configuration.apply(block)
    }

    /**
     * Maak alle resources schoon.
     */
    fun close() {
        faceDetector.close()
        embedder.close()
        Timber.d("FaceRecognitionPipeline gesloten")
    }
}

/**
 * Configuratie voor de herkenning-pipeline.
 */
data class RecognitionConfiguration(
    var matchingMethod: MatchingMethod = MatchingMethod.COSINE_SIMILARITY,
    var matchThreshold: Float = 0.5f,  // Aanpasbaar: lagere waarde = minder streng
    var minDetectionConfidence: Float = 0.5f
)

/**
 * Resultaat van gezichtsherkenning.
 */
data class RecognitionResult(
    val success: Boolean,
    val personName: String,
    val matchScore: Float? = null,
    val confidence: Float? = null,
    val reason: String? = null,
    val detectionCount: Int = 0,
    val detectionConfidence: Float? = null,
    val allMatches: List<Pair<String, Float>> = emptyList(),
    val processingTimeMs: Long = 0
) {
    override fun toString(): String {
        return if (success) {
            "%s (score: %.3f, tijd: %dms)".format(personName, matchScore, processingTimeMs)
        } else {
            "Geen herkenning: %s (%dms)".format(reason ?: personName, processingTimeMs)
        }
    }
}
