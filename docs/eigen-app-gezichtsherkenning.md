# Architectuur: eigen deurbel-app met on-device gezichtsherkenning (Google Photos)

Dit document beschrijft de architectuur en aanpak voor een **eigen Tuya-deurbel-app** die niet alleen
weet *dat* er iemand voor de deur staat, maar ook *wie* — met op-toestel gezichtsherkenning en
referentiefoto's uit Google Photos.

> **Vereist voorkennis:** lees eerst [Onderzoek: (video)deurbel-integratie](deurbel-integratie.md)
> voor de SDK-basics (Tuya IoT Platform, device-instanties, belmelding, snapshot/video).

## 1. Waarom on-device herkenning?

Google biedt geen publieke API voor individuele gezichtsherkenning (alleen detectie: "er zit een
gezicht op positie X"). On-device herkenning bouwt de identificatie zelf:

- **Privacy:** geen gezicht uploadt naar de cloud; alles blijft op het toestel.
- **Kosten:** geen API-calls, geen cloud-verwerking.
- **Betrouwbaarheid:** niet afhankelijk van internetverbinding tijdens herkenning (snapshot is
  al lokaal).

## 2. Google Photos API: Picker in plaats van Library

Sinds 31 maart 2025 kan de **Library API** geen bestaande Google Photos-bibliotheek meer uitlezen.
De **Photos Picker API** is het moderne alternatief: gebruiker selecteert zelf foto's via een door
Google gehost selectiescherm, en de app krijgt tijdelijke (±60 min) mediaItem-URL's en metadata.

**Stappenplan (praktisch):**

1. Gebruiker tikt in de app op "Voeg persoon toe" (bv. "Jan").
2. App opent Google OAuth-flow (scope: `https://www.googleapis.com/auth/photospicker.mediaitems.readonly`).
3. Google's selectiescherm verschijnt; gebruiker kiest paar foto's van Jan.
4. App downloadt de foto's van de gegeven `baseUrl`'s (wees snel: ~60 min geldig).
5. Per foto: gezicht detecteren (MediaPipe) → embedding berekenen (FaceNet) → opslaan
   (`naam="Jan"`, `embedding=[0.12, -0.45, ...]`).
6. Foto's zélf worden niet opgeslagen; alleen embeddings + naam.

## 3. Volledig architectuuroverzicht

```
Iemand belt aan
    │
    ▼
ThingSmartDoorBellObserver.doorBellCallDidReceivedFromDevice()
    │ (zie deurbel-integratie.md §4.2)
    │
    ▼
IThingSmartCameraP2P.snapshot(picPath, fileName, ...)
    │ (zie deurbel-integratie.md §4.3)
    │ → foto opgeslagen op disk
    │
    ▼
MediaPipe FaceDetector → gezicht(en) detecteren en croppen
    │
    ▼
Crop → FaceNet TFLite model → 128D / 512D embedding
    │
    ▼
Cosine similarity / L2-afstand tegen lokale referentie-embeddings
    │
    ├─► Match gevonden (similarity > drempel, bv. 0.5)
    │   └─► "Jan staat voor de deur"
    │
    └─► Geen match (< drempel)
        └─► "Onbekend persoon"
    │
    ▼
Push-notificatie tonen (+ UI naam + snapshot)
    │
    ▼
Gebruiker accepteert/weigert de bezoekeroproep (via Tuya SDK)
```

## 4. Technische keuzes

### 4.1 Gezichtsdetectie: MediaPipe

- **Gradle:** `com.google.mediapipe:tasks-vision:0.20.2` (of recenter).
- **Wat het doet:** detecteert gezichten in een afbeelding, geeft bounding box + landmarks
  (ogen, mond, enz).
- **Waarom:** snelle CPU-verwerking, goed onderhouden, voorgetraind model meegeleverd.
- **In code:**
  ```kotlin
  val faceDetector = FaceDetector.createFromOptions(
      context,
      FaceDetectorOptions.builder()
          .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_detection.tflite").build())
          .build()
  )
  val result = faceDetector.detect(image)  // → List<Detection>, elk met bounding box
  ```

### 4.2 Gezichtsherkenning: FaceNet TensorFlow Lite

- **Wat het doet:** voert een ingestuurde gezichtscrop in via een neuraal netwerk; geeft een
  vaste 128D of 512D vector terug ("embedding").
- **Waarom:** compact model (~25 MB), snelle inferentie op Android CPU, breed onderzocht,
  publieke pre-trained weights beschikbaar.
- **Model-bron:** bv.
  [facenet_mobilenetv3.tflite](https://tfhub.dev/google/lite-model/facenet/1)
  ([TensorFlow Hub](https://tfhub.dev/)).
- **Gradle:** `org.tensorflow:tensorflow-lite:2.13.0` (of recenter).
- **In code:**
  ```kotlin
  val interpreter = Interpreter(loadModelFile("facenet_mobilenetv3.tflite"))
  val inputArray = Array(1) { Array(112) { Array(112) { FloatArray(3) } } }  // 112x112 RGB
  // Vul inputArray in met genormaliseerde pixel-waarden van de gezichtscrop
  val outputArray = Array(1) { FloatArray(128) }  // 128D embedding
  interpreter.run(inputArray, outputArray)
  val embedding = outputArray[0]  // FloatArray met 128 dimensies
  ```

### 4.3 Matching: cosine similarity of L2-afstand

Vergelijk gegenereerde embedding met opgeslagen referentie-embeddings van bekende personen:

```kotlin
fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    val dotProduct = a.zip(b).sumOf { (x, y) -> (x * y).toDouble() }
    val normA = Math.sqrt(a.sumOf { (it * it).toDouble() })
    val normB = Math.sqrt(b.sumOf { (it * it).toDouble() })
    return (dotProduct / (normA * normB)).toFloat()
}

// Gegenereerde embedding vergelijken met alle bekende
val queryEmbedding = ... // FloatArray, zojuist van FaceNet
val knownPersons = db.getAllKnownPersons()  // List<KnownPerson> met embedding
val matches = knownPersons.mapNotNull { person ->
    val similarity = cosineSimilarity(queryEmbedding, person.embedding)
    if (similarity > 0.5) person.name to similarity else null
}.sortByDescending { it.second }

if (matches.isNotEmpty()) {
    Log.d("FaceRecognition", "Match: ${matches.first().first}")
} else {
    Log.d("FaceRecognition", "Unknown person")
}
```

- **Drempelwaarde (0.5):** empirisch bepalen met testfoto's. Lager = meer "matches", hoger =
  strenger. Gebruiker kan dit later fijnslijpen.

### 4.4 Lokale opslag van embeddings: Room of ObjectBox

**Optie A — Room + SQLite (aanbevolen voor start)**

```kotlin
@Entity
data class KnownPerson(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val embedding: ByteArray  // FloatArray serialized as ByteArray
)

@Dao
interface KnownPersonDao {
    @Insert suspend fun insert(person: KnownPerson)
    @Query("SELECT * FROM known_person") suspend fun getAll(): List<KnownPerson>
    @Delete suspend fun delete(person: KnownPerson)
}
```

- Voordeel: standaard Android-stack, geen extra dependencies.
- Nadeel: geen native vector-indexing (bij veel personen wordt vergelijken langzamer, maar voor
  10–100 bekende personen is dit geen issue).

**Optie B — ObjectBox (sneller voor grote datasets)**

```kotlin
@Entity
data class KnownPerson(
    var id: Long = 0,
    var name: String = "",
    var embedding: ByteArray = byteArrayOf()  // Vector; ObjectBox indexeert dit native
)
```

- Voordeel: ingebouwde vector-similariteit queries.
- Nadeel: extra dependency, maar kleiner voetafdruk dan SQLite voor dit geval.

**Aanbeveling voor start:** Room. Te-upgraden naar ObjectBox als de dataset groeit.

## 5. Integratie met Tuya-deurbel-flow

De herkenningspipeline haalt zijn invoer uit twee bestaande onderdelen van de Tuya SDK (al
beschreven in [deurbel-integratie.md](deurbel-integratie.md)):

### 5.1 Belmelding ontvangen

Registreer in `Application.onCreate()` (zie §4.2 van deurbel-integratie.md):

```kotlin
val doorbell = ThingIPCSdk.getDoorbell().ipcDoorBellManagerInstance
doorbell.addObserver(object : ThingSmartDoorBellObserver() {
    override fun doorBellCallDidReceivedFromDevice(
        callModel: ThingDoorBellCallModel?,
        deviceModel: DeviceBean?
    ) {
        // Stap 1: Snapshot ophalen → doorgeef naar herkenning
        fetchSnapshotAndRecognize(callModel?.devId, callModel?.messageId)
    }
})
```

### 5.2 Snapshot ophalen

(Zie §4.3 van deurbel-integratie.md; hier samengevat):

```kotlin
fun fetchSnapshotAndRecognize(devId: String?, messageId: String?) {
    val device = ThingIPCSdk.getCameraInstance()?.createCameraP2P(devId)
    
    device?.connect(devId, object : OperationDelegateCallBack {
        override fun onSuccess(sessionId: Int, requestId: Int, data: String) {
            device.snapshot(
                "/data/data/com.example.doorbell/cache",
                "snapshot_${System.currentTimeMillis()}.jpg",
                activity,
                object : OperationDelegateCallBack {
                    override fun onSuccess(s: Int, r: Int, data: String) {
                        // Snapshot beschikbaar op pad $data
                        recognizeAndNotify(data, messageId)
                    }
                }
            )
        }
    })
}
```

### 5.3 Snapshot herkennen + notificatie

```kotlin
fun recognizeAndNotify(snapshotPath: String, messageId: String?) {
    // 1. Gezicht detecteren
    val bitmap = BitmapFactory.decodeFile(snapshotPath)
    val detections = faceDetector.detect(bitmap)
    
    if (detections.isEmpty()) {
        notifyUser("Geen gezicht gedetecteerd", messageId)
        return
    }
    
    // 2. Crop eerste gezicht (meest waarschijnlijk de beller)
    val crop = cropFaceFromBitmap(bitmap, detections[0].boundingBox)
    
    // 3. Embedding berekenen
    val embedding = computeEmbedding(crop)
    
    // 4. Matching
    val knownPersons = db.getAllKnownPersons()
    val bestMatch = knownPersons
        .maxByOrNull { cosineSimilarity(embedding, it.embedding) }
        .takeIf { it != null && cosineSimilarity(embedding, it.embedding) > 0.5 }
    
    // 5. Notificatie
    if (bestMatch != null) {
        notifyUser("${bestMatch.name} staat voor de deur", messageId, snapshotPath)
    } else {
        notifyUser("Onbekend persoon voor de deur", messageId, snapshotPath)
    }
}
```

## 6. Privacy en juridische aandachtspunten

### 6.1 Gegevenstypen

- **Gezichtsembeddings:** biometrische persoonsgegevens (AVG/GDPR bijzondere categorie).
- **Snapshots:** optioneel opgeslagen (en kunnen herkenning herberekenen), maar niet nodig voor
  identificatie.
- **Google Photos API:** gebruiker selecteert zélf welke foto's gedeeld worden; OAuth-token blijft
  onder gebruiker's controle.

### 6.2 Huishoudelijke uitzondering

Voor **puur persoonlijk gebruik** (eigenaar van de app, gezinsleden) geldt onder AVG artikel 2(2)c
de "huishoudelijke uitzondering" — je hoeft niet formeel toestemming te vragen voor gezichtsgegevens
voor eigen huishouding. **Dit vervalt zodra je de app publiceert of breder deelt.**

### 6.3 Bezoekers

- Bezoekers worden zonder expliciete individuele toestemming gefilmd/herkend — praktijk voor alle
  deurbelcamera's, maar je bent verantwoordelijk voor het naleven van lokale privacywetgeving (bv.
  bordje "deze deurbelcamera is in werking").
- Omdat alles lokaal verwerkt blijft (geen cloud-upload van gezichten), is het risico laag, maar
  nog steeds aanwezig.

### 6.4 Aanbevelingen

1. **Lokale verwerking:** niet veranderen; gezicht naar cloud uploaden vergroot risico's drastisch.
2. **Opslag:** embeddings + naam opslaan is acceptabel; foto's zélf weglaten voor minste risico.
3. **Transparantie:** gebruiker inlichten dat de app gezichtsherkenning gebruikt (privacy
   policy, app-beschrijving).
4. **Datadeletion:** gebruiker moet kunnen (a) bekende personen verwijderen, (b) snapshots
   wissen.

**Disclaimer:** dit is geen juridisch advies; vraag je lokale raadgever voordat je de app publiceert.

## 7. Stappenplan — bouw in vijf fasen

### Fase 1: Werkende basis-deurbel-app
**Doel:** deurbel-events ontvangen en snapshots ophalen (geen herkenning noch Google-integratie
nog).

- Herbruik `tuya-home-android-sdk-sample-kotlin` modules `app`, `home`, `ipc`.
- Login + Home-selectie werkend krijgen.
- `ThingSmartDoorBellObserver` koppelen aan een "incoming call"-UI.
- Snapshot-knop implementeren (§4.3 van deurbel-integratie.md).

**Vervolgstap (als gewenst):** ik kan een scaffold `doorbell-minimal` module opzetten.

### Fase 2: Google Cloud-project + OAuth-setup
**Doel:** Google Picker API verbonden, maar nog geen app-UI.

- Google Cloud-console: project + OAuth 2.0 Client ID (Android app type).
- Photos Picker API inschakelen.
- Credentiële opslaan in app (of indien haalbaar, Secrets management).

**Vervolgstap:** ik kan een `GooglePhotosAuth` helper-module schrijven.

### Fase 3: "Bekende personen" UI + opslag
**Doel:** gebruiker kan foto's selecteren van bekend persoon en lokaal opslaan.

- Scherm "Voeg persoon toe" met naam-invoer.
- Tik opent Google Picker → user selecteert foto's.
- MediaPipe + FaceNet setup: gezichten detecteren, embeddings berekenen, opslaan in Room.
- Scherm "Bekende personen" listeert allen (met opties: bewerken, verwijderen).

**Vervolgstap:** ik kan `PersonManagement` + `FaceRecognitionPipeline` modules scaffold.

### Fase 4: Live herkenning in deurbel-flow
**Doel:** bij bellen → snapshot → herkennen → notificatie met naam.

- Integreer Fase 3-pipeline in Fase 1 `ThingSmartDoorBellObserver` callback.
- Matching-logica + drempel-tuning.

**Vervolgstap:** ik kan integratie-code voorbereiden.

### Fase 5: UI-afronding + fijnstelling
**Doel:** UX-verbetering en fijnstelling.

- Notificatie-UI (naam + snapshot).
- Drempel-instellingen (gebruiker kan confidence-level kiezen).
- Snapshots wissen / archiveren.
- Privacy-policy in de app.

## 8. Wat je zelf moet regelen

Voordat je start, zorg voor:

1. **Tuya IoT Platform:**
   - Account aanmaken op https://iot.tuya.com
   - App registreren (App Key + Secret).
   - SHA256 van je debug-keystore registreren.
   (Details: zie deurbel-integratie.md §3.)

2. **Google Cloud-project:**
   - Project aanmaken op https://console.cloud.google.com
   - Photos Picker API inschakelen.
   - OAuth 2.0 Client ID (type: "Android app") aanmaken.
     - Package name: `com.example.doorbell` (of jouw app-package).
     - SHA-1 fingerprint van je Signing Certificate.
     ([Gids](https://developers.google.com/android/guides/client-auth))
   - Akkoord met [Google Photos Picker API ToS](https://developers.google.com/photos/picker/guides).

3. **Lokale omgeving:**
   - Android Studio + Kotlin.
   - SDK version 28+ (ideaal 31+).

## 9. Genuttig lesmateriaal

- **MediaPipe FaceDetector:**
  https://developers.google.com/mediapipe/solutions/vision/face_detector
- **FaceNet TensorFlow Lite:**
  https://tfhub.dev/google/lite-model/facenet/1
- **Google Photos Picker API:**
  https://developers.google.com/photos/picker
- **Room Database:**
  https://developer.android.com/training/data-storage/room
- **On-device face recognition (Droidcon voorbeeld):**
  https://www.droidcon.com/2024/07/26/building-on-device-face-recognition-in-android/
- **ProAndroidDev — Face Recognition:**
  https://proandroiddev.com/building-on-device-face-recognition-in-android-076a40dbaac6

## Volgende stap

- Kies je startpunt (Fase 1–3 afhankelijk van voortgang).
- Vraag me om code-scaffolds / voorbeelden voor de fase(n) die je tackelt.
- Laat weten als je vragen hebt over de keuzes hierboven (Google-API's, FaceNet, matching).
