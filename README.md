# Train Radar

Aplicație Android (Kotlin, Jetpack Compose) care urmărește trenul în care ești:
- poziția pe hartă;
- stația următoare;
- viteza și întârzierea;
- ora oficială și cea estimată de sosire;
- vremea la tine și la destinație.

Merge și fără semnal: orarul, harta traseului și locurile de pe traseu rămân pe telefon.

Proiect personal, necomercial, publicat sub licența MIT (vezi `LICENSE`).
Excepție: `app/src/main/assets/stations.json` conține coordonate din OpenStreetMap,
© OpenStreetMap contributors, sub licența [ODbL 1.0](https://www.openstreetmap.org/copyright).

## Funcții
- **Urmărire**: tren după număr (mersul oficial CFR și ceilalți operatori din România) sau tren internațional
  ales din plecările unei gări (Transitous).
- **Întârzierea**: calculată pe telefon din GPS și orar (`engine/TripEngine.kt`), plus întârzierea anunțată
  oficial în timp real, când o are Transitous.
- **În fundal**: notificare live Android 16 (chip în bara de stare, ecran blocat, Now Bar pe One UI 8+),
  alarmă de coborâre, alerte de întârziere, widget.
- **Legătura**: verifici dacă prinzi trenul în care schimbi.
- **Istoric**: călătoriile tale și întârzierea medie pe fiecare tren.
- **Ce se vede pe geam**: cetăți, castele, mănăstiri, vârfuri și lacuri de lângă linie, pe stânga sau pe dreapta.
- **Trimite**: ora sosirii, ca mesaj pentru cine te așteaptă.
- **Anunță un contact**: alegi un contact din agendă; la plecarea din penultima stație aplicația îi trimite
  timpul rămas și ora sosirii. Prin SMS trimite singură; prin WhatsApp pregătește mesajul și tu apeși Trimite
  (WhatsApp nu permite aplicațiilor să trimită singure).
- **Călătorie cu mașina**: cauți adresa destinației, vezi ruta și ora sosirii, iar contactul primește mesajul
  cu câte minute înainte de sosire alegi tu în setări.
- **Limbă și aspect**: română sau engleză (implicit ca telefonul), temă luminoasă sau întunecată, inclusiv harta.

## Surse de date
- **Mersul oficial al trenurilor**: [data.gov.ro](https://data.gov.ro) (XML, toți operatorii din România),
  descărcat pe telefon.
- **Trenuri internaționale și timp real**: [Transitous](https://transitous.org), API-ul public MOTIS.
  Datele vin din [sursele Transitous](https://transitous.org/sources/).
- **Coordonatele gărilor**: `app/src/main/assets/stations.json`, generat cu `tools/build_stations.py`
  din OpenStreetMap (`uic_ref` = "53" + codul CFR al stației). © OpenStreetMap contributors, ODbL.
- **Locuri de pe traseu**: OpenStreetMap, prin Overpass API.
- **Hărți**: OpenFreeMap (stilurile liberty și dark) și OpenRailwayMap; traseul se salvează offline.
- **Vreme**: [Open-Meteo](https://open-meteo.com).
- **Mașină**: adrese din OpenStreetMap prin [Photon](https://photon.komoot.io), rute prin serverul demo
  [OSRM](https://project-osrm.org) (fără trafic în timp real; ora se corectează pe drum după poziția GPS).

Întârzierile Infofer nu sunt folosite: site-ul e protejat anti-robot.

## Contact pentru Transitous
Regulile Transitous cer ca fiecare aplicație să trimită un contact în User-Agent. Contactul e în
`gradle.properties`:

```properties
transitous.contact=https://github.com/unpetru/train-radar
```

Dacă faci un fork, pune acolo adresa proiectului tău. Cu valoarea goală, trenurile internaționale și
întârzierea oficială sunt dezactivate, iar aplicația nu trimite nicio cerere către Transitous.

Orele se afișează în fusul orar al telefonului (în străinătate se potrivesc cu tabelele din gară);
calculele interne folosesc ora României.

## Build
Ai nevoie de Android Studio (JDK-ul inclus în el) și de Android SDK 37.

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Se creează câte un APK pentru fiecare tip de procesor: `arm64-v8a` (telefoane) și `x86_64` (emulator).
Pe Windows, directorul de build e mutat în `%LOCALAPPDATA%\TrainRadarBuild` (vezi `build.gradle.kts`),
ca proiectul să poată sta și pe un disc de rețea.

## Actualizarea coordonatelor gărilor
```powershell
python -I tools\build_stations.py <folder_cu_xml_data.gov.ro> <ro_stations_overpass.json> app\src\main\assets\stations.json
```
