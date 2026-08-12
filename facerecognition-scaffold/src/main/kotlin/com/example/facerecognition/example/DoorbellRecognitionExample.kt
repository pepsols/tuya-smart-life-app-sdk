package com.example.facerecognition.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.facerecognition.FaceRecognitionPipeline
import com.example.facerecognition.matching.KnownPerson
import com.example.facerecognition.matching.MatchingMethod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID

/**
 * Voorbeeld: hoe gezichtsherkenning in een deurbel-app te gebruiken.
 *
 * Workflow:
 * 1. Deurbel-event ontvangen (ThingSmartDoorBellObserver)
 * 2. Snapshot ophalen (IThingSmartCameraP2P.snapshot)
 * 3. Herkenning uitvoeren (FaceRecognitionPipeline)
 * 4. Resultaat tonen in notificatie ("Jan staat voor de deur")
 */
class DoorbellRecognitionExample(private val context: Context) {

    private lateinit var pipeline: FaceRecognitionPipeline
    private val scope = CoroutineScope(Dispatchers.Main)

    /**
     * Initialiseer de herkenning-pipeline.
     * (Roep dit eenmalig aan, bijv. in Application.onCreate())
     */
    fun initializeRecognition() {
        scope.launch(Dispatchers.IO) {
            try {
                pipeline = FaceRecognitionPipeline(context)
                pipeline.initialize(
                    faceNetModel = "facenet_mobilenetv3.tflite",
                    useGPU = true
                )

                // Configureer matching-parameters
                pipeline.configure {
                    matchingMethod = MatchingMethod.COSINE_SIMILARITY
                    matchThreshold = 0.5f  // Aanpasbaar via instellingen
                }

                Timber.d("Gezichtsherkenning gereed voor deurbel-app")
            } catch (e: Exception) {
                Timber.e(e, "Fout bij initialiseren gezichtsherkenning")
            }
        }
    }

    /**
     * Simulatie: wanneer deurbel belt, snapshot ontvangen en herkennen.
     *
     * Dit imitateert de flow uit deurbel-integratie.md §4.2-4.3:
     * 1. ThingSmartDoorBellObserver.doorBellCallDidReceivedFromDevice()
     * 2. IThingSmartCameraP2P.snapshot() → snapshot opgeslagen op disk
     * 3. Deze method aangeroepen met pad naar snapshot
     *
     * @param snapshotPath Pad naar snapshot (bijv. "/data/data/com.example.doorbell/cache/snapshot.jpg")
     * @param messageId Deurbel-oproep ID (voor Tuya SDK accept/reject)
     * @param loadKnownPersonsCallback Callback die bekende personen uit DB laadt
     */
    fun processDoorbellSnapshot(
        snapshotPath: String,
        messageId: String,
        loadKnownPersonsCallback: suspend () -> List<KnownPerson>,
        onResult: (String, Boolean) -> Unit  // personName, isKnown
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                // Laad snapshot van disk
                val bitmap = BitmapFactory.decodeFile(snapshotPath)
                    ?: run {
                        Timber.e("Kon snapshot niet laden: $snapshotPath")
                        onResult("Fout: snapshot onleesbaar", false)
                        return@launch
                    }

                // Laad bekende personen uit database
                val knownPersons = loadKnownPersonsCallback()
                Timber.d("Snapshot verwerkt. Bekende personen: %d", knownPersons.size)

                // Voer herkenning uit
                val result = pipeline.recognizeFromSnapshot(bitmap, knownPersons)
                Timber.d("Herkenning voltooid: $result")

                // Rapporteer resultaat terug aan UI
                onResult(
                    result.personName,
                    result.success
                )

                // Cleanup
                bitmap.recycle()
            } catch (e: Exception) {
                Timber.e(e, "Fout bij verwerken snapshot")
                onResult("Fout", false)
            }
        }
    }

    /**
     * Luister naar belmeldingen en verwerk snapshot.
     *
     * Voorbeeld-pseudocode (werkelijke integratie met Tuya SDK):
     *
     * ```kotlin
     * val doorbell = ThingIPCSdk.getDoorbell().ipcDoorBellManagerInstance
     * doorbell.addObserver(object : ThingSmartDoorBellObserver() {
     *     override fun doorBellCallDidReceivedFromDevice(
     *         callModel: ThingDoorBellCallModel?,
     *         deviceModel: DeviceBean?
     *     ) {
     *         val devId = callModel?.devId ?: return
     *         val messageId = callModel.messageId
     *
     *         // Snapshot ophalen via Tuya SDK
     *         val device = ThingIPCSdk.getCameraInstance()?.createCameraP2P(devId)
     *         device?.connect(devId, object : OperationDelegateCallBack {
     *             override fun onSuccess(sessionId: Int, requestId: Int, data: String) {
     *                 device.snapshot(
     *                     picPath,
     *                     fileName,
     *                     activity,
     *                     object : OperationDelegateCallBack {
     *                         override fun onSuccess(s: Int, r: Int, data: String) {
     *                             // Snapshot nu beschikbaar; herken
     *                             processDoorbellSnapshot(
     *                                 data,
     *                                 messageId,
     *                                 { knownPersonsFromDb() },
     *                                 { name, isKnown ->
     *                                     showNotification(name, isKnown)
     *                                 }
     *                             )
     *                         }
     *                     }
     *                 )
     *             }
     *         })
     *     }
     * })
     * ```
     */

    /**
     * Toon notificatie met herkenningsresultaat.
     * (Placeholder voor integratie met Android NotificationManager)
     */
    private fun showNotification(personName: String, isKnown: Boolean) {
        val title = if (isKnown) "$personName staat voor de deur" else "Onbekend persoon voor de deur"
        Timber.d("NOTIFICATIE: $title")
        // TODO: Integreer met NotificationManager
    }

    /**
     * Voeg een bekende persoon toe met zijn/haar embedding.
     * (Normaal opgeslagen in Room/SQLite na Google Photos Picker.)
     *
     * @param name Naam van persoon
     * @param embedding FloatArray van 128D (of 512D)
     */
    fun addKnownPerson(name: String, embedding: FloatArray): KnownPerson {
        val person = KnownPerson(
            id = UUID.randomUUID().toString(),
            name = name,
            embedding = embedding
        )
        Timber.d("Persoon toegevoegd: %s (ID: %s)", name, person.id)
        return person
    }

    /**
     * Sluit af (cleanup).
     */
    fun close() {
        if (::pipeline.isInitialized) {
            pipeline.close()
        }
    }
}

/**
 * Mini-voorbeeld: standalone gezichtsherkenning.
 *
 * Gebruik:
 * ```kotlin
 * val example = SimpleFaceRecognitionExample(context)
 * example.recognizeSnapshotFile("/path/to/snapshot.jpg")
 * ```
 */
class SimpleFaceRecognitionExample(context: Context) {

    private val pipeline = FaceRecognitionPipeline(context)
    private val scope = CoroutineScope(Dispatchers.Main)

    suspend fun recognizeSnapshotFile(
        snapshotPath: String,
        knownPersons: List<KnownPerson>
    ): String {
        val bitmap = BitmapFactory.decodeFile(snapshotPath)
            ?: return "Kan snapshot niet laden"

        val result = pipeline.recognizeFromSnapshot(bitmap, knownPersons)
        bitmap.recycle()

        return if (result.success) {
            "${result.personName} (score: %.2f)".format(result.matchScore)
        } else {
            "Geen herkenning: ${result.reason}"
        }
    }
}
