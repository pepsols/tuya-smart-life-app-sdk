# Onderzoek: (video)deurbel-integratie met de Tuya Smart Life App SDK

Dit document beschrijft de bevindingen van een onderzoek naar hoe een (video)deurbel-apparaat
(Tuya-categorie *IPC/camera* of *video-lock*) aangestuurd en uitgelezen kan worden via de Tuya
Smart Life App SDK, en welke mogelijkheden er zijn om hier een eigen (minimale) app voor te bouwen.

Het onderzoek is gebaseerd op de Kotlin sample-submodule (`tuya-home-android-sdk-sample-kotlin`,
map `homesdk_sample/`), met name de modules `device_management`, `ipc` en `lock`.

## 1. Hoe een deurbel-device in de SDK past

Een deurbel valt in de praktijk in één van twee Tuya-categorieën, en de sample routeert er ook zo
naartoe (`DeviceMgtAdapter.itemClicked()` in `device_management`):

1. **IPC/camera-categorie** (echte video-deurbel met P2P-videostream) — gedetecteerd via
   `ThingIPCSdk.getCameraInstance()?.isIPCDevice(devId)`. Dit is de meest waarschijnlijke categorie
   voor een "slimme deurbel met camera en belknop".
2. **Video-lock-categorie** (`videolock_1w_1`) — een slot met ingebouwde deurbel/camera, afgehandeld
   via de gewone DP-listener in plaats van de IPC/P2P-API's.

De sample-repo herkent categorieën dus niet via harde strings als `"videobell"`, maar laat de SDK
zelf bepalen (`isIPCDevice`, `isLowPowerDevice`) of stuurt op het bekende `categoryCode`
(`LockDeviceUtils.kt`).

## 2. Benodigde onderdelen (SDK-classes)

| Doel | Belangrijkste class(es) |
|---|---|
| Device-instantie | `ThingHomeSdk.newDeviceInstance(devId)` → `IThingDevice` |
| Device-status/DP's uit cache | `ThingHomeSdk.getDataInstance().getDeviceBean(devId)` |
| DP-updates & online-status | `IDevListener` (`onDpUpdate`, `onStatusChanged`, ...) |
| Commando's sturen | `IThingDevice.publishDps(dpsJson, IResultCallback)` |
| Video-sessie (P2P) | `ThingIPCSdk.getCameraInstance()?.createCameraP2P(devId)` → `IThingSmartCameraP2P` |
| Belmelding (ring-event) | `ThingIPCSdk.getDoorbell().ipcDoorBellManagerInstance` + `ThingSmartDoorBellObserver` |
| Login | `ThingHomeSdk.getUserInstance().loginWithEmail/loginWithPhonePassword(...)` |

Package-namespace van de echte SDK: `com.thingclips.smart.*` (Tuya's nieuwere "Thing"-merknaam;
`com.tuya.*` wordt in deze sample alleen voor eigen app-code gebruikt).

## 3. Vereisten / setup

1. **Tuya IoT Platform account** met een geregistreerde app (App Key + App Secret).
2. Debug-keystore's **SHA256** registreren op het Tuya IoT-platform (vanaf SDK 3.29.5+), anders
   krijg je een "illegal client"-fout.
3. SDK-init in `Application.onCreate()`:
   ```kotlin
   ThingHomeSdk.init(this)
   ```
4. Inloggen (e-mail of telefoon+wachtwoord) en een actieve **Home** (gezin) selecteren — devices
   worden altijd per Home opgevraagd.
5. Voor camera/IPC-functionaliteit extra Gradle-dependencies:
   ```groovy
   api 'com.thingclips.smart:thingsmart-ipcsdk:6.7.0+'
   implementation 'com.thingclips.smart:thingsmart-ipc-camera-cloudtool:5.0.0'
   implementation 'com.thingclips.smart:thingsmart-ipc-camera-timeline:1.1.0'
   ```

## 4. Voorbeeldcode

> Alle SDK-aanroepen zijn callback-based (geen coroutines/Flow in de officiële sample). De
> voorbeelden hieronder volgen exact het patroon uit de sample-repo.

### 4.1 Status/DP's uitlezen + live updates ontvangen

