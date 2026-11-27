# v15: lidsky citelny ANC intent

Cte pouze stav ulozeny sluzbou. Sluchatka nicim nenastavuje a neodesila
zadny BLE prikaz. Aby byl vysledek aktualni, musi existovat odpoved ANC
polozky 0x17 z aktualniho BLE spojeni (`anc_read_ms`).

## Prikaz (Broadcast)

- Action: `cz.pitriss.qcysrv.GET_ANC_TEXT`
- Package: `cz.pitriss.qcysrv`
- Receiver class: `cz.pitriss.qcysrv.CommandReceiver` (volitelne)
- Extras: zadne

Prikaz vraci text v `resultData` *ordered broadcastu* (`adb shell am broadcast`).
Protoze MacroDroid Send Intent bezne necte `resultData`, sluzba zaroven
odvysila asynchronni odpoved:

- Action: `cz.pitriss.qcysrv.ANC_TEXT_RESULT`
- Extra `text` (String): `Noisy high`, `Transp med (3/6)`, `Off`, `Unknown`, `Unavailable`...
- Extra `connected` (Boolean): zda je BLE ready a sluzba bezi
- Extra `available` (Boolean): zda je text skutecne platny ANC stav

V MacroDroidu nejdriv nastavte trigger **Intent Received** pro
`cz.pitriss.qcysrv.ANC_TEXT_RESULT` a z extra `text` ulozte text do
String promenne. Jinym makrem odeslete `GET_ANC_TEXT`.

Kazde bezne vysilani `STATUS_CHANGED` navic obsahuje extra `anc_text`
(String), `anc_scene` (String) a `anc_strength` (Integer), takze pro
sledovani aktualizaci neni nutne posilat dotaz dokola.

## Konzole na Debianu

```bash
bash ./adb-test.sh anc-text
```

## Mapovani

- ANC `noisy` / `commuting` / `indoor`: 0 = low, 1 = med, 2 = high
- ANC `adaptive`: Adaptive (numeric strength se nepouziva)
- ANC `anti_wind`: Anti-wind (numeric strength se nepouziva)
- Transparency 0..1 = low, 2..4 = med, 5..6 = high.
  Vracime i cislo, napr. `Transp med (4/6)`, aby nebyla ztracena presna uroven.
- ANC vypnuto: Off
- Odpojeno: Unavailable
- Pripojeno, ale ANC jeste nebylo nacteno nebo je hodnota neznama: Unknown

Nazvy `low/med/high` u transparency jsou pouze nase prezentacni skupiny,
nikoli dolozene oznaceni vyrobce. `GET_STATUS`/`status-json` zustavaji
strojove zpracovatelne a zpetne kompatibilni.
