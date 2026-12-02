package cz.pitriss.qcysrv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** App-private snapshots grouped by bonded address. No transport dependency. */
final class QcyEqCatalog {
    static final int VERSION = 1;
    static final String CONFIRM_ACTIVATE = "APPLY_CATALOG_EQ";
    static final long MAX_READ_AGE_MS = 30_000;
    private static final String SCHEMA = "qcy-eq-catalog:" + VERSION;
    private static final int MAX_PROFILES = 32;
    private static final int MAX_STORAGE = 24_000;
    private static final int MAX_TOKEN = 768;
    private static final Object LOCK = new Object();
    private final Path directory;

    QcyEqCatalog(Path directory) { this.directory = directory; }

    record Snapshot(String mac, String firmware, String vid, String pid, int mtu, long readMs) {
        Snapshot {
            mac = QcyEqCatalog.mac(mac);
            require(firmware != null && firmware.matches("V_[0-9]{1,5}(\\.[0-9]{1,5}){3}"), "invalid_firmware");
            require("0x1C52".equals(vid) && "0x8076".equals(pid), "invalid_vendor_identity");
            require(mtu >= 23 && mtu <= 517 && readMs > 0, "invalid_snapshot_provenance");
        }

        Map<String, Object> metadata() {
            return Map.of("kind", "active_read", "device_mac", mac, "firmware", firmware,
                    "vid", vid, "pid", pid, "mtu", mtu, "read_ms", readMs);
        }
    }

    /** The archive carries source claims. Only a capture in this app is marked live locally. */
    record Profile(String id, String revision, String name, String hex, String sha,
                   Snapshot source, String origin) {
        Profile {
            require(uuid(id) && uuid(revision), "invalid_id_or_revision");
            name = checkedName(name);
            require(source != null, "missing_provenance");
            require("live_read".equals(origin) || "imported".equals(origin), "invalid_origin");
            require(hex != null && (hex.length() == 104 || hex.length() == 118 || hex.length() == 174)
                    && hex.matches("[0-9a-fA-F]+"), "invalid_eq_layout_or_hex");
            hex = hex.toLowerCase(Locale.ROOT);
            require(validSha(sha) && QcyProtocol.sha256Hex(QcyProtocol.fromHex(hex)).equals(sha),
                    "sha_mismatch");
        }

        Map<String, Object> summary(Integer target) {
            var eq = QcyProtocol.decodeEq(QcyProtocol.fromHex(hex));
            int master = eq.masterGainCentiDb;
            var result = new LinkedHashMap<String, Object>();
            result.put("id", id);
            result.put("revision", revision);
            result.put("name", name);
            result.put("payload_bytes", hex.length() / 2);
            result.put("preset_index", eq.presetIndex);
            result.put("sha256", sha);
            result.put("origin", origin);
            result.put("source", source.metadata());
            result.put("master_centi_db", master);
            List<Integer> types = new ArrayList<>();
            for (var filter : eq.filters) types.add(filter.type);
            result.put("filter_types", types);
            if (target != null) {
                int suggested = Math.min(master, target);
                result.put("normalization", Map.of("target_master_centi_db", target,
                        "suggested_master_centi_db", suggested, "delta_centi_db", suggested - master,
                        "dsp_verified", false));
            }
            return result;
        }

        String archive() { return encode(archiveLine()); }

        private String archiveLine() {
            return String.join("\t", SCHEMA, source.mac, id, encode(name), hex, sha,
                    source.firmware, source.vid, source.pid, Integer.toString(source.mtu),
                    Long.toString(source.readMs));
        }
    }

    interface SnapshotReader {
        Profile capture(String mac, String name, String sha);
    }

    static Profile capture(String mac, String name, String expectedSha, boolean ready,
                           Snapshot source, long now, String hex, String reportedSha) {
        require(ready && source != null, "active_read_unavailable");
        require(source.mac.equals(mac(mac)), "wrong_device");
        require(source.readMs <= now && now - source.readMs <= MAX_READ_AGE_MS, "stale_active_read");
        require(validSha(expectedSha) && expectedSha.equals(reportedSha), "active_sha_changed");
        return new Profile(newId(), newId(), name, hex, expectedSha, source, "live_read");
    }