```kotlin
class DeurbelController(private val devId: String) {

    private var device: IThingDevice? = null

    fun start() {
        // Laatst bekende status direct uit cache
        val bean = ThingHomeSdk.getDataInstance().getDeviceBean(devId)
        Log.d("Deurbel", "online=${bean?.isOnline}, dps=${bean?.dps}")

        // Live listener voor DP-updates en online/offline
        device = ThingHomeSdk.newDeviceInstance(devId)
        device?.registerDevListener(object : IDevListener {
            override fun onDpUpdate(devId: String, dpStr: String) {
                Log.d("Deurbel", "DP update: $dpStr")   // bv. {"1":true} = beweging/bel gedetecteerd
            }
            override fun onRemoved(devId: String) {}
            override fun onStatusChanged(devId: String, online: Boolean) {
                Log.d("Deurbel", "Online status: $online")
            }
            override fun onNetworkStatusChanged(devId: String, status: Boolean) {}
            override fun onDevInfoUpdate(devId: String) {}
        })
    }

    fun stop() {
        device?.onDestroy()   // belangrijk: ontkoppelt listener + ruimt device-instantie op
    }
}
```

### 4.2 Belmelding (ring-event) ontvangen

Dit registreer je **één keer, app-breed**, in `Application.onCreate()` — niet per scherm — zodat je
ook een belmelding krijgt terwijl de app niet op het deurbel-scherm staat:

```kotlin
class BaseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ThingHomeSdk.init(this)

        val doorbell = ThingIPCSdk.getDoorbell().ipcDoorBellManagerInstance
        doorbell.addObserver(object : ThingSmartDoorBellObserver() {
            override fun doorBellCallDidReceivedFromDevice(
                callModel: ThingDoorBellCallModel?,
                deviceModel: DeviceBean?
            ) {
                // Toon inkomende-oproep-scherm / notificatie
                // callModel!!.devId, callModel.messageId gebruiken om op/af te nemen
            }
            override fun doorBellCallDidCanceled(callModel: ThingDoorBellCallModel?) { }
            override fun doorBellCallDidHangUp(callModel: ThingDoorBellCallModel?) { }
            override fun doorBellCallDidAnsweredByOther(callModel: ThingDoorBellCallModel?) { }
        })
    }
}
```

Oproep beantwoorden/weigeren:

```kotlin
doorbell.answerDoorBellCall(messageId)
doorbell.refuseDoorBellCall(messageId)
doorbell.hangupDoorBellCall(messageId)
```

### 4.3 Snapshot / live video ophalen

```kotlin
class DeurbelVideo(private val devId: String) {

    private var cameraP2P: IThingSmartCameraP2P<Any>? = null

    fun connectAndPreview(videoView: View, clarity: Int) {
        // Deurbellen zijn vaak "low power" en moeten eerst gewekt worden
        if (ThingIPCSdk.getCameraInstance()?.isLowPowerDevice(devId) == true) {
            ThingIPCSdk.getDoorbell()?.wirelessWake(devId)
        }

        cameraP2P = ThingIPCSdk.getCameraInstance()?.createCameraP2P(devId)
        cameraP2P?.connect(devId, object : OperationDelegateCallBack {
            override fun onSuccess(sessionId: Int, requestId: Int, data: String) {
                cameraP2P?.startPreview(clarity, object : OperationDelegateCallBack {
                    override fun onSuccess(s: Int, r: Int, d: String) { /* stream loopt */ }
                    override fun onFailure(s: Int, r: Int, errCode: Int) { }
                })
            }
            override fun onFailure(sessionId: Int, requestId: Int, errCode: Int) { }
        })
    }

    fun takeSnapshot(picPath: String, fileName: String, activity: Activity) {
        cameraP2P?.snapshot(picPath, fileName, activity, object : OperationDelegateCallBack {
            override fun onSuccess(sessionId: Int, requestId: Int, data: String) {
                Log.d("Deurbel", "Snapshot opgeslagen: $data")
            }
            override fun onFailure(sessionId: Int, requestId: Int, errCode: Int) { }
        })
    }

    fun disconnect() {
        cameraP2P?.stopPreview(null)
        cameraP2P?.disconnect()
        cameraP2P?.destroyP2P()
    }
}
```

### 4.4 Apparaat aansturen (DP's publiceren)

