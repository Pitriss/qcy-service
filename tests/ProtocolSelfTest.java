import cz.pitriss.qcysrv.QcyProtocol;
import java.util.Arrays;
import java.util.List;

public class ProtocolSelfTest {
    static void check(boolean yes, String msg) {if (!yes)throw new AssertionError(msg);}
    static void eq(String expected, byte[] actual) {check(expected.equals(QcyProtocol.hex(actual)),"expected "+expected+" actual "+QcyProtocol.hex(actual));}
    private static byte[] hex(String s) {
        byte[] b = new byte[s.length()/2];
        for(int i=0;i<b.length;i++) b[i] = (byte)Integer.parseInt(s.substring(2*i, 2*i+2),16);
        return b;
    }
    public static void main(String[] args) {
        check(QcyProtocol.vendor(new byte[]{(byte)0x80,0x76}) == 0x8076,"vendor id");
        check(QcyProtocol.supported(0x807D),"vendor set");
        check(!QcyProtocol.supported(0x807E),"vendor reject");
        eq("FF050703010102",QcyProtocol.qcyItem(0x07,(byte)1,(byte)1,(byte)2));
        eq("FE DC BA C0 FF 00 06 09 17 03 01 01 02 EF".replace(" ",""),QcyProtocol.packet(0x17,true,9,(byte)1,(byte)1,(byte)2));
        eq("FE DC BA C0 C1 00 05 01 00 00 01 01 EF".replace(" ",""),QcyProtocol.advGet(0x101,1));
        eq("010102",QcyProtocol.anc("anc","noisy",2));
        eq("010500",QcyProtocol.anc("anc","adaptive",0));
        eq("030104",QcyProtocol.anc("transparency",null,4));
        eq("020000",QcyProtocol.anc("off",null,0));
        check(QcyProtocol.items(QcyProtocol.qcyItem(0x17,(byte)1,(byte)1,(byte)2),true).size()==1,"items");
        check(QcyProtocol.attributes(new byte[]{4,0,50,60,70}).get(0).length==3,"battery attrs");
        byte[] response={ (byte)0xfe,(byte)0xdc,(byte)0xba,0,(byte)0xff,0,7,0,9,0x17,3,1,1,2,(byte)0xef};
        QcyProtocol.RcspParser p=new QcyProtocol.RcspParser();
        check(p.feed(Arrays.copyOfRange(response,0,6)).isEmpty(),"partial frame");
        List<QcyProtocol.Frame> f=p.feed(Arrays.copyOfRange(response,6,response.length));
        check(f.size()==1 && f.get(0).opcode==0xff && f.get(0).serial==9 && f.get(0).status==0,"parse rcsp");
        check(QcyProtocol.items(f.get(0).payload,false).get(0).id==0x17,"parse custom item");
        // Synthetic addresses: exercise the layout without publishing a user's MAC.
        byte[] advert = new byte[24];
        advert[0] = (byte)0x80; advert[1] = (byte)0x76;
        advert[5] = 100; advert[6] = 80; advert[7] = 70;
        advert[12] = 0x11; advert[11] = 0x22; advert[13] = 0x33;
        advert[16] = 0x44; advert[15] = 0x55; advert[14] = 0x66;
        check(QcyProtocol.vendor(advert) == 0x8076, "A30 HCI vendor");
        check(QcyProtocol.advertisedAddresses(advert)[0].equals("11:22:33:44:55:66"), "synthetic classic address");
        check(QcyProtocol.battery(advert[5]) == 100, "battery report");
        eq("FEDCBA00FF00020009EF", QcyProtocol.rcspAnswer(0xff,9));
        eq("FEDCBAC0FF000400FE0117EF", QcyProtocol.request(0x17,true,0));
        // JieLi GetTargetInfo, with full mask and Android platform byte.
        eq("FEDCBAC003000607FFFFFFFF00EF", QcyProtocol.deviceInfoRequest(7));
        List<QcyProtocol.Frame> infoRequest = new QcyProtocol.RcspParser().feed(
                QcyProtocol.deviceInfoRequest(7));
        check(infoRequest.size() == 1 && infoRequest.get(0).command
                && infoRequest.get(0).opcode == QcyProtocol.RCSP_TARGET_INFO,
                "GetTargetInfo opcode / response requested");
        // The JieLi SDK uses [TLV length incl. type][type][payload].
        // The fake auth key must NEVER appear in the safe diagnostic summary.
        byte[] deviceInfo = hex("03051234070A807601020304040B736563");
        QcyProtocol.DeviceInfo parsedInfo = QcyProtocol.decodeDeviceInfo(deviceInfo);
        check(parsedInfo != null && parsedInfo.versionCode == 0x1234
                && "V_1.2.3.4".equals(parsedInfo.versionName()), "firmware version TLV");
        check(parsedInfo.vid == 0x8076 && parsedInfo.pid == 0x0102
                && parsedInfo.uid == 0x0304 && parsedInfo.fields == 3, "VID/PID/UID TLV");
        check(parsedInfo.diagnosticSummary().contains("update_status=unknown")
                && !parsedInfo.diagnosticSummary().contains("sec"), "redacted diagnostics");
        check(QcyProtocol.decodeDeviceInfo(hex("070A8076")) == null,
                "truncated target-info TLV rejected");
        check(QcyProtocol.decodeDeviceInfo(hex("0005")) == null,
                "empty target-info TLV rejected");
        byte[] secret = hex("03051234040B736563");
        byte[] secretResponse = hex("FEDCBA0003000B000103051234040B736563EF");
        List<QcyProtocol.Frame> secretFrames = new QcyProtocol.RcspParser().feed(secretResponse);
        check(secretFrames.size() == 1, "safe RX parses target info");
        String safeLog = QcyProtocol.safeRxDiagnostic(secretFrames.get(0));
        check(safeLog.contains("redacted") && !safeLog.contains("736563")
                && !safeLog.contains(QcyProtocol.hex(secret)),
                "auth data cannot appear in target-info log");
        String ordinaryLog = QcyProtocol.safeRxDiagnostic(f.get(0));
        check(ordinaryLog.contains("payload=") && ordinaryLog.contains("1703010102"),
                "ordinary RCSP diagnostics remain available");
        check("unknown".equals(QcyProtocol.decodeDeviceInfo(hex("020501")).versionName()),
                "short firmware field cannot invent a version");
        // Read-only EQ query is the same wire format, targeting item 0x22.
        eq("FEDCBAC0FF000400FE0122EF", QcyProtocol.request(QcyProtocol.ITEM_EQ,true,0));
        // Item 0x44 is queried via 0xFE: read-only, not a settings write.
        eq("FEDCBAC0FF000433FE0144EF",
                QcyProtocol.request(QcyProtocol.ITEM_EQ_CAPACITY,true,0x33));
        QcyProtocol.Frame capacityRequest = new QcyProtocol.RcspParser().feed(
                QcyProtocol.request(QcyProtocol.ITEM_EQ_CAPACITY,true,0x33)).get(0);
        check(capacityRequest.command && capacityRequest.serial == 0x33
                && capacityRequest.opcode == QcyProtocol.RCSP_CUSTOM
                && QcyProtocol.hex(capacityRequest.payload).equals("FE0144"),
                "EQ capacity probe is only a requestData(0x44) read");
        List<QcyProtocol.Item> eqItems = QcyProtocol.items(new byte[]{0x22,3,0x01,0x02,0x03},false);
        check(eqItems.size()==1 && eqItems.get(0).id==0x22 && eqItems.get(0).value.length==3,"eq payload roundtrip");
        check(QcyProtocol.items(QcyProtocol.qcyItem(0x23,(byte)1),true).get(0).value[0]==1,"switch parse");
        // Decompiled QCY Audio: ItemViewSwitch forwards Boolean false (0) unchanged
        // through sendSingleValue -> JLDeviceImpl -> DataBean.getCmdData to RCSP item 0x27.
        eq("00", QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ,false));
        eq("01", QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ,true));
        eq("02", QcyProtocol.switchValue(QcyProtocol.ITEM_WIND,false));
        check(Boolean.TRUE.equals(QcyProtocol.decodeSwitch(1)), "switch on readback");
        check(Boolean.FALSE.equals(QcyProtocol.decodeSwitch(0)), "switch off readback 00");
        check(Boolean.FALSE.equals(QcyProtocol.decodeSwitch(2)), "switch off readback 02");
        check(QcyProtocol.decodeSwitch(3) == null && QcyProtocol.decodeSwitch(255) == null,
                "unsupported switch values must not be silently reported as off");
        eq("FEDCBAC0FF000412270100EF", QcyProtocol.packet(QcyProtocol.ITEM_DYNAMIC_EQ,
                true, 0x12, QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ,false)));
        // AI_OFF must use the same independently verified ANC and v10 dynamic EQ values.
        eq("010102", QcyProtocol.anc("anc", "noisy", 2));
        eq("00", QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ, false));
        eq("FEDCBAC0FF000407FE0117EF", QcyProtocol.request(QcyProtocol.ITEM_ANC, true, 7));
        eq("FEDCBAC0FF000408FE0127EF", QcyProtocol.request(QcyProtocol.ITEM_DYNAMIC_EQ, true, 8));
        eq("FEDCBAC0FF00060A1703010102EF", QcyProtocol.packet(QcyProtocol.ITEM_ANC,
                true, 10, QcyProtocol.anc("anc", "noisy", 2)));
        eq("FEDCBAC0FF00040B270100EF", QcyProtocol.packet(QcyProtocol.ITEM_DYNAMIC_EQ,
                true, 11, QcyProtocol.switchValue(QcyProtocol.ITEM_DYNAMIC_EQ, false)));
        // Captured 2026-11-25 on MeloBuds A30: GET_EQ (0x22), 87-byte value.
        byte[] eqRaw=hex("0124FA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960003F32F9001C800027017C800640002605400004600022800000046000750460000460008");
        check(eqRaw.length == 87, "EQ capture length");
        QcyProtocol.EqState state=QcyProtocol.decodeEq(eqRaw);
        check(state != null, "EQ decode result");
        check(state.presetIndex == 1 && state.masterGainCentiDb == -1500, "EQ preset and master gain");
        check(state.filters.size() == 12, "EQ filter count");
        int[] frequencies={20,160,750,400,2900,8000,10000,12275,6000,21600,40,18000};
        int[] gains={-1100,-1400,-300,-500,1250,250,200,400,200,0,0,0};
        int[] qs={65,80,100,90,80,300,150,200,100,70,70,70};
        int[] types={2,2,2,2,2,2,3,2,2,2,7,8};
        for (int i=0;i<12;i++) {
            QcyProtocol.EqFilter band=state.filters.get(i);
            check(band.frequencyHz==frequencies[i], "EQ frequency band " + i);
            check(band.gainCentiDb==gains[i], "EQ gain band " + i);
            check(band.qHundredths==qs[i], "EQ Q band " + i);
            check(band.type==types[i], "EQ type band " + i);
        }
        // Direct parameter matching: retain target's 7-band format and all type bytes.
        byte[] targetDefault7=hex("0124FA1400B4FB500002A00024FA3C0002EE02D4FE6400025E0138FF640002540BE204500002401F2C012C010210275802960005");
        check(targetDefault7.length == 52 && QcyProtocol.decodeEq(targetDefault7).filters.size() == 7,
                "target Default uses 52 bytes and seven filters");
        check("f83f3d501491a0f79843abd1703a0d803aa75b3152f510b8bd5f4f9d92bedaf7"
                .equals(QcyProtocol.sha256Hex(targetDefault7)),"target Default baseline hash");
        byte[] matched7=QcyProtocol.matchSevenEqParameters(targetDefault7,eqRaw);
        check(matched7.length==52,"matching must keep target length");
        check("7c10cc8350d63930bfed2baa6e429482006c8d0f4478c1071d4a06cf8f5c03ea"
                .equals(QcyProtocol.sha256Hex(matched7)),"exact expected seven-band candidate");
        check("f83f3d501491a0f79843abd1703a0d803aa75b3152f510b8bd5f4f9d92bedaf7"
                .equals(QcyProtocol.sha256Hex(targetDefault7)),"baseline never modified");
        QcyProtocol.EqState matchedState=QcyProtocol.decodeEq(matched7);
        for (int i=0;i<7;i++) {
            QcyProtocol.EqFilter s=state.filters.get(i), t=matchedState.filters.get(i);
            check(t.frequencyHz==s.frequencyHz && t.gainCentiDb==s.gainCentiDb
                    && t.qHundredths==s.qHundredths,"matched band params "+i);
            check(t.type==QcyProtocol.decodeEq(targetDefault7).filters.get(i).type,
                    "matched band must retain type "+i);
        }
        check(matchedState.filters.get(6).type==5 && state.filters.get(6).type==3,
                "band 7 mismatched type deliberately retained");
        // Master preamp: only the two LE16 bytes at offset 1 may change.
        byte[] plusTwoDb = QcyProtocol.eqEditFilter(matched7,0,"master",-1300);
        check(plusTwoDb.length == 52 && QcyProtocol.decodeEq(plusTwoDb).masterGainCentiDb == -1300,
                "52-byte master gain +2 dB");
        check("6618097ce9ec7c23173281c811d4a85990c4367960bdbde83492a02529c0f925"
                .equals(QcyProtocol.sha256Hex(plusTwoDb)),"approved +2 dB candidate hash");
        check(plusTwoDb[0] == matched7[0],"preamp must preserve preset");
        for (int i=3;i<52;i++) check(plusTwoDb[i] == matched7[i],
                "preamp must preserve filter byte " + i);
        check(QcyProtocol.decodeEq(matched7).masterGainCentiDb == -1500,
                "preamp must not modify original snapshot");
        check(Arrays.equals(matched7,QcyProtocol.eqEditFilter(plusTwoDb,0,"master",-1500)),
                "preamp revert must restore exact original snapshot");
        check(Arrays.equals(plusTwoDb,QcyProtocol.encodeEq(QcyProtocol.decodeEq(plusTwoDb))),
                "preamp read/write roundtrip");
        for (int bad : new int[]{-1600,-1250,-1100,0}) {
            try { QcyProtocol.eqEditFilter(matched7,0,"master",bad);
                throw new AssertionError("out-of-range preamp accepted: " + bad);
            } catch (IllegalArgumentException expected) { }
        }
        try { QcyProtocol.eqEditFilter(eqRaw,0,"master",-1300);
            throw new AssertionError("87-byte preamp unexpectedly editable");
        } catch (IllegalArgumentException expected) { }
        try { QcyProtocol.eqEditFilter(matched7,0,"gain",-1300);
            throw new AssertionError("band-zero filter edit accepted");
        } catch (IllegalArgumentException expected) { }
        for (int i=0;i<52;i++) if (i<3 || (i-3)%7==6)
            check(matched7[i]==targetDefault7[i],"match must preserve header/types at "+i);
        check(Arrays.equals(targetDefault7,QcyProtocol.encodeEq(QcyProtocol.decodeEq(targetDefault7))),
                "52-byte roundtrip");
        check(QcyProtocol.items(new QcyProtocol.RcspParser().feed(
                QcyProtocol.eqWritePreview(matchedState,true,0x33)).get(0).payload,false).get(0).value.length==52,
                "match packet remains 52 bytes");
        byte[] targetRock=Arrays.copyOf(targetDefault7,52); targetRock[0]=4;
        try { QcyProtocol.matchSevenEqParameters(targetRock,eqRaw);
            throw new AssertionError("Rock target accepted");
        } catch (IllegalArgumentException expected) { }
        try { QcyProtocol.matchSevenEqParameters(eqRaw,targetDefault7);
            throw new AssertionError("reversed EQ matching accepted");
        } catch (IllegalArgumentException expected) { }
        check(QcyProtocol.decodeEq(new byte[86]) == null, "EQ unsupported payload length");
        check(QcyProtocol.decodeEq(null) == null, "EQ null payload");
        // Real A30 captures 2026-11-30: two named QCY Audio custom EQ profiles.
        // Names (mmm/mm) do NOT occur in item 0x22; only slot IDs 0x81/0x82 do.
        byte[] customMmm = hex("81B4F61400B4FB5000021F00A8FD4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005");
        byte[] customMm = hex("82B4F61400B4FB5000021F000CFE4600FFA00024FA3C00025E0138FF640002EE02D4FE640002540BE204500002401F2C012C010210275802960005");
        check(customMmm.length == 59 && customMm.length == 59,
                "custom EQ captures are 59 bytes");
        QcyProtocol.EqState mmmState = QcyProtocol.decodeEq(customMmm);
        QcyProtocol.EqState mmState = QcyProtocol.decodeEq(customMm);
        check(mmmState != null && mmState != null, "custom EQ read-only decode");
        check(mmmState.presetIndex == 0x81 && mmState.presetIndex == 0x82,
                "custom preset IDs retained");
        check(mmmState.masterGainCentiDb == -2380 && mmState.masterGainCentiDb == -2380,
                "custom EQ master gain retained");
        check(mmmState.filters.size() == 8 && mmState.filters.size() == 8,
                "custom EQ eight filter records");
        check(mmmState.filters.get(1).type == 255 && mmmState.filters.get(7).type == 5,
                "custom EQ opaque filter types preserved");
        check(mmmState.filters.get(1).frequencyHz == 31
                && mmmState.filters.get(1).gainCentiDb == -600
                && mmState.filters.get(1).gainCentiDb == -500,
                "custom 31 Hz filter differs by exactly 1 dB");
        check(Arrays.equals(customMmm,QcyProtocol.encodeEq(mmmState))
                && Arrays.equals(customMm,QcyProtocol.encodeEq(mmState)),
                "59-byte snapshots survive lossless read/encode roundtrip");
        check("3cef4ae5325de0765c16669a4e3cf98699e6dcfa80012ee1ec4ed849b3d36881"
                .equals(QcyProtocol.sha256Hex(customMmm)), "mmm snapshot checksum");
        check("662c1a0c99fb4aa98a2c0bdbcdcf8aad44b262d2259cb56587a9c57def31fd6a"
                .equals(QcyProtocol.sha256Hex(customMm)), "mm snapshot checksum");
        for (int i=0;i<customMmm.length;i++) if (i!=0 && i!=12 && i!=13)
            check(customMmm[i] == customMm[i], "custom EQ non-edited byte " + i);
        try { QcyProtocol.eqEditFilter(customMmm,2,"gain",-500);
            throw new AssertionError("custom EQ became writable");
        } catch (IllegalArgumentException expected) { }
        check(QcyProtocol.decodeEq(new byte[3]) == null, "empty EQ filters rejected");
        check(QcyProtocol.decodeEq(new byte[9]) == null, "short EQ rejected");
        check(QcyProtocol.decodeEq(new byte[11]) == null, "partial EQ record rejected");
        QcyProtocol.EqState twenty = QcyProtocol.decodeEq(new byte[3 + 7 * 20]);
        check(twenty != null && twenty.filters.size() == 20,
                "structurally valid read-only 20-record payload");
        check(QcyProtocol.decodeEq(new byte[3 + 7 * 21]) == null,
                "overlong EQ read payload rejected");
        try { QcyProtocol.encodeEq(twenty);
            throw new AssertionError("read-only 20-filter format became writable");
        } catch (IllegalArgumentException expected) { }
        check(java.util.Arrays.equals(QcyProtocol.encodeEq(state),eqRaw),
                "EQ full 87-byte read/encode roundtrip");
        check("b5cab2088069e71980d75221b201cd9e3b9cf5d8aab8e7ce6ca6bb8a59938ed1"
                .equals(QcyProtocol.sha256Hex(eqRaw)),"EQ approved snapshot SHA256");
        check(Arrays.equals(eqRaw,QcyProtocol.fromHex(QcyProtocol.hex(eqRaw))),"EQ backup hex roundtrip");
        byte[] editGain = QcyProtocol.eqEditFilter(eqRaw, 1, "gain", -1000);
        check(QcyProtocol.decodeEq(editGain).filters.get(0).gainCentiDb == -1000,
                "EQ v8 edit gain band 1");
        check(Arrays.equals(editGain, QcyProtocol.eqProbeCandidate(eqRaw)),
                "EQ v8 gain edit matches independently verified v7 probe bytes");
        byte[] editFreq = QcyProtocol.eqEditFilter(eqRaw, 10, "freq", 18000);
        check(QcyProtocol.decodeEq(editFreq).filters.get(9).frequencyHz == 18000,
                "EQ v8 edit frequency band 10");
        byte[] editQ = QcyProtocol.eqEditFilter(eqRaw, 6, "q", 120);
        check(QcyProtocol.decodeEq(editQ).filters.get(5).qHundredths == 120,
                "EQ v8 edit Q band 6");
        check(QcyProtocol.decodeEq(editQ).filters.get(5).type == 2,
                "EQ v8 preserve filter type 2");
        for (int band : new int[]{7,11,12}) {
            try { QcyProtocol.eqEditFilter(eqRaw,band,"gain",100);
                throw new AssertionError("EQ v8 non-verified filter type accepted: "+band);
            } catch (IllegalArgumentException expected) { }
        }
        check(Arrays.equals(QcyProtocol.encodeEq(QcyProtocol.decodeEq(editFreq)), editFreq),
                "EQ v8 roundtrip candidate");
        check(Arrays.equals(QcyProtocol.encodeEq(QcyProtocol.decodeEq(editQ)), editQ),
                "EQ v8 roundtrip Q candidate");
        check(QcyProtocol.hex(eqRaw).equals("0124FA1400B4FB410002A00088FA500002EE02D4FE64000290010CFE5A0002540BE204500002401FFA002C01021027C800960003F32F9001C800027017C800640002605400004600022800000046000750460000460008"),
                "EQ v8 original snapshot unchanged");
        for (byte[] edit : new byte[][]{editGain,editFreq,editQ}) {
            int changed = 0;
            for (int i=0;i<eqRaw.length;i++) if (edit[i]!=eqRaw[i]) changed++;
            check(changed <= 2 && changed > 0, "EQ v8 only two bytes in targeted field");
            byte[] wire = QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(edit),true,0x33);
            check(wire.length == 98 && Arrays.equals(
                    QcyProtocol.items(new QcyProtocol.RcspParser().feed(wire).get(0).payload,false).get(0).value,edit),
                    "EQ v8 candidate occupies correct 98-byte RCSP frame");
        }
        for (String field : new String[]{"type","preset","q_hundredths",""}) {
            try { QcyProtocol.eqEditFilter(eqRaw,1,field,100);
                throw new AssertionError("EQ v8 illegal field accepted: "+field);
            } catch (IllegalArgumentException expected) { }
        }
        for (int band : new int[]{0,13}) {
            try { QcyProtocol.eqEditFilter(eqRaw,band,"gain",0);
                throw new AssertionError("EQ v8 illegal band accepted");
            } catch (IllegalArgumentException expected) { }
        }
        for (String field : new String[]{"freq","gain","q"}) {
            int invalid = "gain".equals(field) ? 1501 : "freq".equals(field) ? 22001 : 1001;
            try { QcyProtocol.eqEditFilter(eqRaw,1,field,invalid);
                throw new AssertionError("EQ v8 illegal value accepted");
            } catch (IllegalArgumentException expected) { }
        }
        try { QcyProtocol.eqEditFilter(new byte[87],1,"gain",0);
            throw new AssertionError("EQ v8 unknown preset accepted");
        } catch (IllegalArgumentException expected) { }
        byte[] probeChanged = QcyProtocol.eqProbeCandidate(eqRaw);
        check(QcyProtocol.decodeEq(probeChanged).filters.get(0).gainCentiDb == -1000,
                "EQ probe +1 dB band 1");
        check(QcyProtocol.decodeEq(eqRaw).filters.get(0).gainCentiDb == -1100,
                "EQ probe must not modify backup");
        int modifiedBytes=0;
        for (int i=0;i<eqRaw.length;i++) if (eqRaw[i] != probeChanged[i]) modifiedBytes++;
        check(modifiedBytes == 2 && Arrays.equals(Arrays.copyOfRange(eqRaw,7,eqRaw.length),
                Arrays.copyOfRange(probeChanged,7,probeChanged.length)),
                "EQ probe must change only first filter gain LE16");
        byte[] probeWire = QcyProtocol.eqWritePreview(QcyProtocol.decodeEq(probeChanged),true,0x31);
        check(QcyProtocol.items(new QcyProtocol.RcspParser().feed(probeWire)
                .get(0).payload,false).get(0).value.length == 87,
                "EQ probe RCSP frame contains exactly 87 EQ bytes");
        try { QcyProtocol.fromHex("ZZ"); throw new AssertionError("bad backup hex accepted"); }
        catch (IllegalArgumentException expected) { }
        byte[] eqWire=QcyProtocol.eqWritePreview(state,true,0x2a);
        check(QcyProtocol.hex(eqWire).startsWith("FEDCBAC0FF005A2A2257"),
                "EQ JieLi wire envelope and 87-byte value length");
        check(eqWire.length==98 && (eqWire[eqWire.length-1]&0xff)==0xef,
                "EQ JieLi wire frame is complete");
        java.util.List<QcyProtocol.Frame> eqFrames=new QcyProtocol.RcspParser().feed(eqWire);
        check(eqFrames.size()==1 && eqFrames.get(0).command && eqFrames.get(0).opcode==0xff,
                "EQ preview is a valid custom RCSP command");
        check(java.util.Arrays.equals(
                QcyProtocol.items(eqFrames.get(0).payload,false).get(0).value,eqRaw),
                "EQ RCSP preview contains original value without changes");
        byte[] eqDirect=QcyProtocol.eqWritePreview(state,false,0x2a);
        check(QcyProtocol.hex(eqDirect).startsWith("FF592257"),
                "EQ QCY non-JieLi framing");
        check(java.util.Arrays.equals(
                QcyProtocol.items(eqDirect,true).get(0).value,eqRaw),
                "EQ QCY preview contains original value without changes");
        try {
            QcyProtocol.encodeEq(-1,0,state.filters);
            throw new AssertionError("EQ negative preset accepted");
        } catch (IllegalArgumentException expected) { }
        try {
            QcyProtocol.encodeEq(1,0,java.util.Collections.<QcyProtocol.EqFilter>emptyList());
            throw new AssertionError("EQ empty filters accepted");
        } catch (IllegalArgumentException expected) { }
        try {
            QcyProtocol.encodeEq(1,0,java.util.Collections.singletonList(
                    new QcyProtocol.EqFilter(20,33000,70,2)));
            throw new AssertionError("EQ out-of-range filter accepted");
        } catch (IllegalArgumentException expected) { }
        System.out.println("QCY PROTOCOL SELFTEST OK (HCI vendor, address, RCSP frames, ANC, battery, EQ encoder preview, safe EQ filter edits, firmware TLV, safe RX log)");
    }
}
