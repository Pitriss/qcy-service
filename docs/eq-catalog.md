# Lokální EQ katalog qcy-srv

Katalog vlastní qcy-srv. Údaje zůstávají v souborech app-private, odděleně podle očekávané spárované klasické Bluetooth MAC. Jedna sada může mít až 32 snímků. Každý má verzi schématu, UUID, revizi, uživatelský název, EQ payload, SHA-256 a původ. Index se čte z prvního bajtu payloadu. V katalogu může být více různých snímků se stejným indexem. Soubor se ukládá atomickou náhradou. Souběžné změny se serializují a stará revize odmítne přejmenování či smazání.

QCY Audio, jeho Room DB a internet nejsou součástí žádné katalogové operace. Lokální operace fungují i bez běžící BLE služby. Uložení aktivního EQ vyžaduje již dostupné čtení v běžící službě.

| Katalogová operace | Chování v qcy-srv | Chování ve sluchátkách |
|---|---|---|
| `list` | Zobrazí profily pro zadanou MAC, master každého profilu a číselné typy filtrů. | Žádný příkaz. |
| `save-as` | Vytvoří snímek již přečteného aktivního EQ. Vyžaduje správnou MAC, připravené BLE, ověřený firmware a GET_EQ starý nejvýše 30 sekund. SHA musí souhlasit se statusem i s bajty. | Žádný příkaz. Samostatný existující GET_EQ je čtení. |
| `rename` | Změní název po shodě ID a revize. Vrátí novou revizi. | Žádný příkaz. |
| `delete` | Odstraní místní položku po shodě ID, revize, SHA a původu z posledního výpisu. | Žádný příkaz. |
| `export` / `import` | Přenese jednu položku. Import vyžaduje shodnou MAC. Zachová ID a payload, přidělí novou revizi a označí původ jako `imported`. | Žádný příkaz. |
| `preview` | Ukáže místní profil a podle dostupnosti nedávný aktivní snímek stejné MAC. Vrací `unverified`. | Žádný příkaz. |
| `apply` | Vrací `not_supported`. | Žádný příkaz ani pozdější opakování. |

Aktivní EQ obsahuje index, master a filtry. Obsah firmware slotů, oddělený výběr presetu a katalogové create/rename/delete zůstávají neověřené. Katalog nerozšiřuje stávající hlídané transakce 59→59 a 87→59, které mají jiné předpoklady. Funkční 0x82 lze v katalogu zachytit a prohlížet, přičemž žádná z katalogových akcí nemění jeho data ve sluchátkách.

## ADB klient

```sh
bash ./adb-test.sh eq-catalog status "$MAC"
bash ./adb-test.sh eq-catalog list "$MAC"
bash ./adb-test.sh eq-catalog save-as "$MAC" "Můj večerní EQ" "$SHA"
bash ./adb-test.sh eq-catalog rename "$MAC" "$ID" "$REVISION" "Nový název"
bash ./adb-test.sh eq-catalog delete "$MAC" "$ID" "$REVISION" "$SHA" "$ORIGIN"
bash ./adb-test.sh eq-catalog export "$MAC" "$ID"
bash ./adb-test.sh eq-catalog import "$MAC" "$ARCHIVE"
bash ./adb-test.sh eq-catalog preview "$MAC" "$ID" -1600
bash ./adb-test.sh eq-catalog apply "$MAC" "$ID"
```

Pro `save-as` použij `eq_snapshot_sha256` z čerstvého stavu po `GET_EQ`. Identitu firmwaru doplní existující `GET_DEVICE_INFO`. Katalog u této ověřené varianty vyžaduje VID 0x1C52 a PID 0x8076. `ID`, `REVISION` a `ORIGIN` jsou hodnoty z posledního katalogového výsledku. Skript vypisuje JSON včetně chybových výsledků. Automatizace rozlišuje `status` v JSON.

## MacroDroid

Odešli explicitní broadcast na balíček `cz.pitriss.qcysrv`, třídu `cz.pitriss.qcysrv.CommandReceiver` a akci `cz.pitriss.qcysrv.EQ_CATALOG`. Extras mají typ String. Vždy předej `device_mac` a `operation`:

| Operace | Další extras |
|---|---|
| `list` | Volitelně `target_master_centi_db` |
| `save-as` | `name`, `sha256` |
| `rename` | `id`, `revision`, `name` |
| `delete` | `id`, `revision`, `sha256`, `origin` |
| `export` | `id` |
| `import` | `archive` |
| `preview` | `id`, volitelně `target_master_centi_db` |
| `apply` | `id` |

Výsledek ordered broadcastu je v `resultData`. Dynamický příjemce může poslouchat `cz.pitriss.qcysrv.EQ_CATALOG_RESULT` a číst `json`, `operation`, `device_mac` a `status`. Stávající `GET_STATUS` s volitelným String extra `catalog_mac` přidá `eq_catalog` do odpovědi a odpovídajícího `STATUS_CHANGED`. Výchozí GET_STATUS má původní tvar. Úložiště je soukromé souborově. Externí Intent rozhraní je přístupné místním aplikacím stejně jako dosavadní rozhraní qcy-srv.

## Přenositelnost a preamp

Export vrací `archive` jako jeden token Base64URL bez paddingu. Dekódovaný UTF-8 záznam má jedenáct polí oddělených tabulátory v tomto pořadí:

```text
qcy-eq-catalog:1  MAC  UUID  Base64URL(název UTF-8)  EQ-hex  EQ-SHA256  firmware  VID  PID  MTU  read_ms
```

Skutečným oddělovačem je tabulátor a poslední pole nemá konec řádku. Import ověřuje verzi, typy a kanonický formát, 52/59/87 B layout a SHA-256. Odmítá duplicitní ID, stejný normalizovaný název a druhý záznam s tímtéž payloadem ve stejném katalogu. Zdrojová metadata z importu jsou tvrzení autora archivu. `origin: live_read` označuje snímek zachycený přímo touto instalací.

Master je v setinách dB. Při výslovném zadání cíle pro `list` nebo `preview` katalog spočítá návrh samostatně pro každý profil. Vezme nižší z aktuálního masteru a cíle a zobrazí rozdíl. Například cíl −16 dB navrhne u −15 dB útlum 1 dB, u −23,8 dB žádnou změnu. Tento výpočet je pomůcka k porovnání masteru. Frekvenční odezva, vnímaná hlasitost a clipping závisejí na DSP. Typové hodnoty včetně 0xFF a 0x05 zůstávají číselné. Návrh se nikam nezapisuje.
