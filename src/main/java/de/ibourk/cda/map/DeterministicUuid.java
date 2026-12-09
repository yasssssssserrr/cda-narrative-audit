package de.ibourk.cda.map;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Generates deterministic RFC 4122 UUID v5 identifiers from a CDA document ID and element key,
 * so repeated conversions of the same CDA document produce identical {@code urn:uuid:...} references.
 */
public final class DeterministicUuid {

    /** Fixed namespace UUID (RFC 4122 DNS namespace) scoped with a project prefix. */
    private static final UUID NAMESPACE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");
    private static final String PREFIX = "de.ibourk.cda.map:";

    private DeterministicUuid() {
    }

    public static String uuid(String documentKey, String resourceType, String elementKey) {
        String name = PREFIX + safe(documentKey) + "|" + safe(resourceType) + "|" + safe(elementKey);
        return uuidV5(NAMESPACE, name).toString();
    }

    public static String urn(String documentKey, String resourceType, String elementKey) {
        return "urn:uuid:" + uuid(documentKey, resourceType, elementKey);
    }

    private static UUID uuidV5(UUID namespace, String name) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            ByteBuffer nsBytes = ByteBuffer.allocate(16);
            nsBytes.putLong(namespace.getMostSignificantBits());
            nsBytes.putLong(namespace.getLeastSignificantBits());
            sha1.update(nsBytes.array());
            sha1.update(name.getBytes(StandardCharsets.UTF_8));
            byte[] hash = sha1.digest();

            // Set version 5 (0101) and RFC 4122 variant (10xx).
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);

            ByteBuffer result = ByteBuffer.wrap(hash, 0, 16);
            return new UUID(result.getLong(), result.getLong());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
