# K48 disposable benchmark seed

`k48-disposable-v1` has one source of fixture data:
`app/src/androidTestDebug/java/com/kladde/app/benchmark/K48SeedRecipe.java`.
There are no checked-in media fixtures. The recipe generates PNG pixels and PCM
tone bytes locally and never reads real journal data, photos or recordings.

| Source fixture | Exact count |
|---|---:|
| Published posts, saved UTC days | 10,000 posts, 2,920 days |
| Repeated synthetic people and mention spans | 50 people, 200 mentions each |
| Long multilingual Unicode posts | 1,000 |
| Generated photo originals, generated encrypted derivatives | 1,000 each |
| Photos also linked to a different post | 250; one original per photo, no copy |
| Generated audio clips | 125 |
| Completed / failed / no transcript | 63 / 31 / 31 |
| Total published attachment links | 1,375 |

IDs for posts/people, saved local times, owner links by ordinal, transcript
distribution, and PNG/WAV bytes are deterministic. The JDK-only fixture smoke
runs the entire recipe twice, decodes all PNGs and checks the canonical digest
`9f3322f2c10b70498b7cc4a754e8e835d6430043e07c9d1ee149ced2656886df`.
It is not an Android test or a timing result.

From the repository root, with JDK 17 or a newer compiler targeting Java 17:

    out=$(mktemp -d)
    javac --release 17 -encoding UTF-8 -d "$out" \
      app/src/androidTestDebug/java/com/kladde/app/benchmark/K48SeedRecipe.java \
      tools/fixtures/K48SeedSmoke.java
    java -Djava.awt.headless=true -Xmx192m -cp "$out" com.kladde.app.benchmark.K48SeedSmoke

## Generate the Android fixture when explicitly leased

Only run on the separately authorized disposable API 37 emulator, using the
normal debug/instrumentation package and a fresh 6–12 character uppercase
alphanumeric case ID. Allow the verifier to record storage and exact hashes
before use. Do not run it on a user's journal or on shared/hardware profiles.

    adb -s <leased serial> shell am instrument -w \
      -e class com.kladde.app.benchmark.K48SeedDeviceTest#exportOrdinaryVerifiedBenchmarkSeed \
      -e kladdeK48Seed disposable -e kladdeK48Run <CASEID> \
      com.kladde.app.debug.test/androidx.test.runner.AndroidJUnitRunner

The test uses a fresh separate Room database, real encrypted media/import/link
operations, deterministic day/mention data and production search indexing.
It verifies the counts and sample decrypted thumbnail bytes before using the
shipped K42 writer and its normal verified read-back. On success it leaves
only the named encrypted synthetic archive `K48-SYNTH-<CASEID>.pgp` in that
disposable source's Downloads and reports its size/SHA as `K48_SEED`. Its
scratch vault is always cleaned locally. Failed/incomplete output is removed
only if it was created by that run. Use the known synthetic phrase from the
fixture source to restore normally through K44; never pass it via ADB or modify
an active journal's authentication.

Generate **one** archive and verify that same SHA for both exact versions in
every paired benchmark. Legitimate encryption and media-object IDs are random;
rerunning gives the same logical workload but a different ciphertext and media
IDs. Portable v1 preserves the photo originals (already thumbnail-sized local
images) and shared references, but intentionally omits derived-thumbnail cache
rows and failed transcripts. The isolated source test checks 1,000 real derived
thumbnails separately. The final run must record its actual restored target
thumbnail/cache state and keep prewarming identical and outside timed sections;
it must not label a cold restored target as containing those derivative rows.

This does not set up Macrobenchmark, enroll or bypass credentials, add app
diagnostics, or qualify any QA budget. After K45, the paired release-like
screen/Perfetto and physical-device screen-off work still owns those results.