    Profile activationProfile(QcyEqEdit.Identity live, String target, String id,
                              String revision, String sha, String confirmation) throws IOException {
        require(CONFIRM_ACTIVATE.equals(confirmation), "explicit APPLY_CATALOG_EQ confirmation required");
        live.requireTarget(target);
        Profile profile = activationProfile(live.mac, id, revision, sha);
        Snapshot source = profile.source;
        var liveInfo = new QcyProtocol.DeviceInfo(live.firmware, live.vid, live.pid, null, 0);
        require(source.mac.equals(live.mac) && source.firmware.equals(liveInfo.versionName())
                && source.vid.equals(String.format(Locale.ROOT, "0x%04X", live.vid))
                && source.pid.equals(String.format(Locale.ROOT, "0x%04X", live.pid))
                && source.mtu == live.mtu, "source_identity_mismatch");
        QcyEqCopy.requireCustom59(QcyProtocol.fromHex(profile.hex));
        return profile;
    }

    private Profile activationProfile(String mac, String id, String revision, String sha) throws IOException {
        synchronized (LOCK) {
            Profile profile = current(load(mac), id, revision);
            require(profile.sha.equals(sha), "sha_mismatch");
            return profile;
        }
    }

    void requireCurrent(Profile selected) throws IOException {
        Profile current = activationProfile(selected.source.mac, selected.id, selected.revision, selected.sha);
        require(current.equals(selected), "profile_changed");
    }

    byte[] activationCandidate(Profile selected, byte[] fresh) throws IOException {
        requireCurrent(selected);
        byte[] candidate = QcyProtocol.fromHex(selected.hex);
        QcyEqEdit.verifyCompatible(fresh, candidate);
        return candidate;
    }

    Map<String, Object> execute(String operation, String address, String id, String name,
                                String revision, String sha, String origin, String archive,
                                Integer targetMaster, SnapshotReader reader) throws IOException {
        String mac = mac(address);
        require(operation != null, "missing_operation");
        var result = new LinkedHashMap<String, Object>();
        result.put("version", VERSION);
        result.put("device_mac", mac);
        result.put("operation", operation);
        result.put("firmware_catalog", "unverified");
        result.put("hardware_write", "not_supported");
        if ("apply".equals(operation)) {
            result.put("status", "not_supported");
            return result;
        }
        result.put("status", "ok");
        synchronized (LOCK) {
            List<Profile> profiles = load(mac);
            switch (operation) {
                case "list":
                    List<Map<String, Object>> summaries = new ArrayList<>();
                    for (var profile : profiles) summaries.add(profile.summary(targetMaster));
                    result.put("profiles", summaries);
                    break;
                case "save-as":
                    Profile captured = reader.capture(mac, name, sha);
                    require(mac.equals(captured.source.mac) && "live_read".equals(captured.origin),
                            "invalid_capture_origin");
                    add(profiles, captured);
                    save(mac, profiles);
                    result.put("profile", captured.summary(targetMaster));
                    break;
                case "import":
                    Profile imported = parseArchive(decode(archive, MAX_TOKEN), newId(), "imported");
                    require(mac.equals(imported.source.mac), "wrong_device");
                    add(profiles, imported);
                    save(mac, profiles);
                    result.put("profile", imported.summary(targetMaster));
                    break;
                case "rename":
                    Profile previous = current(profiles, id, revision);
                    Profile renamed = new Profile(previous.id, newId(), name, previous.hex,
                            previous.sha, previous.source, previous.origin);
                    int position = profiles.indexOf(previous);
                    profiles.remove(position);
                    validateUnique(profiles, renamed);
                    profiles.add(position, renamed);
                    save(mac, profiles);
                    result.put("profile", renamed.summary(targetMaster));
                    break;
                case "delete":
                    Profile deleted = current(profiles, id, revision);
                    require(deleted.origin.equals(origin), "origin_mismatch");
                    require(deleted.sha.equals(sha), "sha_mismatch");
                    profiles.remove(deleted);
                    save(mac, profiles);
                    result.put("id", deleted.id);
                    break;
                case "preview":
                    result.put("status", "unverified");
                    result.put("profile", find(profiles, id).summary(targetMaster));
                    break;
                case "export":
                    Profile exported = find(profiles, id);
                    result.put("id", exported.id);
                    result.put("archive", exported.archive());
                    break;
                default:
                    throw new IllegalArgumentException("unknown_operation");
            }
        }
        return result;
    }

    private Path file(String mac) {
        return directory.resolve("eq-catalog-" + mac.replace(":", "") + ".txt");
    }

