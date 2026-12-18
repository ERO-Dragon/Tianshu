package com.rheinmetal.tianshu.echo.synthesis.zonos3;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads the float vectors of a NumPy {@code .npz} archive.
 *
 * <p>The steering tables ship as an archive rather than as JSON because they are vectors; this reads exactly the
 * subset it needs (one-dimensional little-endian float32), and refuses anything else instead of reinterpreting bytes.
 * A silently misread {@code >f4} or {@code fortran_order} array would still be a plausible vector, and the voice would
 * drift without an error anywhere.</p>
 */
public final class Zonos3Npz {
    private static final byte[] MAGIC = {(byte) 0x93, 'N', 'U', 'M', 'P', 'Y'};

    private final Map<String, float[]> vectors;

    private Zonos3Npz(Map<String, float[]> vectors) {
        this.vectors = Collections.unmodifiableMap(vectors);
    }

    public static Zonos3Npz open(Path archive) throws IOException {
        Map<String, float[]> vectors = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(java.nio.file.Files.newInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory() || !entry.getName().endsWith(".npy")) {
                    continue;
                }
                String name = entry.getName().substring(0, entry.getName().length() - ".npy".length());
                vectors.put(name, readArray(readFully(zip), archive + "!" + entry.getName()));
            }
        }
        if (vectors.isEmpty()) {
            throw new IOException("the archive holds no .npy entries: " + archive);
        }
        return new Zonos3Npz(vectors);
    }

    public Map<String, float[]> vectors() {
        return vectors;
    }

    private static float[] readArray(byte[] bytes, String origin) throws IOException {
        if (bytes.length < MAGIC.length + 2) {
            throw new IOException("not a NumPy array: " + origin);
        }
        for (int index = 0; index < MAGIC.length; index++) {
            if (bytes[index] != MAGIC[index]) {
                throw new IOException("not a NumPy array: " + origin);
            }
        }
        int major = bytes[MAGIC.length] & 0xff;
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int headerStart = MAGIC.length + 2;
        int headerLength;
        if (major == 1) {
            headerLength = buffer.getShort(headerStart) & 0xffff;
            headerStart += 2;
        } else if (major >= 2) {
            headerLength = buffer.getInt(headerStart);
            headerStart += 4;
        } else {
            throw new IOException("unsupported NumPy header version " + major + ": " + origin);
        }
        String header = new String(bytes, headerStart, headerLength, StandardCharsets.US_ASCII);
        if (!header.contains("'<f4'")) {
            throw new IOException("only little-endian float32 arrays are read: " + origin + " declares " + header);
        }
        if (!header.contains("'fortran_order': False")) {
            throw new IOException("fortran order is not supported: " + origin);
        }
        int[] shape = shape(header, origin);
        long elements = 1;
        for (int dimension : shape) {
            elements *= dimension;
        }
        int offset = headerStart + headerLength;
        long available = (bytes.length - offset) / Float.BYTES;
        if (elements != available) {
            throw new IOException("the array declares " + elements + " values but holds " + available + ": " + origin);
        }
        float[] values = new float[(int) elements];
        ByteBuffer data = ByteBuffer.wrap(bytes, offset, (int) elements * Float.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        for (int index = 0; index < values.length; index++) {
            values[index] = data.getFloat();
        }
        for (float value : values) {
            if (!Float.isFinite(value)) {
                throw new IOException("the array holds a non-finite value: " + origin);
            }
        }
        return values;
    }

    private static int[] shape(String header, String origin) throws IOException {
        int open = header.indexOf("'shape':");
        if (open < 0) {
            throw new IOException("the header has no shape: " + origin);
        }
        int left = header.indexOf('(', open);
        int right = header.indexOf(')', left);
        if (left < 0 || right < 0) {
            throw new IOException("the header shape is malformed: " + origin);
        }
        String inner = header.substring(left + 1, right).trim();
        if (inner.isEmpty()) {
            return new int[0];
        }
        String[] parts = inner.split(",");
        int[] shape = new int[parts.length];
        int used = 0;
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                shape[used++] = Integer.parseInt(trimmed);
            } catch (NumberFormatException malformed) {
                throw new IOException("the header shape is malformed: " + origin);
            }
        }
        return used == shape.length ? shape : java.util.Arrays.copyOf(shape, used);
    }

    private static byte[] readFully(InputStream stream) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int read; (read = stream.read(chunk)) > 0; ) {
            out.write(chunk, 0, read);
        }
        return out.toByteArray();
    }
}
