# v18: identifikace dvojice fyzickych sad A30

`qcy-srv` posila jediny broadcast `cz.pitriss.qcysrv.STATUS_CHANGED`
pro kazdou zmenu stavu. Pokud rozpozna spárovanou sadu podle QCY BLE
advertisement a Android bonded BR/EDR zaznamu, prida:

- `device_mac` (String): stabilni **klasicka Bluetooth MAC** sady, napr.
  `AA:BB:CC:DD:EE:FF`, v kanonickem velkem pismu.
- `connected` (Boolean): zda je servisni BLE spojeni aktualne ready.
- `anc_text`, `ldac_text`, `eq_text`, `battery_text` (String) z v17.

Stejny String extra `device_mac` je dostupny v odpovedi
`cz.pitriss.qcysrv.ANC_TEXT_RESULT` a v odpovednim broadcastu
`STATUS_CHANGED` vyvolanem `GET_STATUS`.

`GET_STATUS` JSON pridava `device_mac` (String nebo null).
`bash ./adb-test.sh status` zobrazuje **Sada (MAC)**.

## Dve stejna makra v MacroDroidu

1. Trigger `Intent Received`, action `cz.pitriss.qcysrv.STATUS_CHANGED`.
2. Filtr/podminka na prijaty String extra `device_mac` pro MAC sady A.
3. Priradit do **lokalnich** promennych `anc_text`, `ldac_text`,
   `eq_text`, `battery_text`; podle `connected`/`*_available` pripadne
   zobrazit `Unavailable`/`Unknown`.
4. Duplikovat cele makro a zmenit pouze MAC sady B.

Pokud MacroDroid nenabizi omezeni triggeru na extra, použijte na zacatku
makra `If` na prijate `device_mac`, potom aktualizaci lokalnich promennych.

## Identita pri odpojeni a zmene sady

`device_mac` zustava posledni skutecne identifikovanou spárovanou sadou
behem odpojeni, scanovani i restaru sluzby (z ulozeneho stavu). Kdyz
neni zadna sada dosud rozpoznana, `device_mac` je null a String extra
se neposila. O neplatnem stavu svedci `connected=false`; formatovane
stavove hodnoty budou `Unavailable`.

Pri nalezeni jine spárovane sady jsou vymazana predchozi mereni baterii,
ANC, EQ, switch readback i cekajici transakce. Puvodni kontrola
LDAC po reconnectu se **nesmi** aplikovat na druhou sadu.
Opozděné GATT notifikace z predchoziho spojeni jsou ignorovany.

Sluzba ma stale pouze jedno aktivni BLE GATT spojeni. Dve makra podle
MAC umoznují spravne zarazeni udalosti, **ne simultanni monitoring**
obou sad. Ani na pripojeni, ani pri odpojeni se nic automaticky
nezapisuje do nastaveni sluchatek.
