package cz.pitriss.qcysrv;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Independent wire format implementation for QCY MeloBuds A30. No Android dependencies. */
public final class QcyProtocol {
    public static final int VENDOR_A30_JL_A = 0x8076;
    public static final int VENDOR_A30_JL_B = 0x807D;
    public static final int VENDOR_A30_QCY = 0x4D5D;
    public static final int COMPANY_ID = 0x521C;
    public static final int ITEM_ANC = 0x17;
    public static final int ITEM_EQ = 0x22;
    /** Candidate max-custom-EQ count read (0x44); not confirmed on A30. */
    public static final int ITEM_EQ_CAPACITY = 0x44;
    /** Candidate per-side EQ reads. Their availability on A30 is unconfirmed. */
    public static final int ITEM_EQ_LEFT = 0x46;
    public static final int ITEM_EQ_RIGHT = 0x47;
    public static final int ITEM_BATTERY = 0x2F;
    public static final int ITEM_GAME_MODE = 0x09;
    public static final int ITEM_LDAC = 0x23;
    public static final int ITEM_MULTIPOINT = 0x24;
    public static final int ITEM_WIND = 0x2A;
    public static final int ITEM_DYNAMIC_EQ = 0x27;
    public static final int ITEM_SLEEP = 0x10;
    public static final int ITEM_IN_EAR = 0x06;
    public static final int ITEM_BALANCE = 0x16;
    public static final int RCSP_CUSTOM = 0xFF;
    public static final int RCSP_TARGET_INFO = 0x03;
    public static final int RCSP_ADV_GET = 0xC1;
    public static final int RCSP_ADV_SET = 0xC0;

    private QcyProtocol() {}

    public static boolean supported(int vendor) {
        return vendor == VENDOR_A30_JL_A || vendor == VENDOR_A30_JL_B || vendor == VENDOR_A30_QCY;
    }
    public static boolean isJieli(int vendor) {
        return vendor == VENDOR_A30_JL_A || vendor == VENDOR_A30_JL_B;
    }

    public static int vendor(byte[] manufacturer) {
        if (manufacturer == null || manufacturer.length < 2) return -1;
        return u(manufacturer[0]) << 8 | u(manufacturer[1]);
    }
    public static int u(byte b) { return b & 0xff; }

