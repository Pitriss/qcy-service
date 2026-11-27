# QCY MeloBuds A30 foreground služba (0.1.0-alpha)

Samostatný Android projekt bez UI a bez proprietárních knihoven QCY. Podporuje QCY MeloBuds A30 s vendor ID `0x8076` (přímo zachyceno v dodaném HCI) a `0x807D` (stejná rodina). Přes Bluetooth LE GATT `A002` komunikuje protokolem JieLi RCSP (`FE DC BA`); na rozdíl od aplikace výrobce má externí Intent API. Android 12+ vyžaduje **foreground service** s trvalou systémovou notifikací.

> **Stav:** protokolové jednotkové testy prošly na JVM, ale APK **nebylo v prostředí autora sestaveno** (chybí Android SDK a Gradle). Skutečná komunikace tohoto nového klienta s hardwarem A30 dosud nebyla ověřena. První instalaci proveď na telefonu s možností ADB diagnostiky.

## Potvrzené HCI poznatky

* Bluetooth reklama obsahuje manufacturer `0x521C` a vendor `0x8076`. Adresa spárovaného zařízení je zakódována v reklamě.
* Záznam obsahuje zápisy RCSP (`FE DC BA`) přes ATT `Write Command` do handle `0x0006` a příchozí `Notification` z handle `0x0008`. GATT UUID A002/0001/0002 jsou převzaty z nezávislé dokumentace protokolu PairFree, nevyčteny z úplného GATT discovery v zkráceném souhrnném HCI.
* Zdrojový souhrnný HCI log omezuje většinu ACL paketů na prvních 15 bajtů. Neobsahuje tedy kompletní přepínací příkazy a odpovědi ANC. Implementace formátu a hodnot je zatím založená na zdokumentovaném QCY/JieLi RCSP.

## Sestavení na Debianu

Požadavky: JDK 17+, Android SDK Platform 34, Android Build Tools, Gradle kompatibilní s Android Gradle Pluginem 8.5.2 (například Gradle 8.7); SDK dostupné prostřednictvím `ANDROID_HOME`, `ANDROID_SDK_ROOT` nebo `local.properties`. Projekt lze otevřít v Android Studiu.

```bash
./test-protocol.sh
./build-qcy-srv.sh
```

Výstup: `./qcy-srv-debug.apk`.

## Instalace a první spuštění

Nejdříve v QCY Audio zastav všechny aktivní pokusy o BLE připojení: dvě aplikace soutěžící o nastavení sluchátek by komplikovaly test. Původní aplikaci nijak neodinstalovávej.

```bash
adb shell am force-stop com.qcy.audio.google
adb shell am force-stop com.qcymall.googleearphonesetup
./adb-test.sh install
./adb-test.sh start
./adb-test.sh log
```

První spuštění je přímo přes ADB bez Activity. Je-li notifikační nebo Bluetooth oprávnění odepřeno, služba se nemusí rozběhnout. Aplikace nemá launcher UI, zastavíš ji pomocí `./adb-test.sh stop`. Po rebootu se o start pokusí systémový `BOOT_COMPLETED` receiver, OEM omezení to mohou blokovat.

## Příkazy přes ADB

```bash
./adb-test.sh status
./adb-test.sh refresh
./adb-test.sh anc noisy 2
./adb-test.sh anc adaptive 0
./adb-test.sh transparency 4
./adb-test.sh off
./adb-test.sh switch multipoint true
./adb-test.sh switch ldac false
./adb-test.sh log
```

Přímo lze vyslat broadcast například:

```bash
adb shell am broadcast -n cz.pitriss.qcysrv/.CommandReceiver -a cz.pitriss.qcysrv.SET_ANC --es mode anc --es scene noisy --ei strength 2
```

API používané jinými Android aplikacemi:

| Action | Extras | Efekt |
|---|---|---|
| `cz.pitriss.qcysrv.START` | žádné | pokusí se spustit službu, může být omezen systémem |
| `cz.pitriss.qcysrv.STOP` | žádné | zastavení služby |
| `cz.pitriss.qcysrv.GET_STATUS` | žádné | okamžitý cached JSON, u ordered broadcast též `resultData`; bez kontaktu s hardwarem |
| `cz.pitriss.qcysrv.REFRESH` | žádné | vyžádá aktuální ANC, baterie a přepínače |
| `cz.pitriss.qcysrv.SET_ANC` | `mode`: `anc`,`transparency`,`off`; `scene`: `noisy`,`commuting`,`indoor`,`anti_wind`,`adaptive`; `strength`: celé číslo | nastaví a následně ověří ANC; noisy/indoor/commuting: 0..2; transparency: 0..6 |
| `cz.pitriss.qcysrv.SET_SWITCH` | `name`: `ldac`,`multipoint`,`wind_detection`,`dynamic_eq`,`sleep_mode`; `enabled` boolean | nastaví a následně dotáže přepínač |
| `cz.pitriss.qcysrv.STATUS_CHANGED` | `json` String; `connected` boolean, `anc_mode` String, tři `battery_*` int | broadcast vydaný službou po změně |
| `cz.pitriss.qcysrv.ERROR` | `message` String | chybový broadcast |

Všechny externí příkazy posílej jako **explicitní broadcast** na komponentu `.CommandReceiver`. Listener stavů registruj dynamicky, ne pouze přes AndroidManifest. Změnové broadcasty mají implicitní action `STATUS_CHANGED`.

## Stav a limity

Stav je JSON v broadcastu a v `adb logcat -s QcySrv`, včetně `connected`, `connection_phase`, `vendor_id`, `anc_mode`, `anc_scene`, `anc_strength`, `battery_left/right/case`, `battery_*_charging`, `ldac`, `multipoint`, `wind_detection`, `dynamic_eq`, `sleep_mode` a `last_update_ms`. Neznámá procenta baterie vrací `-1`; neznámé přepínače mají `null`.

* Jde o **experimentální prototyp**, skutečné potvrzení z A30 je nutné. Stav se mění **až po přijetí skutečného reportu** sluchátek; úspěch Android broadcastu sám neznamená, že hardware povel provedl.
* V první verzi není EQ, firmware update, reset, přejmenování ani syrové neomezené RCSP zápisy. Záměrně se nevysílají rizikové opcodes.
* Testovaná rodina je `0x8076`/`0x807D` JieLi. Odlišná A30 `0x4D5D` používá jiný protokol a není tímto klientem podporovaná.
* Na Androidu 12+ mohou pravidla šetření baterie nebo zákazy startu foreground služby z pozadí ovlivnit autostart. Doporučen je první start přes `adb shell am start-foreground-service`.
* **Bezpečnost:** prototyp má otevřený exportovaný receiver pro ovládací intenty a vlastní veřejný broadcast se stavem; jiná aplikace v telefonu je může použít. Pro nasazení mimo testovací zařízení je nutné doplnit autorizaci volajících a filtrovat stavové odpovědi. Nejde o bezpečnou produkční aplikaci.

## Dokumentace protokolu

Protokol a význam položek vychází z veřejné reverzní analýzy `Omega-Destroyer/PairFree` (`docs/qcy/PROTOCOL.md`, `data/qcy/commands.json`), která **neuvádí úspěšné hardware testy všech QCY modelů**. Implementace této služby je vlastní, bez přebírání proprietárních tříd QCY.
