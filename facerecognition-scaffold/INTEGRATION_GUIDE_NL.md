# Integratiehandleiding: Gezichtsherkenning in deurbel-app

## Stap 1: Voorbereiding

Zorg dat je het volgende hebt:

1. **Tuya-setup** (zie `docs/deurbel-integratie.md`):
   - Werkende basis-deurbel-app (Fase 1 van stappenplan)
   - Login- en Home-selectie werkend
   - Snapshot-functionaliteit werkt

2. **TensorFlow Lite modellen** in `app/src/main/assets/`:
   - `facenet_mobilenetv3.tflite` (~25 MB)
   - MediaPipe gezichtsdetectie (automatisch via Gradle)

3. **Database-setup** voor embeddings (Room/SQLite):
   - Tabel `known_person` met velden: `id`, `name`, `embedding`
   - DAO voor CRUD-operaties

## Stap 2: Voeg face recognition module toe

```bash
# In je project-root
cp -r facerecognition-scaffold facerecognition-module

# Pas naam aan in settings.gradle.kts:
include(":facerecognition-module")
```

Update `app/build.gradle.kts`:

```kotlin
dependencies {
    // ... bestaande dependencies
    implementation(project(":facerecognition-module"))
    
    // Timber voor logging
    implementation("com.jakewharton.timber:timber:5.0.1")
}
```

## Stap 3: Initialiseer pipeline in Application

```kotlin
import com.example.facerecognition.FaceRecognitionPipeline
import timber.log.Timber

class MyApplication : Application() {
    companion object {
        private var pipeline: FaceRecognitionPipeline? = null
        
        fun getPipeline(): FaceRecognitionPipeline? = pipeline
    }
    
    override fun onCreate() {
        super.onCreate()
        
        // Zet logging up
        Timber.plant(Timber.DebugTree())
        
        // Initialiseer gezichtsherkenning in background
        Thread {
            try {
                pipeline = FaceRecognitionPipeline(this@MyApplication)
                pipeline?.initialize(
                    faceNetModel = "facenet_mobilenetv3.tflite",
                    useGPU = true
                )
                
                pipeline?.configure {
                    matchThreshold = 0.5f  // Aanpasbaar
                }
                
                Timber.d("Gezichtsherkenning geïnitialiseerd")
            } catch (e: Exception) {
                Timber.e(e, "Fout bij init gezichtsherkenning")
            }
        }.start()
    }
}
```

## Stap 4: Integreer met deurbel-observer

In je `Application.onCreate()` of `DoorBellManager`:

```kotlin
import com.thingclips.smart.home.sdk.ThingHomeSdk
import com.thingclips.smart.ipc.camera.ThingIPCSdk
import com.thingclips.smart.ipc.camera.bean.ThingDoorBellCallModel
import com.thingclips.smart.ipc.camera.callback.ThingSmartDoorBellObserver

class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        
        // ... FaceRecognitionPipeline init ...
        
        // Registreer deurbel-observer
        val doorbell = ThingIPCSdk.getDoorbell().ipcDoorBellManagerInstance
        doorbell.addObserver(object : ThingSmartDoorBellObserver() {
            override fun doorBellCallDidReceivedFromDevice(
                callModel: ThingDoorBellCallModel?,
                deviceModel: DeviceBean?
            ) {
                if (callModel != null && deviceModel != null) {
                    handleDoorbellRing(callModel.devId, callModel.messageId)
                }
            }
        })
    }
    
    private fun handleDoorbellRing(devId: String, messageId: String) {
        // Snapshot ophalen en herkennen
        fetchSnapshotAndRecognize(devId, messageId)
    }
}
```

## Stap 5: Snapshot ophalen & herkennen

```kotlin
import com.example.facerecognition.matching.KnownPerson
import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private fun fetchSnapshotAndRecognize(devId: String, messageId: String) {
    val pipeline = MyApplication.getPipeline() ?: return
    
    val camera = ThingIPCSdk.getCameraInstance()?.createCameraP2P(devId)
    
    camera?.connect(devId, object : OperationDelegateCallBack {
        override fun onSuccess(sessionId: Int, requestId: Int, data: String) {
            camera.snapshot(
                picPath = context.cacheDir.absolutePath,
                fileName = "doorbell_${System.currentTimeMillis()}.jpg",
                activity = this@MyActivity,
                callback = object : OperationDelegateCallBack {
                    override fun onSuccess(s: Int, r: Int, filePath: String) {
                        // Snapshot gereed; herken gezicht
                        recognizeFromSnapshot(pipeline, filePath, messageId)
                    }
                    
                    override fun onFailure(s: Int, r: Int, errCode: Int) {
                        Timber.e("Snapshot mislukt: fout $errCode")
                        notifyUser("Snapshot mislukt", messageId)
                    }
                }
            )
        }
    })
}

private fun recognizeFromSnapshot(
    pipeline: FaceRecognitionPipeline,
    snapshotPath: String,
    messageId: String
) {
    val scope = CoroutineScope(Dispatchers.Main)
    
    scope.launch(Dispatchers.IO) {
        try {
            // Laad snapshot
            val bitmap = BitmapFactory.decodeFile(snapshotPath)
                ?: throw Exception("Kan snapshot niet laden")
            
            // Laad bekende personen uit database
            val knownPersons = database.knownPersonDao().getAll()
            
            // Voer herkenning uit
            val result = pipeline.recognizeFromSnapshot(bitmap, knownPersons)
            
            // Toon resultaat
            showNotification(result.personName, result.success, messageId)
            
            bitmap.recycle()
        } catch (e: Exception) {
            Timber.e(e, "Fout bij gezichtsherkenning")
            showNotification("Fout", false, messageId)
        }
    }
}
```