```kotlin
fun stuurCommando(devId: String, dpId: String, waarde: Any) {
    val device = ThingHomeSdk.newDeviceInstance(devId)
    val json = JSONObject().apply { put(dpId, waarde) }   // bv. {"104": true} voor watermerk aan
    device.publishDps(json.toString(), object : IResultCallback {
        override fun onSuccess() { Log.d("Deurbel", "Commando verstuurd") }
        override fun onError(code: String?, error: String?) { Log.e("Deurbel", "Fout: $code $error") }
    })
}
```

Handige, veelvoorkomende DP-id's voor camera/deurbel-devices (uit `DPConstants.kt` in de sample):
`PTZ_UP/DOWN/LEFT/RIGHT`, `PTZ_STOP`, `WATERMARK`, `SD_CARD_RECORD_SWITCH`, `SD_STATUS`. Voor een
video-lock-variant met deurbel zijn de DP-**codes** (i.p.v. numerieke id's) o.a. `closed_opened`,
`reverse_lock`, `child_lock`, `battery_state`.

## 5. Mogelijkheden voor een eigen app

Drie realistische opties, van klein naar groot:

### Optie A — Minimale "companion"-app (aanbevolen startpunt)
Eén scherm dat inlogt, de deurbel-devices uit de Home ophaalt, en de vier bovenstaande features
combineert: statusbadge, pushmelding bij bellen, snapshotknop, live-view-knop. Herbruikt zoveel
mogelijk de bestaande sample-modules (`app`, `home`, `ipc`) als startpunt i.p.v. alles opnieuw te
bouwen — de sample is al een werkende basis (login/registratie, Home-beheer, device-pairing zitten
er al in).

- Voordeel: snel resultaat, weinig eigen SDK-integratiewerk.
- Aandachtspunt: je hebt nog steeds een eigen Tuya IoT Platform-app-registratie nodig (App Key/
  Secret + SHA256), ongeacht hoe klein de app is — dat is een verplichte stap, geen keuze.

### Optie B — Volledige eigen Smart-Life-achtige app
Alle sample-modules combineren (pairing, home-management, generic device panel, IPC, lock) tot een
eigen merk/app. Zinvol als je meerdere Tuya-apparaten (niet alleen de deurbel) wil beheren.

- Nadeel: aanzienlijk meer onderhoud; je erft ook de complexiteit van device-pairing (EZ/AP/BLE/
  Zigbee-modes) die voor een pure deurbel-app niet nodig is.

### Optie C — Geen native app, maar automatisering/notificaties
Als het doel vooral "melding krijgen als er wordt aangebeld" is (i.p.v. een volwaardige app), is
een alternatief om de deurbel via **Tuya's IoT Cloud API (REST/Pulsar message queue)** te
koppelen aan bv. Home Assistant, een eigen backend, of push-notificaties — zonder mobiele app.
Dat valt buiten de scope van deze Smart-Life-SDK-samples (die zijn juist voor losse mobiele apps),
maar is vaak minder werk als het doel puur notificaties/automatisering is, geen live video-UI.

**Aanbeveling:** start met **Optie A**, gebouwd bovenop de bestaande `homesdk_sample`-modules
(`app` + `home` + `ipc`) in de `tuya-home-android-sdk-sample-kotlin`-submodule, met de
voorbeeldcode uit sectie 4 als kern van het deurbel-scherm.

## 6. Open vragen / vervolgstappen

- Weet je al of jouw specifieke deurbel een **IPC/camera-categorie** of een **video-lock-categorie**
  is? Dat bepaalt of je de IPC/P2P-API's (sectie 4.3) of de gewone lock-DP-listener moet gebruiken.
- Heb je al een Tuya IoT Platform-account met App Key/Secret voor een eigen app, of moet dat nog
  aangevraagd worden?
- Wil je dat ik een werkend, los Kotlin-voorbeeldproject (Optie A) opzet in deze repo, of blijft het
  bij deze documentatie als naslagwerk?

## Bronnen

- `tuya-home-android-sdk-sample-kotlin` → `homesdk_sample/device_management`
- `tuya-home-android-sdk-sample-kotlin` → `homesdk_sample/ipc`
- `tuya-home-android-sdk-sample-kotlin` → `homesdk_sample/lock`
- Tuya Help Center: <https://support.tuya.com/en/help>
