package com.kladde.app.benchmark;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import javax.imageio.ImageIO;

public final class K48SeedSmoke {
    public static void main(String[] args) throws Exception {
        String first = validate();
        check(first.equals(validate()), "recipe changed between runs");
        check(first.equals("9f3322f2c10b70498b7cc4a754e8e835d6430043e07c9d1ee149ced2656886df"),
            "fixture digest changed; version this deliberate change");
        System.out.println("K48_SEED_SMOKE PASS recipe=" + K48SeedRecipe.VERSION
            + " digest=" + first + " posts=10000 days=2920 people=50 longUnicode=1000"
            + " imageOriginals=1000 thumbnails=1000 shared=250 clips=125 transcriptsComplete=63"
            + " transcriptsFailed=31 transcriptsAbsent=31");
    }

    private static String validate() throws Exception {
        MessageDigest corpus = MessageDigest.getInstance("SHA-256");
        Set<String> ids = new HashSet<>();
        Set<String> days = new HashSet<>();
        int[] mentions = new int[K48SeedRecipe.PEOPLE];
        int longPosts = 0;
        add(corpus, K48SeedRecipe.VERSION);
        for (int i = 0; i < K48SeedRecipe.POSTS; i++) {
            var post = K48SeedRecipe.post(i);
            check(ids.add(post.id()), "duplicate post ID");
            days.add(post.day());
            check(Instant.ofEpochMilli(post.at()).atOffset(ZoneOffset.UTC).toLocalDate()
                .toString().equals(post.day()), "saved day");
            int person = i % K48SeedRecipe.PEOPLE;
            check(post.personId().equals(K48SeedRecipe.personId(person))
                && post.body().contains("@" + post.handle() + " "), "stable mention");
            mentions[person]++;
            if (post.longUnicode()) {
                check(post.body().length() > 500 && post.body().contains("👩🏽‍💻")
                    && post.body().contains("e\u0301"), "long Unicode");
                longPosts++;
            }
            add(corpus, post.id() + "\t" + post.day() + "\t" + post.minute() + "\t" + post.at() + "\t"
                + post.mood() + "\t" + post.personId() + "\t" + post.body() + "\n");
        }
        check(ids.size() == 10_000 && days.size() == 2_920 && longPosts == 1_000, "journal counts");
        for (int count : mentions) check(count == 200, "repeat person distribution");

        Set<String> photos = new HashSet<>();
        Set<String> thumbnails = new HashSet<>();
        Set<String> owners = new HashSet<>();
        MessageDigest media = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < K48SeedRecipe.PHOTOS; i++) {
            String primary = K48SeedRecipe.entryId(K48SeedRecipe.photoOwner(i));
            check(ids.contains(primary) && owners.add(primary), "photo owner");
            add(corpus, primary);
            if (i < K48SeedRecipe.SHARED_PHOTOS) {
                String secondary = K48SeedRecipe.entryId(K48SeedRecipe.sharedPhotoOwner(i));
                check(ids.contains(secondary) && owners.add(secondary), "shared source owner");
                add(corpus, secondary);
            }
            byte[] original = K48SeedRecipe.png(i, false);
            byte[] thumb = K48SeedRecipe.png(i, true);
            var originalImage = ImageIO.read(new ByteArrayInputStream(original));
            var thumbImage = ImageIO.read(new ByteArrayInputStream(thumb));
            check(originalImage.getWidth() == 96 && originalImage.getHeight() == 72, "encoded source dimensions");
            check(thumbImage.getWidth() == 48 && thumbImage.getHeight() == 36, "encoded thumbnail dimensions");
            check(photos.add(HexFormat.of().formatHex(media.digest(original))), "duplicate source bytes");
            check(thumbnails.add(HexFormat.of().formatHex(media.digest(thumb))), "duplicate thumbnail bytes");
            corpus.update(original);
            corpus.update(thumb);
        }
        check(photos.size() == 1_000 && thumbnails.size() == 1_000 && owners.size() == 1_250, "photo counts");

        int complete = 0, failed = 0, absent = 0;
        for (int i = 0; i < K48SeedRecipe.CLIPS; i++) {
            String owner = K48SeedRecipe.entryId(K48SeedRecipe.clipOwner(i));
            check(ids.contains(owner) && owners.add(owner), "audio owner");
            String state = K48SeedRecipe.transcriptState(i);
            switch (state) {
                case "complete" -> complete++;
                case "failed" -> failed++;
                case "" -> absent++;
                default -> throw new IllegalArgumentException("invalid transcript state");
            }
            byte[] wav = K48SeedRecipe.wave(i);
            var header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
            check(new String(wav, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                && header.getInt(24) == 8_000 && header.getInt(40) == 3_200 && wav.length == 3_244, "PCM header");
            add(corpus, owner + "\t" + state + "\t" + K48SeedRecipe.transcript(i));
            corpus.update(wav);
        }
        check(complete == 63 && failed == 31 && absent == 31 && owners.size() == 1_375, "audio counts");
        return HexFormat.of().formatHex(corpus.digest());
    }

    private static void add(MessageDigest digest, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