## Stap 6: Toon notificatie

```kotlin
import android.app.NotificationManager
import androidx.core.app.NotificationCompat

private fun showNotification(
    personName: String,
    isKnown: Boolean,
    messageId: String
) {
    val title = if (isKnown) {
        "$personName staat voor de deur"
    } else {
        "Onbekend persoon voor de deur"
    }
    
    val notif = NotificationCompat.Builder(context, "doorbell_channel")
        .setContentTitle(title)
        .setContentText(if (isKnown) "Herkend" else "Onbekend")
        .setSmallIcon(R.drawable.ic_doorbell)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .build()
    
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    notificationManager?.notify(messageId.hashCode(), notif)
}
```

## Stap 7: Voeg bekende personen toe (via Google Photos)

Dit volgt uit Fase 3 van het stappenplan (eigen app-gezichtsherkenning.md).

Kort:
1. Gebruiker tikt "Persoon toevoegen"
2. Google Photos Picker API gaat open
3. Gebruiker selecteert foto's van Jan
4. App laadt foto's, detecteert gezicht, berekent embedding via pipeline
5. Opslaan in database: `KnownPerson(name="Jan", embedding=...)`

Voorbeeld:

```kotlin
import com.example.facerecognition.detection.MediaPipeFaceDetector
import com.example.facerecognition.matching.KnownPerson

private fun addKnownPersonFromPhoto(
    photoPath: String,
    personName: String,
    pipeline: FaceRecognitionPipeline
) {
    Thread {
        try {
            val bitmap = BitmapFactory.decodeFile(photoPath)
                ?: throw Exception("Foto onleesbaar")
            
            // Detecteer gezicht
            val detector = MediaPipeFaceDetector(context)
            detector.initialize()
            val faces = detector.detectFaces(bitmap)
            
            if (faces.isNotEmpty()) {
                val primaryFace = faces[0]
                val faceCrop = detector.cropFace(bitmap, primaryFace)
                
                // Bereken embedding
                val embedding = pipeline.computeEmbedding(faceCrop)
                
                // Opslaan
                val knownPerson = KnownPerson(
                    id = UUID.randomUUID().toString(),
                    name = personName,
                    embedding = embedding
                )
                
                database.knownPersonDao().insert(knownPerson)
                Timber.d("Persoon opgeslagen: $personName")
            } else {
                Timber.w("Geen gezicht gevonden in foto")
            }
            
            detector.close()
            bitmap.recycle()
        } catch (e: Exception) {
            Timber.e(e, "Fout bij toevoegen persoon")
        }
    }.start()
}
```

## Stap 8: Aanpassing & debugging

### Drempel aanpassen

```kotlin
pipeline.configure {
    matchThreshold = 0.45f  // Lager = meer "matches"
}
```

### Debug-logging

```kotlin
// In FaceRecognitionPipeline:
Timber.d("Stap 1: %d gezichten gedetecteerd", detections.size)
Timber.d("Stap 3: Embedding berekend (%dD)", embedding.size)
Timber.d("Match: ${match.personName} (score: ${match.score})")
```

### Testen

Maak test-data:

```kotlin
@Test
fun testRecognition() {
    val testBitmap = createTestBitmap()
    val knownPerson = KnownPerson("test-1", "TestPerson", FloatArray(128) { 0.5f })
    
    val result = pipeline.recognizeFromSnapshot(testBitmap, listOf(knownPerson))
    
    assertTrue(result.success)
    assertEquals("TestPerson", result.personName)
}
```

## Veelgestelde vragen

**Q: Hoe snel is herkenning?**
A: ~500-700ms op CPU, sneller met GPU.

**Q: Werkt het offline?**
A: Ja, alles gebeurt lokaal op het toestel.

**Q: Kan ik het drempel aanpassen?**
A: Ja, via `pipeline.configure { matchThreshold = 0.6f }`.

**Q: Wat als geen gezicht gedetecteerd?**
A: `RecognitionResult.success == false`, reden: "Geen gezicht gedetecteerd".

**Q: Meerdere gezichten tegelijk?**
A: Gebruik `pipeline.recognizeAllFaces()` voor alle gezichten; default is het vertrouwdste gezicht.

## Volgende stappen

1. **Google Photos Picker**: Fase 2-3 uitwerken
2. **Database**: Room-setup voor embedding-opslag
3. **UI**: "Bekende personen beheren"-scherm
4. **Tuning**: drempel-testen met echte foto's
5. **Privacy**: privacy-beleid toevoegen aan app

## Hulp & problemen

- Timber logging gebruiken: `Timber.d()`, `Timber.e()`
- Model-bestanden checken: `app/src/main/assets/`
- GPU-fallback: automatic; controleert `CompatibilityList`
- Threading: use `Dispatchers.IO` voor zware taken
