package cz.pitriss.qcysrv;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline policy and private snapshot history for the measured A30 custom59 write path. */
final class QcyEqEdit {
    static final String MODE = "custom59_edit";
    static final String CONFIRM_APPLY = "APPLY_CUSTOM_EQ";
    static final String CONFIRM_RESTORE = "RESTORE_CUSTOM_EQ";

    static final class Identity {
        final String mac;
        final int firmware, vid, pid, mtu;

        Identity(String mac, Integer firmware, Integer vid, Integer pid, int mtu, boolean jieli) {
            this.mac = QcyEqCopy.mac(mac);
            if (!jieli || !Integer.valueOf(0x2007).equals(firmware)
                    || !Integer.valueOf(0x1C52).equals(vid) || !Integer.valueOf(0x8076).equals(pid)
                    || mtu != 247)
                throw new IllegalArgumentException("custom59 requires Jieli A30, firmware V_2.0.0.7, VID 0x1C52, PID 0x8076 and MTU 247");
            this.firmware = firmware;
            this.vid = vid;
            this.pid = pid;
            this.mtu = mtu;
        }

        void requireTarget(String target) {
            if (!mac.equals(QcyEqCopy.mac(target)))
                throw new IllegalArgumentException("connected bonded MAC differs from requested target");
        }

        boolean matches(Identity other) {
            return other != null && mac.equals(other.mac) && firmware == other.firmware
                    && vid == other.vid && pid == other.pid && mtu == other.mtu;
        }

        String filePrefix() {
            return String.format(Locale.ROOT, "%s.%04x.%04x.%04x.%d.custom59.",
                    History.prefix(mac), firmware, vid, pid, mtu);
        }
    }

    enum Field {
        FREQ(0, QcyEqCopy.FREQUENCY_MIN, QcyEqCopy.FREQUENCY_MAX, "Hz"),
        GAIN(2, QcyEqCopy.GAIN_MIN, QcyEqCopy.GAIN_MAX, "centi-dB"),
        Q(4, QcyEqCopy.Q_MIN, QcyEqCopy.Q_MAX, "hundredths"),
        MASTER(1, QcyEqCopy.MASTER_MIN, QcyEqCopy.MASTER_MAX, "centi-dB");

        final int offset, min, max;
        final String unit;

        Field(int offset, int min, int max, String unit) {
            this.offset = offset;
            this.min = min;
            this.max = max;
            this.unit = unit;
        }

        String token() { return name().toLowerCase(Locale.ROOT); }

        boolean allowsType(int type) {
            return this != MASTER && (type == 2 || (type == 5 && this == GAIN));
        }
    }

    static final class Change {
        final int band, before, after;
        final Field field;

        Change(int band, Field field, int before, int after) {
            this.band = band;
            this.field = field;
            this.before = before;
            this.after = after;
        }
    }

    static final class Plan {
        final Identity identity;
        final int slot;
        final String baselineSha, candidateSha;
        final List<Change> changes;
        final List<Integer> changedOffsets;
        private final byte[] baseline, candidate;

        private Plan(Identity identity, byte[] baseline, byte[] candidate, List<Change> changes) {
            this.identity = identity;
            this.slot = QcyProtocol.u(baseline[0]);
            this.baseline = baseline.clone();
            this.candidate = candidate;
            this.baselineSha = QcyProtocol.sha256Hex(baseline);
            this.candidateSha = QcyProtocol.sha256Hex(candidate);
            this.changes = Collections.unmodifiableList(changes);
            this.changedOffsets = Collections.unmodifiableList(diff(baseline, candidate));
        }

        byte[] baseline() { return baseline.clone(); }
        byte[] candidate() { return candidate.clone(); }

        void requireFresh(byte[] fresh) {
            if (!Arrays.equals(fresh, baseline))
                throw new IllegalArgumentException("fresh EQ differs from the prepared baseline");
        }
    }

    /** Owned by the BLE handler. A successful authorization consumes the plan before any GET. */
    static final class Session {
        private Plan pending;

