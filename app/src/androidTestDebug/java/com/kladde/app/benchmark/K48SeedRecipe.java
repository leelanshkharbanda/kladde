package com.kladde.app.benchmark;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.zip.Adler32;
import java.util.zip.CRC32;

public final class K48SeedRecipe {
    public static final String VERSION = "k48-disposable-v1";
    public static final int POSTS = 10_000;
    public static final int PEOPLE = 50;
    public static final int SAVED_DAYS = 2_920;
    public static final int LONG_UNICODE = 1_000;
    public static final int PHOTOS = 1_000;
    public static final int SHARED_PHOTOS = 250;
    public static final int CLIPS = 125;
    public static final int COMPLETE_TRANSCRIPTS = 63;
    public static final int FAILED_TRANSCRIPTS = 31;
    public static final int WIDTH = 96;
    public static final int HEIGHT = 72;
    public static final int CLIP_MILLIS = 200;

    private static final LocalDate FIRST = LocalDate.of(2018, 1, 1);

    private K48SeedRecipe() {}

    public record Post(String id, String day, int minute, long at, int mood,
                       String personId, String handle, String body, boolean longUnicode) {}

    public static String personId(int person) {
        requireIndex(person, PEOPLE);
        return id(1, person);
    }

    public static String handle(int person) {
        requireIndex(person, PEOPLE);
        return "fixture" + person;
    }

    public static String entryId(int post) {
        requireIndex(post, POSTS);
        return id(2, post);
    }

    public static Post post(int index) {
        String id = entryId(index);
        int person = index % PEOPLE;
        LocalDate day = FIRST.plusDays(index % SAVED_DAYS);
        int minute = index * 17 % 1440;
        long at = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() + minute * 60_000L;
        boolean longUnicode = index % 10 == 0;
        String body = "Synthetic K48 journal " + index + " @" + handle(person)
            + " facet" + (index % 7) + " https://example.invalid/k48/" + (index % 19);
        if (longUnicode) body += " café e\u0301 हिन्दी 日本語 مرحبا 👩🏽‍💻 夜の記録 ".repeat(24);
        return new Post(id, day.toString(), minute, at, 1 + index % 5,
            personId(person), handle(person), body, longUnicode);
    }

    public static int photoOwner(int image) {
        requireIndex(image, PHOTOS);
        return image * 10;
    }

    public static int sharedPhotoOwner(int image) {
        requireIndex(image, SHARED_PHOTOS);
        return photoOwner(image) + 1;
    }

    public static int clipOwner(int clip) {
        requireIndex(clip, CLIPS);
        return clip * 80 + 2;
    }

    public static String transcriptState(int clip) {
        requireIndex(clip, CLIPS);
        return switch (clip % 4) {
            case 0, 1 -> "complete";
            case 2 -> "failed";
            default -> "";
        };
    }

    public static String transcript(int clip) {
        requireIndex(clip, CLIPS);
        return "transcriptfixture " + clip + " " + switch (clip % 3) {
            case 0 -> "quiet platform";
            case 1 -> "ruhige Station";
            default -> "estación tranquila";
        };
    }

    public static byte[] png(int image, boolean thumbnail) {
        requireIndex(image, PHOTOS);
        int width = thumbnail ? WIDTH / 2 : WIDTH;
        int height = thumbnail ? HEIGHT / 2 : HEIGHT;
        byte[] scanlines = new byte[height * (1 + width * 3)];
        int out = 0;
        for (int y = 0; y < height; y++) {
            out++;
            for (int x = 0; x < width; x++) {
                scanlines[out++] = (byte) (image + x * 19 + y * 3);
                scanlines[out++] = (byte) ((image >>> 8) + x * 7 + y * 17);
                scanlines[out++] = (byte) (image * 11 + x * 3 + y * 13);
            }
        }
        // A single stored DEFLATE block keeps generated PNG bytes identical across runtimes.
        try {
            ByteArrayOutputStream encoded = new ByteArrayOutputStream(scanlines.length + 16);
            DataOutputStream zlib = new DataOutputStream(encoded);
            int length = scanlines.length;
            zlib.write(new byte[] {0x78, 1, 1, (byte) length, (byte) (length >>> 8),
                (byte) ~length, (byte) (~length >>> 8)});
            zlib.write(scanlines);
            Adler32 adler = new Adler32();
            adler.update(scanlines);
            zlib.writeInt((int) adler.getValue());
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            DataOutputStream stream = new DataOutputStream(png);
            stream.writeLong(0x89504e470d0a1a0aL);
            chunk(stream, "IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put((byte) 8).put((byte) 2).array());
            chunk(stream, "IDAT", encoded.toByteArray());
            chunk(stream, "IEND", new byte[0]);
            return png.toByteArray();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }

    public static byte[] wave(int clip) {
        requireIndex(clip, CLIPS);
        int sampleRate = 8_000;
        int frames = sampleRate * CLIP_MILLIS / 1000;
        ByteBuffer wav = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + frames * 2);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(sampleRate).putInt(sampleRate * 2);
        wav.putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(frames * 2);
        for (int i = 0; i < frames; i++) wav.putShort((short) ((i * (clip + 13) % 200 - 100) * 70));
        return wav.array();
    }

    private static void chunk(DataOutputStream stream, String type, byte[] bytes) throws IOException {
        byte[] marker = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(marker);
        crc.update(bytes);
        stream.writeInt(bytes.length);
        stream.write(marker);
        stream.write(bytes);
        stream.writeInt((int) crc.getValue());
    }

    private static String id(int kind, int index) {
        return new UUID(0x4b48_0000_0000_4000L + kind, 0x8000_0000_0000_0000L + index).toString();
    }

    private static void requireIndex(int index, int size) {
        if (index < 0 || index >= size) throw new IllegalArgumentException("Outside synthetic recipe");
    }
}
