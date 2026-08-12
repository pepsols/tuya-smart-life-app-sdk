# Face Recognition Scaffold

Code-scaffolds voor on-device gezichtsherkenning in een Android-deurbel-app.

## Structuur

```
facerecognition-scaffold/
├── build.gradle.kts                 # Dependencies
├── src/main/kotlin/com/example/facerecognition/
│   ├── detection/
│   │   └── MediaPipeFaceDetector.kt         # Gezichtsdetectie + preprocessing
│   ├── embedding/
│   │   └── FaceNetEmbedder.kt               # Embedding-berekening (TensorFlow Lite)
│   ├── matching/
│   │   └── FaceMatcher.kt                   # Matching & similarity-berekening
│   ├── FaceRecognitionPipeline.kt           # Integratiemodule (alles samen)
│   └── example/
│       └── DoorbellRecognitionExample.kt   # Voorbeeld-code voor deurbel-app
└── README.md
```

## Installatie

### 1. Voeg module toe aan je Android-project

```bash
# In je project root (naast app/ folder):
cp -r facerecognition-scaffold/.. facerecognition-module/
```

### 2. Voeg toe aan settings.gradle.kts

```kotlin
include(":facerecognition-module")
```

### 3. Voeg dependency toe aan app/build.gradle.kts

```kotlin
dependencies {
    implementation(project(":facerecognition-module"))
}
```

### 4. Download TFLite-modellen

Voeg aan `app/src/main/assets/`:

- **FaceNet MobileNetV3** (~25 MB):
  ```bash
  wget https://tfhub.dev/google/lite-model/facenet/1?lite-format=tflite \
    -O app/src/main/assets/facenet_mobilenetv3.tflite
  ```

- **MediaPipe Face Detection** (automatisch gedownload via Gradle):
  - Zit in `com.google.mediapipe:tasks-vision` package

## Basisgebruik

### Initialisatie (eenmalig)

```kotlin
import com.example.facerecognition.FaceRecognitionPipeline

class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        
        // Initialiseer herkenning-pipeline
        val pipeline = FaceRecognitionPipeline(this)
        lifecycleScope.launch {
            pipeline.initialize(useGPU = true)
        }
    }
}
```

### Gezichtsherkenning op snapshot

```kotlin
import com.example.facerecognition.matching.KnownPerson
import android.graphics.BitmapFactory

// Laad snapshot van deurbel
val bitmap = BitmapFactory.decodeFile("/path/to/snapshot.jpg")

// Laad bekende personen (uit Room/SQLite)
val knownPersons = listOf(
    KnownPerson("jan-001", "Jan", jan_embedding),
    KnownPerson("marie-001", "Marie", marie_embedding),
)

// Voer herkenning uit
lifecycleScope.launch {
    val result = pipeline.recognizeFromSnapshot(bitmap, knownPersons)
    
    if (result.success) {
        println("Herkend: ${result.personName} (score: ${result.matchScore})")
    } else {
        println("Onbekend persoon (reden: ${result.reason})")
    }
}
```

### Configuratie (matching-opties)

```kotlin
pipeline.configure {
    matchingMethod = MatchingMethod.COSINE_SIMILARITY  // of L2_DISTANCE
    matchThreshold = 0.5f                               // Aanpasbaar via instellingen
}
```

## Klasses en API

### MediaPipeFaceDetector

Detecteert gezichten in afbeeldingen.

```kotlin
val detector = MediaPipeFaceDetector(context)
detector.initialize()

val bitmap = BitmapFactory.decodeFile(path)
val faces = detector.detectFaces(bitmap)  // List<DetectedFace>

for (face in faces) {
    val crop = detector.cropFace(bitmap, face, padding = 10)
    val preprocessed = detector.preprocessFaceForFaceNet(crop)
}

detector.close()
```

### FaceNetEmbedder

Berekent embeddings (128D of 512D vectoren).

```kotlin
val embedder = FaceNetEmbedder(context)
embedder.initialize("facenet_mobilenetv3.tflite", useGPU = true)

val embedding = embedder.computeEmbedding(faceCrop)  // FloatArray, size=128

val embeddings = embedder.computeEmbeddingsBatch(listOf(crop1, crop2, crop3))

embedder.close()
```

### FaceMatcher

Vergelijkt embeddings met bekende personen.

```kotlin
val matcher = FaceMatcher()

val knownPersons = listOf(
    KnownPerson("id1", "Jan", jan_embedding),
    KnownPerson("id2", "Marie", marie_embedding),
)

val result = matcher.match(
    queryEmbedding,
    knownPersons,
    method = MatchingMethod.COSINE_SIMILARITY,
    threshold = 0.5f
)

if (result != null) {
    println("Match: ${result.personName} (score: ${result.score})")
} else {
    println("Geen match")
}
```