        Plan pending() { return pending; }
        void clear() { pending = null; }
        void prepare(Plan plan) { pending = plan; }

        boolean admit(boolean laneBusy, boolean applying) {
            if (laneBusy) return false;
            if (!applying) clear();
            return true;
        }

        boolean observe(byte[] fresh) {
            if (pending == null || Arrays.equals(fresh, pending.baseline)) return false;
            clear();
            return true;
        }

        Plan consume(Identity live, String baselineSha, String candidateSha, String confirmation) {
            Plan approved = pending;
            if (approved == null) throw new IllegalArgumentException("prepare a fresh edit plan first");
            if (!approved.identity.matches(live)
                    || !approved.baselineSha.equals(QcyEqCopy.sha(baselineSha))
                    || !approved.candidateSha.equals(QcyEqCopy.sha(candidateSha))
                    || !CONFIRM_APPLY.equals(confirmation))
                throw new IllegalArgumentException("plan identity, both hashes and APPLY_CUSTOM_EQ must match");
            clear();
            return approved;
        }
    }

    static Plan plan(Identity identity, String expectedSha, byte[] fresh, String edits) {
        requireFreshSha(expectedSha, fresh);
        if (edits == null || edits.trim().isEmpty())
            throw new IllegalArgumentException("expected band:field:integer edits");
        byte[] candidate = fresh.clone();
        ByteBuffer data = ByteBuffer.wrap(candidate).order(ByteOrder.LITTLE_ENDIAN);
        List<Change> changes = new ArrayList<>();
        boolean[] requested = new boolean[QcyEqCopy.BYTES];
        for (String token : edits.trim().split("\\s+")) {
            String[] parts = token.split(":", -1);
            if (parts.length != 3 || !parts[0].matches("[0-8]")
                    || !parts[2].matches("-?[0-9]+"))
                throw new IllegalArgumentException("expected band:field:integer with band 0..8");
            int band = Integer.parseInt(parts[0]);
            Field field;
            try {
                field = Field.valueOf(parts[1].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("field must be freq, gain, q or master");
            }
            int value = Integer.parseInt(parts[2]);
            int offset = fieldOffset(fresh, band, field);
            if (requested[offset]) throw new IllegalArgumentException("duplicate band and field");
            if (value < field.min || value > field.max)
                throw new IllegalArgumentException(field.token() + " must be " + field.min + ".." + field.max + " " + field.unit);
            int before = data.getShort(offset);
            if (before == value)
                throw new IllegalArgumentException("requested field already has this value at band " + band);
            requested[offset] = requested[offset + 1] = true;
            data.putShort(offset, (short) value);
            changes.add(new Change(band, field, before, value));
        }
        verifyCompatible(fresh, candidate);
        for (int offset : diff(fresh, candidate)) {
            if (!requested[offset]) throw new IllegalStateException("change outside requested EQ bytes");
        }
        return new Plan(identity, fresh, candidate, changes);
    }

    private static int fieldOffset(byte[] raw, int band, Field field) {
        if (band == 0 && field == Field.MASTER) return field.offset;
        if (band > 0) {
            int record = 3 + (band - 1) * 7;
            if (field.allowsType(QcyProtocol.u(raw[record + 6]))) return record + field.offset;
        }
        throw new IllegalArgumentException("field is not editable on band " + band + " for this filter type");
    }

    static void requireFreshSha(String expected, byte[] fresh) {
        QcyEqCopy.requireCustom59(fresh);
        if (!QcyProtocol.sha256Hex(fresh).equals(QcyEqCopy.sha(expected)))
            throw new IllegalArgumentException("fresh EQ SHA-256 mismatch");
    }

    static void verifyCompatible(byte[] baseline, byte[] candidate) {
        QcyEqCopy.requireCustom59(baseline);
        QcyEqCopy.requireCustom59(candidate);
        if (candidate[0] != baseline[0]) throw new IllegalArgumentException("custom EQ slot mismatch");
        for (int offset : diff(baseline, candidate)) {
            if (offset < 3) continue; // Master preamp, after checking the slot.
            int field = (offset - 3) % 7;
            int type = QcyProtocol.u(baseline[offset - field + 6]);
            if (field < 6 && (type == 2 || (type == 5 && (field == 2 || field == 3)))) continue;
            throw new IllegalArgumentException("read or snapshot changes an opaque EQ field or filter type");
        }
    }

    private static List<Integer> diff(byte[] left, byte[] right) {
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) offsets.add(i);
        }
        return offsets;
    }

    enum Readback { EXACT, UNCHANGED, PARTIAL, FOREIGN }

    static Readback readback(byte[] fresh, byte[] baseline, byte[] candidate) {
        if (Arrays.equals(fresh, candidate)) return Readback.EXACT;
        if (Arrays.equals(fresh, baseline)) return Readback.UNCHANGED;
        if (fresh == null || fresh.length != QcyEqCopy.BYTES) return Readback.FOREIGN;
        for (int i = 0; i < fresh.length; i++) {
            if (fresh[i] != baseline[i] && fresh[i] != candidate[i]) return Readback.FOREIGN;
        }
        return Readback.PARTIAL;
    }

    static final class History {
        private static final Pattern NAME = Pattern.compile(
                "eq-edit\\.([0-9A-F]{12})\\.([0-9a-f]{4})\\.([0-9a-f]{4})\\.([0-9a-f]{4})\\.([0-9]+)\\.custom59\\.([0-9a-f]{2})\\.([0-9a-f]{64})\\.bin");
        private static final Object SAVE_LOCK = new Object();
        private final Path directory;
        private final MoveSnapshot moveSnapshot;
        private final SyncDirectory syncDirectory;

        interface MoveSnapshot { void move(Path pending, Path target) throws IOException; }
        interface SyncDirectory { void sync(Path directory) throws IOException; }

        History(Path directory, SyncDirectory syncDirectory) {
            this(directory, History::moveAtomically, syncDirectory);
        }

        History(Path directory, MoveSnapshot moveSnapshot, SyncDirectory syncDirectory) {
            this.directory = directory;
            this.moveSnapshot = moveSnapshot;
            this.syncDirectory = syncDirectory;
        }

        private static void moveAtomically(Path pending, Path target) throws IOException {
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE);
        }

        static String prefix(String mac) { return "eq-edit." + QcyEqCopy.mac(mac).replace(":", ""); }

        private Path path(Identity identity, int slot, String sha) {
            if (slot < 0x81 || slot > 0xFE) throw new IllegalArgumentException("invalid custom EQ slot");
            return directory.resolve(identity.filePrefix() + Integer.toHexString(slot) + "." + QcyEqCopy.sha(sha) + ".bin");
        }

        void save(Identity identity, byte[] baseline) throws IOException {
            QcyEqCopy.requireCustom59(baseline);
            int slot = QcyProtocol.u(baseline[0]);
            String sha = QcyProtocol.sha256Hex(baseline);
            Path target = path(identity, slot, sha);

            // All writers of these app-private names run in one process. ATOMIC_MOVE may
            // replace a target, so hold the shared lock from the absence check through publication.
            synchronized (SAVE_LOCK) {
                if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                    publish(target, baseline);
                }
                try {
                    if (!Arrays.equals(load(identity, slot, sha), baseline))
                        throw new IllegalArgumentException("backup_conflict: stored baseline bytes differ");
                } catch (IOException | UnsupportedOperationException ex) {
                    throw ioFailure("verify snapshot", ex);
                }
                // Retry the directory sync even when a previous save already published the file.
                syncDirectory.sync(directory);
            }
        }

        private void publish(Path target, byte[] baseline) throws IOException {
            Path pending;
            try {
                pending = Files.createTempFile(directory, "eq-edit-", ".pending");
            } catch (IOException ex) {
                throw ioFailure("create pending snapshot", ex);
            }
            String phase = "write pending snapshot";
            try {
                try (FileOutputStream stream = new FileOutputStream(pending.toFile())) {
                    stream.write(baseline);
                    phase = "sync pending snapshot";
                    stream.getFD().sync();
                    phase = "close pending snapshot";
                }
                phase = "publish snapshot";
                moveSnapshot.move(pending, target);
            } catch (IOException | UnsupportedOperationException ex) {
                IOException failure = ioFailure(phase, ex);
                try {
                    Files.deleteIfExists(pending);
                } catch (IOException cleanup) {
                    failure.addSuppressed(ioFailure("clean up pending snapshot", cleanup));
                }
                throw failure;
            }
        }

        private static IOException ioFailure(String phase, Exception cause) {
            return new IOException(phase + ": " + cause.getClass().getSimpleName(), cause);
        }

        byte[] restoreCandidate(Identity identity, String currentSha, String backupSha, byte[] fresh)
                throws IOException {
            requireFreshSha(currentSha, fresh);
            byte[] candidate = load(identity, QcyProtocol.u(fresh[0]), backupSha);
            verifyCompatible(fresh, candidate);
            return candidate;
        }

        byte[] rollbackBaseline(Identity identity, byte[] baseline) throws IOException {
            byte[] saved = load(identity, QcyProtocol.u(baseline[0]), QcyProtocol.sha256Hex(baseline));
            if (!Arrays.equals(saved, baseline))
                throw new IllegalArgumentException("immutable rollback snapshot differs from the baseline");
            return saved;
        }

        byte[] load(Identity identity, int slot, String sha) throws IOException {
            Path snapshot = path(identity, slot, sha);
            return loadExact(snapshot, slot, QcyEqCopy.sha(sha));
        }

        private static byte[] loadExact(Path snapshot, int slot, String sha) throws IOException {
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(snapshot, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException ex) {
                throw invalidSnapshot();
            }
            if (!attributes.isRegularFile() || attributes.size() != QcyEqCopy.BYTES)
                throw invalidSnapshot();
            ByteBuffer bytes = ByteBuffer.allocate(QcyEqCopy.BYTES + 1);
            try (var channel = Files.newByteChannel(snapshot, LinkOption.NOFOLLOW_LINKS)) {
                while (bytes.hasRemaining() && channel.read(bytes) != -1) {
                    // Allow short reads while bounding the snapshot size.
                }
            }
            if (bytes.position() != QcyEqCopy.BYTES) throw invalidSnapshot();
            byte[] raw = Arrays.copyOf(bytes.array(), QcyEqCopy.BYTES);
            QcyEqCopy.requireCustom59(raw);
            if (QcyProtocol.u(raw[0]) != slot || !QcyProtocol.sha256Hex(raw).equals(sha))
                throw new IllegalArgumentException("backup_conflict: saved slot or SHA-256 differs");
            return raw;
        }

        private static IllegalArgumentException invalidSnapshot() {
            return new IllegalArgumentException("backup_missing_or_conflict: expected an immutable 59-byte snapshot");
        }

        List<Snapshot> list(String mac) throws IOException {
            List<Snapshot> snapshots = new ArrayList<>();
            try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, prefix(mac) + ".*.bin")) {
                for (Path file : files) {
                    Matcher fields = NAME.matcher(file.getFileName().toString());
                    if (!fields.matches()) continue;
                    int slot = Integer.parseInt(fields.group(6), 16);
                    String sha = fields.group(7);
                    boolean valid;
                    try {
                        loadExact(file, slot, sha);
                        valid = true;
                    } catch (IllegalArgumentException | IOException ex) {
                        valid = false;
                    }
                    snapshots.add(new Snapshot(fields, slot, sha, valid));
                }
            }
            snapshots.sort(Comparator.comparingInt((Snapshot s) -> s.slot).thenComparing(s -> s.sha));
            return snapshots;
        }
    }

    static final class Snapshot {
        final String firmware, vid, pid, mtu, sha;
        final int slot;
        final boolean valid;

        Snapshot(Matcher fields, int slot, String sha, boolean valid) {
            this.firmware = fields.group(2);
            this.vid = fields.group(3);
            this.pid = fields.group(4);
            this.mtu = fields.group(5);
            this.slot = slot;
            this.sha = sha;
            this.valid = valid;
        }
    }
}
