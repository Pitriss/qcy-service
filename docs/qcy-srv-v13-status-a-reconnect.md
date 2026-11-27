# QCY A30: stav a ověření změn po reconnectu (v13)

`bash ./adb-test.sh status` vypisuje čitelné sekce spojení, baterie, ANC, přepínačů, posledního příkazu a EQ/firmwaru.

- `bash ./adb-test.sh status-json`: odsazený JSON z GET_STATUS.
- `bash ./adb-test.sh status-compact`: JSON na jednom řádku pro automatizaci.
- `bash ./adb-test.sh status-raw`: původní odpověď ADB.

Služba přes Android Intent API nadále předává JSON; nově obsahuje také `switch_set_reconnect_checks`.

Přepnutí LDAC může zařízení odpojit a následně znovu připojit. Pokud předchozí zápis přepínače dostal RCSP ACK, ale spojení se přerušilo před zpětným čtením, v13 po návratu připraveného BLE spojení **pouze přečte** příslušný přepínač.

Výsledkem může být `verified_after_reconnect` (shoda), `mismatch_after_reconnect`, `read_timeout_after_reconnect` nebo `read_error_after_reconnect`. Ověření se neopakuje zápisem; po nepříznivém výsledku se automaticky neprovádí další zápis ani další opakované čtení. Při opakovaných přerušeních během čtení je počet pokusů omezen.

Na testované variantě A30 nelze současně používat LDAC a multipoint. V pokusu zapnutí LDAC vedlo k vypnutí multipointu a obnovení A2DP s kodekem LDAC. Služba nepřepíná druhou funkci automaticky.

**Testovací stav:** formátování stavu lze ověřit offline pomocí `python3 ./tests/test-status-format.py`. Hardwarové ověření stavu `verified_after_reconnect` na v13 teprve zbývá.
