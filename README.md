# SplitSwipe

> iPhone-style split swipe for the Samsung One UI home screen: swipe down from the **top 70%** opens notifications, from the **bottom 30%** opens Finder. No root. Runs through Shizuku / ADB.

Gest „jak w iPhonie” na ekranie głównym Samsunga:

| Gdzie zaczynasz swipe w dół | Co się otwiera |
|---|---|
| górne **70%** ekranu | panel powiadomień |
| dolne **30%** ekranu | Finder (natywnie, przez Good Lock → Home Up) |

Granicę (domyślnie 70/30) zmieniasz suwakiem w aplikacji. Całość działa **bez roota**.

---

## Spis treści
1. [Jak to działa (i dlaczego tak)](#jak-to-działa-i-dlaczego-tak)
2. [Wymagania](#wymagania)
3. [Instalacja krok po kroku](#instalacja-krok-po-kroku)
4. [Codzienne używanie](#codzienne-używanie)
5. [Co zostało sprawdzone](#co-zostało-sprawdzone)
6. [Ograniczenia i znane problemy](#ograniczenia-i-znane-problemy)
7. [Struktura repo](#struktura-repo)

---

## Jak to działa (i dlaczego tak)

### Problem
One UI pozwala ustawić swipe w dół na ekranie głównym albo na **panel powiadomień**, albo na **Finder**, ale nie na jedno i drugie zależnie od miejsca. Launcher nie ma takiej opcji, a zwykła aplikacja nie może przechwytywać dotyku na ekranie głównym.

### Rozwiązanie
W launcherze zostaje ustawiony **Finder** (Home Up → Finder access). Skrypt `splitswipe.sh`, uruchomiony z uprawnieniami ADB (`shell`), robi resztę:

1. **Czyta surowy dotyk** z ekranu (`getevent` na `/dev/input/event8`). Tylko czyta, niczego nie blokuje.
2. **Gdy palec startuje w górnej części ekranu i zjedzie ~14 px w dół** (szybko, bardziej w dół niż w bok), skrypt uznaje, że chodzi o powiadomienia.
3. **Anuluje gest dla launchera.** Przez wirtualne urządzenie dotykowe (`uinput`) przykłada w tym samym miejscu „dłoń” (`MT_TOOL_PALM`). System traktuje to jak nowe urządzenie i wysyła launcherowi `ACTION_CANCEL`, **zanim** ten zacznie animację Findera.
4. **Otwiera panel**: `cmd statusbar expand-notifications`.
5. Swipe z dolnej części nie jest ruszany, więc launcher otwiera Finder jak zwykle.

### Skąd skrypt wie, że jesteś na ekranie głównym
Bez tego panel otwierałby się w każdej aplikacji. Skrypt śledzi więc dwie rzeczy:
- **fokus okna** (logcat `input_focus`): launcher, panel powiadomień czy coś innego;
- **stan widoku launchera** (`dumpsys activity com.sec.android.app.launcher`): czy widoczny jest ekran główny, a nie szuflada aplikacji czy Finder.

Stan jest odświeżany seriami po każdym podniesieniu palca i zmianie fokusu, a nie ciągle w pętli. Dzięki temu w spoczynku skrypt praktycznie nie zużywa CPU. Ekran główny liczy się już w trakcie animacji powrotu (np. zamykanie Findera), więc szybki swipe tuż po zamknięciu czegoś też działa.

### Po co aplikacja i Shizuku
Skrypt musi działać jako użytkownik `shell`, bo tylko on ma dostęp do `getevent`, `uinput`, `dumpsys` i `cmd statusbar`. Bez roota da się to uzyskać tylko przez ADB. [Shizuku](https://shizuku.rikka.app/) uruchamia na telefonie serwer z uprawnieniami ADB, a aplikacja SplitSwipe przez niego:
- kopiuje skrypt (z assetów APK) do `/data/local/tmp/splitswipe.sh` i ustawia w nim granicę z suwaka;
- uruchamia go jako odłączony proces (`setsid`), więc żyje dalej po zamknięciu aplikacji;
- zatrzymuje go (`splitswipe.sh stop`);
- pokazuje stan na **kafelku w szybkich ustawieniach**;
- sama wznawia skrypt, gdy Shizuku znów jest dostępne (po restarcie telefonu, po restarcie Shizuku), jeśli włączone jest „Uruchamiaj automatycznie”. Pilnuje tego m.in. okresowy JobService (watchdog).

### Dlaczego nie da się „na zawsze”
Procesy uruchomione przez ADB (także Shizuku i ten skrypt) siedzą w grupie procesów usługi `adbd`. Gdy `adbd` się zatrzymuje (wyłączenie debugowania, restart telefonu), system zabija je wszystkie. Bez roota nie da się ich z tej grupy wyjąć. Dlatego po restarcie telefonu trzeba ponownie uruchomić Shizuku (patrz niżej).

---

## Wymagania
- Samsung z One UI. Testowane na **Galaxy S26 Ultra (SM-S948B), Android 17, One UI 9.5**. Inne modele: patrz [Ograniczenia](#ograniczenia-i-znane-problemy).
- **Good Lock → Home Up** z włączonym **Finder access** (swipe w dół na ekranie głównym = Finder).
- [Shizuku](https://shizuku.rikka.app/) (testowane 13.6.0).
- Włączone **Opcje programisty** i **Debugowanie USB**.
- Do zbudowania: JDK 17+ i Android SDK (np. z Android Studio).

---

## Instalacja krok po kroku

### 1. Zbuduj i zainstaluj aplikację
```bash
git clone https://github.com/al3ksh/splitswipe.git
cd splitswipe
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
(Albo otwórz projekt w Android Studio i kliknij Run.)

### 2. Ustaw launcher
Good Lock → Home Up → **Finder access**: włączone. Swipe w dół z ekranu głównego ma teraz otwierać Finder. Panel powiadomień dołoży SplitSwipe.

### 3. Uruchom Shizuku
Jedna z dwóch dróg:
- **Z komputera (najprościej za pierwszym razem):** podłącz telefon kablem i uruchom komendę pokazaną w aplikacji Shizuku (sekcja „Start via adb”).
- **Bez komputera:** Shizuku → *Start via Wireless debugging* → **Pairing**. Potem Opcje programisty → Debugowanie bezprzewodowe → *Paruj urządzenie za pomocą kodu* i wpisz kod w powiadomieniu Shizuku. Na koniec w Shizuku kliknij **Start**. Parowanie robisz tylko raz.

### 4. Skonfiguruj SplitSwipe
1. Otwórz aplikację SplitSwipe i nadaj uprawnienie Shizuku (okno z pytaniem).
2. Kliknij **Start**: status zmieni się na „działa”.
3. Włącz **Uruchamiaj automatycznie**.
4. Opcjonalnie: ustaw suwakiem granicę (domyślnie 70/30).
5. Dodaj kafelek **SplitSwipe** do szybkich ustawień (edycja kafelków).

---

## Codzienne używanie

| Sytuacja | Co robisz |
|---|---|
| Normalne używanie | Nic. Działa w tle. |
| Odpięcie kabla od komputera | Nic, działa dalej (sprawdzone). |
| Chcesz włączyć / wyłączyć gest | Kafelek SplitSwipe |
| Restart telefonu | Włącz *Debugowanie bezprzewodowe* → w Shizuku **Start** → (możesz je znowu wyłączyć). SplitSwipe sam wznowi skrypt. |
| Gest przestał działać | Otwórz Shizuku. Jeśli nie działa, kliknij **Start**. Potem otwórz SplitSwipe albo kliknij kafelek. |

**Debugowanie bezprzewodowe** potrzebne jest tylko do *uruchomienia* Shizuku. Gdy Shizuku i skrypt już działają, można je wyłączyć i wszystko chodzi dalej (sprawdzone). Trzymane włączone sprawia, że telefon raz w każdej nowej sieci Wi-Fi pyta o zgodę. Za to wtedy opcja Shizuku *Start on boot* może uruchomić Shizuku sama po restarcie.

**Nie wyłączaj** Opcji programisty ani Debugowania USB, bo wszystko się zatrzyma.

---

## Co zostało sprawdzone

Testy robione na S26 Ultra (One UI 9.5) przez wstrzykiwanie dotyku z komputera (wirtualny ekran przez `uinput`) oraz ręcznie palcem.

**Gest**
- ✅ Swipe z górnej części → tylko panel powiadomień, bez mignięcia Findera (wiele rund, także zaraz po zamknięciu Findera i panelu).
- ✅ Swipe z dolnej części → tylko Finder, panel się nie otwiera.
- ✅ Granica 70/30: starty na 1300 / 1580 / 1620 px → panel, na 1660 / 1750 / 1840 px → Finder (6/6).
- ✅ Swipe po skosie kciukiem (w lewo i w prawo w dół) → panel (4/4).
- ✅ Ruch najpierw w bok, potem w dół (przewijanie stron ekranu głównego) → zostaje dla launchera, bez panelu (2/2).
- ✅ Swipe w aplikacjach, w szufladzie aplikacji i na ekranie blokady → skrypt nie ingeruje.
- ✅ Swipe zaraz po zamknięciu Findera albo szuflady (<50 ms) → poprawnie rozpoznany.

**Aplikacja**
- ✅ Start i Stop z aplikacji oraz z kafelka; kafelek pokazuje właściwy stan.
- ✅ Wznowienie skryptu po restarcie Shizuku (po poprawce: wcześniej aplikacja nie zauważała ponownego startu Shizuku).
- ✅ Działa po odpięciu kabla od komputera.
- ✅ Działa po wyłączeniu debugowania bezprzewodowego.
- ⚠️ Autostart po pełnym restarcie telefonu: logika jest, ale zależy od tego, czy Shizuku wystartuje samo (*Start on boot* + Wi-Fi + włączone debugowanie bezprzewodowe). Nie było testowane end-to-end.

**Zużycie zasobów** (zmierzone, w spoczynku)
- CPU: ok. 1 tick (10 ms) na 30 s, czyli praktycznie zero. Pomiary stanu launchera idą tylko po dotyku.
- RAM: skrypt + `getevent` ok. 10 MB; proces `uinput` ok. 40 MB; `shizuku_server` ok. 45 MB. Aplikacja nie trzyma usługi w tle ani wakelocków.

---

## Ograniczenia i znane problemy
- **Urządzenie dotykowe jest wpisane na sztywno**: `/dev/input/event8`, zakres 0..4095. Na innym modelu sprawdź właściwe urządzenie (`adb shell getevent -lp`) i popraw `DEV`, `XMAX` i `YMAX` w `app/src/main/assets/splitswipe.sh`.
- Rozpoznawanie stanu launchera opiera się na wyjściu `dumpsys` launchera Samsunga (`com.sec.android.app.launcher`). Aktualizacja One UI może to zmienić.
- **Opóźnienie klawiatury w Finderze** pochodzi z samego One UI, a nie ze SplitSwipe (sprawdzone z wyłączonym skryptem). Pomaga zmniejszenie skali animacji do 0.5x w Opcjach programisty.
- Bez roota skrypt nie przeżyje restartu telefonu ani wyłączenia debugowania. Patrz [Dlaczego nie da się „na zawsze”](#dlaczego-nie-da-się-na-zawsze).
- Skrypt zapisuje log w `/data/local/tmp/splitswipe.log`.

### Ręczne użycie skryptu (bez aplikacji)
```bash
adb push app/src/main/assets/splitswipe.sh /data/local/tmp/
adb shell 'setsid sh /data/local/tmp/splitswipe.sh >/dev/null 2>/data/local/tmp/splitswipe.err </dev/null &'
adb shell sh /data/local/tmp/splitswipe.sh stop
```

---

## Struktura repo
```
app/src/main/assets/splitswipe.sh   skrypt gestu (logika, komentarze po polsku)
app/src/main/java/com/splitswipe/app/
  MainActivity.kt                   ekran: status, Start/Stop, autostart, suwak granicy
  SplitSwipeManager.kt              stan, Shizuku, autostart, watchdog
  SplitSwipeUserService.kt          kod uruchamiany przez Shizuku jako shell (install/start/stop)
  SplitSwipeTileService.kt          kafelek w szybkich ustawieniach
  SplitSwipeWatchdogJobService.kt   okresowe sprawdzanie / wznawianie
  BootReceiver.kt                   start po uruchomieniu telefonu
```

## Licencja
MIT