    private List<Profile> load(String mac) throws IOException {
        byte[] bytes;
        Path path = file(mac);
        try {
            if (Files.size(path) > MAX_STORAGE) throw new IOException("catalog too large");
            bytes = Files.readAllBytes(path);
        } catch (NoSuchFileException absent) {
            return new ArrayList<>();
        }
        var profiles = new ArrayList<Profile>();
        try {
            require(bytes.length <= MAX_STORAGE, "catalog_too_large");
            String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
            require(lines.length >= 2 && SCHEMA.equals(lines[0]), "unsupported_storage_version");
            require(lines[lines.length - 1].isEmpty(), "truncated_catalog");
            for (int i = 1; i < lines.length - 1; i++) {
                String[] parts = lines[i].split("\t", 3);
                require(parts.length == 3, "invalid_storage_entry");
                Profile profile = parseArchive(parts[2], parts[0], parts[1]);
                require(mac.equals(profile.source.mac), "wrong_device");
                add(profiles, profile);
            }
        } catch (IllegalArgumentException corrupt) {
            throw new IOException("invalid stored catalog", corrupt);
        }
        return profiles;
    }

    private void save(String mac, List<Profile> profiles) throws IOException {
        var content = new StringBuilder(SCHEMA).append('\n');
        for (Profile profile : profiles) {
            content.append(profile.revision).append('\t').append(profile.origin).append('\t')
                    .append(profile.archiveLine()).append('\n');
        }
        byte[] bytes = content.toString().getBytes(StandardCharsets.US_ASCII);
        if (bytes.length > MAX_STORAGE) throw new IOException("catalog too large");
        Path pending = Files.createTempFile(directory, "eq-catalog-", ".pending");
        try {
            try (var channel = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(pending, file(mac), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static Profile parseArchive(String line, String revision, String origin) {
        String[] parts = line.split("\t", -1);
        require(parts.length == 11 && SCHEMA.equals(parts[0]), "unsupported_archive_schema");
        require(parts[1].equals(mac(parts[1])), "noncanonical_archive_mac");
        require(parts[9].matches("[1-9][0-9]{0,2}") && parts[10].matches("[1-9][0-9]{0,18}"),
                "invalid_provenance_types");
        Snapshot source = new Snapshot(parts[1], parts[6], parts[7], parts[8],
                Integer.parseInt(parts[9]), Long.parseLong(parts[10]));
        String name = decode(parts[3], 256);
        require(name.equals(checkedName(name)), "noncanonical_archive_name");
        require(parts[4].equals(parts[4].toLowerCase(Locale.ROOT)), "noncanonical_archive_hex");
        return new Profile(parts[2], revision, name, parts[4], parts[5], source, origin);
    }

    private static Profile find(List<Profile> profiles, String id) {
        require(uuid(id), "invalid_id");
        for (Profile profile : profiles) if (profile.id.equals(id)) return profile;
        throw new IllegalArgumentException("profile_not_found");
    }

    private static Profile current(List<Profile> profiles, String id, String revision) {
        Profile profile = find(profiles, id);
        require(profile.revision.equals(revision), "revision_changed");
        return profile;
    }

    private static void add(List<Profile> profiles, Profile candidate) {
        require(profiles.size() < MAX_PROFILES, "catalog_full");
        validateUnique(profiles, candidate);
        profiles.add(candidate);
    }

    private static void validateUnique(List<Profile> profiles, Profile candidate) {
        for (Profile profile : profiles) {
            require(!profile.id.equals(candidate.id), "duplicate_id");
            require(!nameKey(profile.name).equals(nameKey(candidate.name)), "duplicate_name");
            require(!profile.sha.equals(candidate.sha), "duplicate_payload");
        }
    }

    private static String checkedName(String name) {
        require(name != null && name.length() <= 160 && !name.matches("(?s).*[\\p{C}\\p{Zl}\\p{Zp}].*"),
                "invalid_name");
        String normal = Normalizer.normalize(name, Normalizer.Form.NFKC).replaceAll("\\p{Zs}+", " ").trim();
        require(!normal.isEmpty() && normal.codePointCount(0, normal.length()) <= 48
                && normal.getBytes(StandardCharsets.UTF_8).length <= 144, "invalid_name");
        return normal;
    }

    private static String nameKey(String name) {
        return name.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
    }

    static String mac(String value) {
        String normalized = QcyDeviceIdentity.normalize(value);
        require(normalized != null && !"00:00:00:00:00:00".equals(normalized)
                && !"FF:FF:FF:FF:FF:FF".equals(normalized), "invalid_device_mac");
        return normalized;
    }

    private static boolean uuid(String value) {
        return value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }

    private static String newId() { return UUID.randomUUID().toString(); }

    private static boolean validSha(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String token, int cap) {
        require(token != null && token.length() <= cap && token.matches("[A-Za-z0-9_-]+"), "invalid_archive_encoding");
        String text = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
        require(encode(text).equals(token), "noncanonical_archive_encoding");
        return text;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }
}