### FaceRecognitionPipeline

Integreert alles: detectie → embedding → matching.

```kotlin
val pipeline = FaceRecognitionPipeline(context)
pipeline.initialize()

// Volledige herkenning in één stap
val result = pipeline.recognizeFromSnapshot(snapshotBitmap, knownPersons)

// Of: herken alle gezichten in afbeelding (voor toekomst)
val results = pipeline.recognizeAllFaces(snapshotBitmap, knownPersons)

pipeline.close()
```

## Opties en aanpassingen

### Matching-algoritmen

- **COSINE_SIMILARITY** (aanbevolen): sneller, goed voor gezichtsembeddings
- **L2_DISTANCE**: traditionele Euclidische afstand
- **EUCLIDEAN_DISTANCE**: alias voor L2

### Drempel-aanpassing

```kotlin
pipeline.configure {
    matchThreshold = 0.4f  // Lager = minder streng (meer "matches")
    matchThreshold = 0.6f  // Hoger = strenger (meer "onbekend")
}
```

Aanbevolen: 0.5f als startpunt, dan empirisch testen.

### GPU-versnelling

```kotlin
embedder.initialize("facenet_mobilenetv3.tflite", useGPU = true)
// Standaard: probeert GPU te gebruiken; terugval naar CPU als niet beschikbaar
```

### Alternative FaceNet-modellen

```kotlin
// MobileNetV3 (standaard, klein, snel)
embedder.initialize("facenet_mobilenetv3.tflite", useGPU = true)

// ResNet50 (groter, langzamer, mogelijk nauwkeuriger)
// embedder.initialize("facenet_resnet50.tflite", useGPU = true)
```

Download van [TensorFlow Hub](https://tfhub.dev/google/lite-model/facenet).

## Integratie met Tuya deurbel-app

Zie `DoorbellRecognitionExample.kt` voor een volledig voorbeeld.

Kort: wanneer `ThingSmartDoorBellObserver.doorBellCallDidReceivedFromDevice()` triggert,
snapshot ophalen via `IThingSmartCameraP2P.snapshot()`, en dan:

```kotlin
doorbellExample.processDoorbellSnapshot(
    snapshotPath = "/data/data/com.example.doorbell/cache/snapshot.jpg",
    messageId = callModel.messageId,
    loadKnownPersonsCallback = { db.getAllKnownPersons() },
    onResult = { name, isKnown ->
        showNotification("$name staat voor de deur")
    }
)
```

## Prestaties

- **MediaPipe detectie**: ~100-200ms per afbeelding (CPU)
- **FaceNet embedding**: ~300-500ms per gezicht (CPU), sneller met GPU
- **Matching**: ~10ms (typisch)
- **Totaal**: ~500-700ms voor volledige pipeline (CPU), sneller met GPU

Aanpasbaar door:
- GPU-versnelling inschakelen
- Afbeelding downscalen vóór detectie
- Batch-verwerking voor meerdere gezichten

## Problemen & debug

### Geen model gevonden

```
Fout: Kan FaceNet-model niet laden
```

**Oplossing:** Zorg dat `facenet_mobilenetv3.tflite` in `assets/` staat.

### Allemaal "Onbekend"

- Controleer `matchThreshold`: misschien te hoog (0.6+)?
- Controleer kwaliteit van referentie-embeddings: gezichten frontaal, goed belicht?
- Test `computeConfidence()` voor debugging top-2-scoring.

### Crash bij GPU

```
GPU-delegate niet beschikbaar
```

**Oplossing:** Stel `useGPU = false` in of upgrade naar GPU-capable device.

### Trage herkenning

- Upgrade naar GPU-versnelling
- Downscale snapshot vóór detectie
- Beperk aantal bekende personen (matching wordt langzamer met meer personen)

## Volgende stappen

1. **Embedding-opslag**: integreer met Room/SQLite (zie `architecture.md`)
2. **Google Photos Picker**: download referentiefoto's en berekenen embeddings
3. **UI-integratie**: toon resultaat in notificatie en app-scherm
4. **Tuning**: drempel-aanpassingen, snelheid-tests, valse positieve/negatieven checken

## Referenties

- [MediaPipe Face Detection](https://developers.google.com/mediapipe/solutions/vision/face_detector)
- [FaceNet TensorFlow Hub](https://tfhub.dev/google/lite-model/facenet/1)
- [TensorFlow Lite Android Guide](https://www.tensorflow.org/lite/android)
- [Droidcon: On-Device Face Recognition](https://www.droidcon.com/2024/07/26/building-on-device-face-recognition-in-android/)
