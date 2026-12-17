# CineHaptic – upute za pokretanje

Prototip za seminarski rad *Real-time komunikacija u mobilnim aplikacijama (WebSocket, SSE)*.

```
cinehaptic/
├── server/          Node.js + TypeScript poslužitelj i web player (laptop)
└── android/         Kotlin izvorne datoteke za Android Studio projekt
```

Cilj za danas i sutra: **mobitel vibrira na oznaci dok laptop reproducira video**.

---

## 1. Instalacija alata (jednom)

1. **Node.js** – s https://nodejs.org preuzmi verziju označenu **LTS** i instaliraj sa zadanim postavkama.
   Provjera u novom terminalu (PowerShell): `node --version` mora biti 22.18 ili noviji.
2. **Android Studio** – s https://developer.android.com/studio preuzmi najnoviju stabilnu verziju.
   Pri prvom pokretanju odaberi *Standard* instalaciju (preuzima Android SDK, oko 3–5 GB).

## 2. Pokretanje poslužitelja na laptopu

```powershell
cd cinehaptic\server
npm install
npm start
```

Poslužitelj ispiše adrese, npr.:

```
Player na ovom laptopu:   http://localhost:8080/
Adresa za Android aplikaciju (upiši jednu od ovih):
  192.168.1.23:8080   (Wi-Fi)
```

- **Windows vatrozid** pri prvom pokretanju pita smije li Node.js primati veze → dopusti za **privatne mreže**.
  Ako si slučajno odbio: *Windows Security → Firewall & network protection → Allow an app through firewall → Node.js* (označi *Private*).
- Kućna Wi-Fi mreža mora biti postavljena kao **privatna** (Postavke → Mreža → Wi-Fi → svojstva).
- Otvori `http://localhost:8080/` u pregledniku. Video: stavi datoteku kao `server/public/media/demo.mp4` **ili** klikni *Odaberi video s diska*.

**Video za demonstraciju:** koristi film slobodne licence, npr. Blenderov *Big Buck Bunny* ili *Sintel* (CC BY, s https://studio.blender.org/films/), a ne komercijalni film. U radu navedi autora i licencu.

**Provjera bez mobitela:** u drugom terminalu `npm run fake-phone`, pa pokreni video. Vidjet ćeš poruke `state` koje bi primio mobitel.

## 3. Android projekt

### 3.1 Novi projekt
*File → New → New Project → **Empty Activity***

| Polje | Vrijednost |
|---|---|
| Name | `CineHaptic` |
| Package name | `hr.snajder.cinehaptic` |
| Minimum SDK | **API 26** (Android 8.0) |
| Build configuration language | Kotlin DSL |

Ime i paket moraju biti točno ovakvi, jer se na njih oslanjaju datoteke u nastavku (tema `Theme.CineHaptic`).

### 3.2 Kopiranje datoteka
Iz mape `android/app/src/...` kopiraj u isti put projekta (`CineHaptic/app/src/...`):

| Datoteka | Radnja |
|---|---|
| `main/AndroidManifest.xml` | zamijeni postojeću |
| `main/res/xml/network_security_config.xml` | nova (mapu `xml` napravi ako ne postoji) |
| `main/java/hr/snajder/cinehaptic/*.kt` (7 datoteka) | `MainActivity.kt` zamijeni, ostale dodaj |
| `test/java/hr/snajder/cinehaptic/EffectSchedulerTest.kt` | dodaj (jedinični testovi) |

Mapa `ui/theme` iz predloška ostaje, ali je ovaj kod ne koristi – možeš je obrisati ili zadržati.

### 3.3 Biblioteka OkHttp
U `gradle/libs.versions.toml` dodaj:

```toml
[versions]
okhttp = "5.5.0"

[libraries]
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
```

(retke dodaj ispod postojećih `[versions]` i `[libraries]`, ne stvaraj nove odjeljke)

U `app/build.gradle.kts`, u blok `dependencies { ... }`:

```kotlin
implementation(libs.okhttp)
```

Zatim **Sync Now** (žuta traka gore). Ako Android Studio ponudi noviju 5.x verziju, slobodno je prihvati.

### 3.4 Pokretanje na Galaxy A17
1. *Postavke → O telefonu → Informacije o softveru* → 7 puta dodirni **Broj izrade** (Build number).
2. *Postavke → Mogućnosti za razvojne programere* → uključi **USB otklanjanje pogrešaka**.
3. Spoji mobitel USB kabelom, na mobitelu dopusti računalo.
4. U Android Studiju odaberi uređaj gore u traci i klikni ▶ **Run**.

### 3.5 Prvi test
1. Laptop i mobitel na **istoj Wi-Fi mreži**.
2. U aplikaciji upiši adresu koju je ispisao poslužitelj (npr. `192.168.1.23:8080`) → **Spoji**.
3. *Test vibracije* i *Test bljeskalice* moraju raditi.
4. U pregledniku pokreni video. Uz priloženi `profile.json` mobitel vibrira na 0:05, 0:06, 0:10 …, a svjetiljka bljesne na 0:15.

Jedinični testovi: desni klik na `EffectSchedulerTest` → *Run*. Mora proći svih 9 testova.

## 4. Ako nešto ne radi

| Simptom | Uzrok i rješenje |
|---|---|
| "failed to connect" / timeout | vatrozid (vidi gore), krivi IP ili uređaji nisu na istoj mreži |
| "CLEARTEXT communication not permitted" | nije kopiran `network_security_config.xml` ili redak u manifestu |
| Spaja se, ali nema poruka | u pregledniku nije otvoren player ili nije pokrenut video |
| Bljeskalica ne radi | kamera je zauzeta (zatvori aplikaciju za kameru) |
| Na fakultetu nema veze | eduroam često **blokira promet između uređaja**. Uključi **hotspot na mobitelu** i spoji laptop na njega; poslužitelj ispisuje novu adresu |

**Za prezentaciju u ponedjeljak:** snimi kratki video demonstracije kod kuće (mobitel pored laptopa, film s glasnim zvukom) kao rezervu ako mreža na fakultetu zakaže.

## 5. Zapisi za testiranje (poglavlje 3.7)

Svako pokretanje poslužitelja stvara datoteke u `server/logs/`:

| Datoteka | Sadržaj | Test |
|---|---|---|
| `rtt-*.csv` | RTT svake sekunde | T3 kašnjenje mreže |
| `efekti-*.csv` | svaki efekt: oznaka, procijenjena pozicija, odstupanje, status (fired / disabled / skipped) | T4–T7, T9 |
| `poruke-*.csv` | sve poruke stanja s rednim brojem | T2 prijenos poruka |

Otvaraju se u Excelu. Rezultati iz tih datoteka idu u tablicu testova u radu.

## 6. Izrada vlastitog profila

U playeru pauziraj na trenutku efekta i klikni npr. *+ Eksplozija*. U okviru se pojavi redak JSON-a.
Kopiraj retke u polje `events` u `server/profile.json` i spremi. Poslužitelj sam ponovno učita profil i pošalje ga mobitelu.

Polja događaja: `id` (jedinstven), `atMs` (ms od početka), `category`, `effect` (`vibrate` / `flash`), `durationMs`, `intensity` (1–255, samo vibracija).