    /** Classic BT MACs embedded in QCY advertisement (not the BLE RPA). */
    public static String[] advertisedAddresses(byte[] manufacturer) {
        if (manufacturer == null || manufacturer.length < 24) return new String[0];
        return new String[] {
            mac(manufacturer, 12, 11, 13, 16, 15, 14),
            mac(manufacturer, 19, 18, 20, 23, 22, 21)
        };
    }
    private static String mac(byte[] a, int... p) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < p.length; i++) {
            if (i > 0) s.append(':');
            String b = Integer.toHexString(u(a[p[i]])).toUpperCase(java.util.Locale.ROOT);
            if (b.length() == 1) s.append('0');
            s.append(b);
        }
        return s.toString();
    }

    /** An item on QCY's own command characteristic 1001. */
    public static byte[] qcyItem(int type, byte... data) {
        if (type < 0 || type > 255 || data.length > 252) throw new IllegalArgumentException("item too big");
        byte[] out = new byte[4 + data.length];
        out[0] = (byte) 0xff;
        out[1] = (byte) (2 + data.length);
        out[2] = (byte) type;
        out[3] = (byte) data.length;
        System.arraycopy(data, 0, out, 4, data.length);
        return out;
    }
    public static byte[] request(int item, boolean jieli, int serial) {
        return packet(0xFE, jieli, serial, (byte)item);
    }
    public static byte[] packet(int type, boolean jieli, int serial, byte... data) {
        if (!jieli) return qcyItem(type, data);
        // JieLi's custom command payload carries the QCY item without FF / packet length.
        byte[] raw = new byte[data.length + 2];
        raw[0] = (byte)type;
        raw[1] = (byte)data.length;
        System.arraycopy(data, 0, raw, 2, data.length);
        return rcsp(RCSP_CUSTOM, serial, raw);
    }
    /** JieLi RCSP: FE DC BA, flags, opcode, params length (BE), sequence, payload, EF. */
    public static byte[] rcsp(int opcode, int serial, byte[] payload) {
        int len = 1 + payload.length;
        if (len > 255) throw new IllegalArgumentException("RCSP packet too large for un-negotiated MTU");
        byte[] out = new byte[8 + len];
        out[0] = (byte) 0xfe;
        out[1] = (byte) 0xdc;
        out[2] = (byte) 0xba;
        out[3] = (byte) 0xc0; // command and answer requested
        out[4] = (byte) opcode;
        out[5] = (byte) (len >>> 8);
        out[6] = (byte) len;
        out[7] = (byte) serial;
        System.arraycopy(payload, 0, out, 8, payload.length);
        out[out.length - 1] = (byte) 0xef;
        return out;
    }
    public static byte[] rcspAnswer(int opcode, int serial) {
        return new byte[] {(byte)0xfe, (byte)0xdc, (byte)0xba, 0, (byte)opcode, 0, 2, 0, (byte)serial, (byte)0xef};
    }
    /** JieLi GetTargetInfo opcode 0x03: BE32 mask and platform 0, read-only. */
    public static byte[] deviceInfoRequest(int serial) {
        return rcsp(RCSP_TARGET_INFO, serial, new byte[] {
                (byte)0xff, (byte)0xff, (byte)0xff, (byte)0xff, 0x00});
    }
    public static byte[] advGet(int mask, int serial) {
        return rcsp(RCSP_ADV_GET, serial, new byte[]{(byte)(mask>>>24), (byte)(mask>>>16), (byte)(mask>>>8), (byte)mask});
    }
    public static byte[] advSet(int attribute, int value, int serial) {
        return rcsp(RCSP_ADV_SET, serial, new byte[]{2, (byte)attribute, (byte)value});
    }

    /** A30 ANC menu: ANC standard, adaptive/noisy/commuting/indoor/anti_wind, off, transparency. */
    public static byte[] anc(String mode, String scene, int strength) {
        if (mode == null) throw new IllegalArgumentException("missing mode");
        switch (mode.toLowerCase(java.util.Locale.ROOT)) {
            case "off": return new byte[]{2, 0, 0};
            case "transparency":
            case "ambient":
                if (strength < 0 || strength > 6) throw new IllegalArgumentException("transparency strength 0..6");
                return new byte[]{3, 1, (byte)strength};
            case "anc":
            case "cancelling":
                if (scene == null || scene.length() == 0) scene = "noisy";
                int s;
                switch (scene.toLowerCase(java.util.Locale.ROOT)) {
                    case "noisy": s=1; break;
                    case "commuting": s=2; break;
                    case "indoor": s=3; break;
                    case "anti_wind": s=4; strength=0; break;
                    case "adaptive": s=5; strength=0; break;
                    default: throw new IllegalArgumentException("unknown ANC scene: " + scene);
                }
                if (strength < 0 || strength > 2) throw new IllegalArgumentException("ANC strength 0..2");
                return new byte[]{1, (byte)s, (byte)strength};
            default: throw new IllegalArgumentException("unknown ANC mode: " + mode);
        }
    }
    public static String noiseMode(byte[] raw) {
        if (raw == null || raw.length < 3) return "unknown";
        switch (u(raw[0])) {
            case 1: return "anc";
            case 2: return "off";
            case 3: return "transparency";
            default: return "unknown";
        }
    }
    public static int battery(byte value) {
        int n = u(value) & 0x7f;
        return n >= 1 && n <= 100 ? n : -1;
    }
    /** A30 dynamic EQ (0x27) follows QCY Audio's Boolean UI value: 01 on, 00 off.
     * Keep the existing 01/02 encoding for other switches until individually verified. */
    public static byte[] switchValue(int item, boolean on) {
        return new byte[]{(byte)(on ? 1 : (item == ITEM_DYNAMIC_EQ ? 0 : 2))};
    }
    /** QCY switch reports: 1 = enabled, 0 or 2 = disabled; unknown bytes remain unknown. */
    public static Boolean decodeSwitch(int raw) {
        if (raw == 1) return Boolean.TRUE;
        if (raw == 0 || raw == 2) return Boolean.FALSE;
        return null;
    }
    public static String hex(byte[] data) {
        if (data == null) return "";
        final char[] chars = "0123456789ABCDEF".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i=0;i<data.length;i++) {int v=u(data[i]);out[2*i]=chars[v>>>4];out[2*i+1]=chars[v&15];}
        return new String(out);
    }

    /**
     * Read-only A30 EQ format measured via item 0x22:
     * 87 bytes (preset 1, 12 filters) or 52 bytes (preset 4, 7 filters).
     * One preset index, signed centi-dB master gain (LE16), then N x
     * (frequency Hz LE16, signed gain centi-dB LE16, Q x 100 LE16, type u8).
     * Unknown filter type values are preserved rather than guessed.
     */
    public static final class EqFilter {
        public final int frequencyHz, gainCentiDb, qHundredths, type;
        public EqFilter(int frequencyHz, int gainCentiDb, int qHundredths, int type) {
            this.frequencyHz=frequencyHz;
            this.gainCentiDb=gainCentiDb;
            this.qHundredths=qHundredths;
            this.type=type;
        }
    }
    public static final class EqState {
        public final int presetIndex, masterGainCentiDb;
        public final List<EqFilter> filters;
        private EqState(int presetIndex, int masterGainCentiDb, List<EqFilter> filters) {
            this.presetIndex=presetIndex;
            this.masterGainCentiDb=masterGainCentiDb;
            this.filters=java.util.Collections.unmodifiableList(filters);
        }
    }
    private static int le16(byte[] bytes, int pos) {
        return u(bytes[pos]) | (u(bytes[pos+1]) << 8);
    }
    private static int le16Signed(byte[] bytes, int pos) {
        return (short)le16(bytes,pos);
    }
    /**
     * Read-only 0x22 decoder: [preset u8, master s16LE, N * 7-byte filters].
     * Real A30 captures include 7 (52 bytes), 8 (59 bytes) and 12 (87 bytes).
     * Keep a conservative 20-filter read cap; this does NOT expand write support.
     * Preserve every type byte, including vendor-specific 0x05 and 0xFF.
     */
    public static EqState decodeEq(byte[] value) {
        if (value == null || value.length < 10 || (value.length - 3) % 7 != 0
                || (value.length - 3) / 7 > 20) return null;
        List<EqFilter> filters = new ArrayList<>();
        for (int off=3; off<value.length; off+=7) {
            filters.add(new EqFilter(le16(value,off), le16Signed(value,off+2),
                    le16(value,off+4), u(value[off+6])));
        }
        return new EqState(u(value[0]),le16Signed(value,1),filters);
    }

    private static void putLe16(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
    }

    /**
     * Construct, but do not transmit, the measured EQ value layout.
     * This is the inverse of decodeEq(), including otherwise unknown filter
     * types. QCY Audio has a separate 0x20 encoding for special filter types;
     * this method only encodes the regular 0x22 layout.
     */
    public static byte[] encodeEq(int presetIndex, int masterGainCentiDb,
                                  List<EqFilter> filters) {
        if (presetIndex < 0 || presetIndex > 255) {
            throw new IllegalArgumentException("EQ preset index must fit in one byte");
        }
        if (masterGainCentiDb < Short.MIN_VALUE || masterGainCentiDb > Short.MAX_VALUE) {
            throw new IllegalArgumentException("EQ master gain must fit in signed LE16");
        }
        if (filters == null || filters.isEmpty() || filters.size() > 12) {
            throw new IllegalArgumentException("EQ requires 1..12 filters");
        }
        byte[] out = new byte[3 + filters.size() * 7];
        out[0] = (byte) presetIndex;
        putLe16(out, 1, masterGainCentiDb);
        for (int i = 0; i < filters.size(); i++) {
            EqFilter f = filters.get(i);
            if (f == null || f.frequencyHz < 0 || f.frequencyHz > 65535
                    || f.gainCentiDb < Short.MIN_VALUE || f.gainCentiDb > Short.MAX_VALUE
                    || f.qHundredths < 0 || f.qHundredths > 65535
                    || f.type < 0 || f.type > 255) {
                throw new IllegalArgumentException("EQ filter " + i + " out of wire range");
            }
            int at = 3 + i * 7;
            putLe16(out, at, f.frequencyHz);
            putLe16(out, at + 2, f.gainCentiDb);
            putLe16(out, at + 4, f.qHundredths);
            out[at + 6] = (byte) f.type;
        }
        return out;
    }

    /** Lossless round-trip of a read response, preserving its measured filters. */
    public static byte[] encodeEq(EqState eq) {
        if (eq == null) throw new IllegalArgumentException("EQ state missing");
        return encodeEq(eq.presetIndex, eq.masterGainCentiDb, eq.filters);
    }

    /** Strict hex decoder for user-approved EQ snapshots stored as device-specific backup. */
    public static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) throw new IllegalArgumentException("invalid hex length");
        byte[] data = new byte[hex.length()/2];
        for (int i = 0; i < data.length; i++) {
            int high = Character.digit(hex.charAt(i*2),16);
            int low = Character.digit(hex.charAt(i*2+1),16);
            if (high < 0 || low < 0) throw new IllegalArgumentException("invalid hex digit");
            data[i]=(byte)((high<<4)|low);
        }
        return data;
    }

    public static String sha256Hex(byte[] data) {
        if (data == null) throw new IllegalArgumentException("missing EQ data");
        try { return hex(MessageDigest.getInstance("SHA-256").digest(data)).toLowerCase(java.util.Locale.ROOT); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable",ex); }
    }

    /** A deliberately small diagnostic change: +1.00 dB on band 1, keeping all other bytes. */
    public static byte[] eqProbeCandidate(byte[] baseline) {
        EqState eq = decodeEq(baseline);
        if (eq == null || eq.filters.size() != 12 || eq.presetIndex != 1)
            throw new IllegalArgumentException("EQ probe requires the 87-byte preset-1 layout");
        int gain = eq.filters.get(0).gainCentiDb;
        if (gain > Short.MAX_VALUE - 100) throw new IllegalArgumentException("EQ gain overflow");
        byte[] changed = Arrays.copyOf(baseline,baseline.length);
        putLe16(changed, 5, gain+100); // first filter gain, LE16; baseline unchanged
        if (Arrays.equals(changed,baseline)) throw new IllegalStateException("probe had no effect");
        return changed;
    }

    /** Whitelist only measured filter fields. Unknown filter types are never edited. */
    public static void validateEqEdit(int band, String field, int value) {
        // Band 0 is the signed master preamp in centi-dB, not a filter.
        // Keep experimental A30 boost modest: -15..-12 dB in 1 dB steps.
        if (band == 0 && "master".equals(field)) {
            if (value < -1500 || value > -1200 || value % 100 != 0)
                throw new IllegalArgumentException("EQ master must be -1500..-1200 centi-dB in 100-unit steps");
            return;
        }
        if (band < 1 || band > 12) throw new IllegalArgumentException("EQ band must be 1..12 (or 0 for master)");
        if (field == null) throw new IllegalArgumentException("EQ field missing");
        switch (field) {
            case "freq":
                if (value < 20 || value > 22000)
                    throw new IllegalArgumentException("EQ frequency must be 20..22000 Hz");
                break;
            case "gain":
                if (value < -1500 || value > 1500)
                    throw new IllegalArgumentException("EQ gain must be -1500..1500 centi-dB");
                break;
            case "q":
                if (value < 10 || value > 1000)
                    throw new IllegalArgumentException("EQ Q must be 10..1000 hundredths");
                break;
            default: throw new IllegalArgumentException("EQ field must be freq|gain|q");
        }
    }

    /** Edit exactly two bytes of an approved EQ snapshot; preserve all other bytes.
     * Band 0/master is supported only for the measured 52-byte preset-1 target;
     * conventional filter edits remain restricted to measured 87-byte preset 1. */
    public static byte[] eqEditFilter(byte[] baseline, int band, String field, int value) {
        validateEqEdit(band, field, value);
        EqState state = decodeEq(baseline);
        if (band == 0 && "master".equals(field)) {
            if (state == null || state.presetIndex != 1 || baseline.length != 52 || state.filters.size() != 7)
                throw new IllegalArgumentException("EQ master edit requires measured 52-byte preset 1");
            byte[] modified = Arrays.copyOf(baseline,baseline.length);
            putLe16(modified,1,value);
            return modified;
        }
        if (state == null || state.presetIndex != 1 || state.filters.size() != 12)
            throw new IllegalArgumentException("EQ edit only supports measured 87-byte preset 1");
        if (state.filters.get(band - 1).type != 2)
            throw new IllegalArgumentException("EQ filter type not verified for editing; type must remain unchanged");
        int offset = 3 + (band - 1) * 7;
        switch (field) {
            case "freq": break;
            case "gain": offset += 2; break;
            case "q": offset += 4; break;
            default: throw new IllegalArgumentException("unsupported EQ field");
        }
        byte[] modified = Arrays.copyOf(baseline, baseline.length);
        putLe16(modified, offset, value);
        return modified;
    }

    /** Copy only freq/gain/Q of the first seven bands, keeping the target's 52-byte
     * preset-1 format and each target filter type. Band 7 has a different type on
     * the measured devices: matching its parameters does NOT mean identical audio. */
    public static byte[] matchSevenEqParameters(byte[] target, byte[] source) {
        EqState dst = decodeEq(target);
        EqState src = decodeEq(source);
        if (dst == null || target.length != 52 || dst.presetIndex != 1 || dst.filters.size() != 7
                || src == null || source.length != 87 || src.presetIndex != 1 || src.filters.size() != 12
                || dst.masterGainCentiDb != src.masterGainCentiDb)
            throw new IllegalArgumentException("EQ matching needs 52-byte target and 87-byte source, both preset 1, equal master gain");
        byte[] out = Arrays.copyOf(target, target.length);
        for (int i = 0; i < 7; ++i) {
            EqFilter f = src.filters.get(i);
            if (i < 6 && dst.filters.get(i).type != f.type)
                throw new IllegalArgumentException("EQ band type mismatch: " + (i+1));
            validateEqEdit(i+1, "freq", f.frequencyHz);
            validateEqEdit(i+1, "gain", f.gainCentiDb);
            validateEqEdit(i+1, "q", f.qHundredths);
            System.arraycopy(source, 3 + i*7, out, 3 + i*7, 6);
        }
        return out;
    }

    /** Construct a complete RCSP EQ packet. No transmission occurs in this method. */
    public static byte[] eqWritePreview(EqState eq, boolean jieli, int serial) {
        return packet(ITEM_EQ, jieli, serial, encodeEq(eq));
    }

    /**
     * Minimal safe interpretation of JieLi GetTargetInfo response TLVs.
     * SDK format: [length including type][type][length-1 value bytes].
     * Type 0x05: firmware version BE16 in four hexadecimal nibbles.
     * Type 0x0A: VID BE16, PID BE16, optionally UID BE16.
     * Deliberately skip all other entries, especially type 0x0B (auth key).
     */
    public static final class DeviceInfo {
        public final Integer versionCode, vid, pid, uid;
        public final int fields;
        DeviceInfo(Integer versionCode, Integer vid, Integer pid, Integer uid, int fields) {
            this.versionCode=versionCode;
            this.vid=vid;
            this.pid=pid;
            this.uid=uid;
            this.fields=fields;
        }
        public String versionName() {
            if (versionCode == null) return "unknown";
            int code=versionCode;
            return "V_" + ((code >>> 12) & 15) + "." + ((code >>> 8) & 15)
                    + "." + ((code >>> 4) & 15) + "." + (code & 15);
        }
        private static String identifier(Integer value) {
            return value == null ? "unknown"
                    : String.format(java.util.Locale.ROOT, "0x%04X", value);
        }
        /** Safe to print: never includes raw values or auth/project strings. */
        public String diagnosticSummary() {
            return "firmware=" + versionName() + " version_code=" + identifier(versionCode)
                    + " vid=" + identifier(vid) + " pid=" + identifier(pid)
                    + " uid=" + identifier(uid) + " fields=" + fields
                    + " update_status=unknown";
        }
    }
    public static DeviceInfo decodeDeviceInfo(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        Integer version=null,vid=null,pid=null,uid=null;
        int at=0,fields=0;
        while (at < bytes.length) {
            int length=u(bytes[at++]);
            // A TLV contains at least its one-byte type. Reject truncated fields.
            if (length < 1 || length > bytes.length-at) return null;
            int type=u(bytes[at++]);
            int valueLength=length-1;
            if (type == 0x05 && valueLength >= 2) {
                version=(u(bytes[at]) << 8) | u(bytes[at+1]);
            } else if (type == 0x0A && valueLength >= 4) {
                vid=(u(bytes[at]) << 8) | u(bytes[at+1]);
                pid=(u(bytes[at+2]) << 8) | u(bytes[at+3]);
                if (valueLength >= 6) uid=(u(bytes[at+4]) << 8) | u(bytes[at+5]);
            }
            at += valueLength;
            fields++;
        }
        return new DeviceInfo(version,vid,pid,uid,fields);
    }

    public static final class Item {
        public final int id;
        public final byte[] value;
        public Item(int id, byte[] value) {this.id=id;this.value=value;}
    }
    /** Parses consecutive (item, length, value) entries, with optional QCY FF total-length wrapper. */
    public static List<Item> items(byte[] data, boolean hasHeader) {
        List<Item> out = new ArrayList<>();
        if (data == null) return out;
        int pos = 0;
        int limit = data.length;
        if (hasHeader) {
            if (limit < 2 || u(data[0]) != 0xff || u(data[1]) > limit - 2) return out;
            pos = 2;
            limit = Math.min(limit, pos + u(data[1]));
        }
        while (pos + 2 <= limit) {
            int item = u(data[pos++]);
            int size = u(data[pos++]);
            if (pos + size > limit) break;
            out.add(new Item(item, Arrays.copyOfRange(data,pos,pos+size)));
            pos += size;
        }
        return out;
    }

    public static Map<Integer,byte[]> attributes(byte[] data) {
        Map<Integer,byte[]> attrs = new LinkedHashMap<>();
        if (data == null) return attrs;
        int pos = 0;
        while (pos + 2 <= data.length) {
            int size = u(data[pos++]);
            if (size < 2 || pos + size > data.length + 1) break;
            int type = u(data[pos++]);
            int valueSize = size - 1;
            if (pos + valueSize > data.length) break;
            attrs.put(type, Arrays.copyOfRange(data,pos,pos+valueSize));
            pos += valueSize;
        }
        return attrs;
    }

    /** Log only known non-sensitive RCSP fields. Never log raw target-info bytes,
     * including a response that arrives after a timeout or in fragmented GATT packets.
     */
    public static String safeRxDiagnostic(Frame frame) {
        if (frame == null) return "RX [invalid]";
        String description = String.format(java.util.Locale.ROOT,
                "RX opcode=0x%02X serial=%d status=%d bytes=%d",
                frame.opcode, frame.serial, frame.status, frame.payload.length);
        if (frame.opcode == RCSP_TARGET_INFO) return description + " [redacted]";
        if (frame.opcode == RCSP_CUSTOM || frame.opcode == RCSP_ADV_GET || frame.opcode == 0xC2) {
            return description + " payload=" + hex(frame.payload);
        }
        return description + " [opaque]";
    }

    public static final class Frame {
        public final int opcode, serial, status;
        public final boolean command, wantsAnswer;
        public final byte[] payload;
        Frame(int opcode,int serial,int status,boolean command,boolean wantsAnswer,byte[] payload) {
            this.opcode=opcode;this.serial=serial;this.status=status;this.command=command;this.wantsAnswer=wantsAnswer;this.payload=payload;
        }
    }
    /** Streaming frame decoder: BLE notifications can split an RCSP frame arbitrarily. */
    public static final class RcspParser {
        private byte[] pending = new byte[0];
        public List<Frame> feed(byte[] chunk) {
            if (chunk == null) chunk = new byte[0];
            byte[] joined = new byte[pending.length + chunk.length];
            System.arraycopy(pending,0,joined,0,pending.length);
            System.arraycopy(chunk,0,joined,pending.length,chunk.length);
            pending=joined;
            List<Frame> frames = new ArrayList<>();
            while (pending.length >= 3) {
                int start = -1;
                for (int i=0;i+2<pending.length;i++) {
                    if (u(pending[i])==0xfe && u(pending[i+1])==0xdc && u(pending[i+2])==0xba) {start=i;break;}
                }
                if (start<0) {pending=Arrays.copyOfRange(pending,Math.max(0,pending.length-2),pending.length);break;}
                if (start>0) pending=Arrays.copyOfRange(pending,start,pending.length);
                if (pending.length<8) break;
                int len=(u(pending[5])<<8)|u(pending[6]);
                if (len>4096) {pending=Arrays.copyOfRange(pending,1,pending.length);continue;}
                int total=8+len;
                if (pending.length<total) break;
                if (u(pending[total-1])!=0xef) {pending=Arrays.copyOfRange(pending,1,pending.length);continue;}
                int flags=u(pending[3]);
                boolean command=(flags&0x80)!=0;
                int opcode=u(pending[4]);
                byte[] params=Arrays.copyOfRange(pending,7,total-1);
                if ((command && params.length>=1) || (!command && params.length>=2)) {
                    int serial=command?u(params[0]):u(params[1]);
                    int status=command?0:u(params[0]);
                    frames.add(new Frame(opcode,serial,status,command,(flags&0x40)!=0,
                            Arrays.copyOfRange(params,command?1:2,params.length)));
                }
                pending=Arrays.copyOfRange(pending,total,pending.length);
            }
            return frames;
        }
    }
}
