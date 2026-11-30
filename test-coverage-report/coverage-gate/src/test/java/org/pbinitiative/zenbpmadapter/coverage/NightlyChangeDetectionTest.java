/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import io.vanillabp.integration.test.utils.CoverageGate;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What decides whether a job of the nightly runs is code which nothing else runs before GitHub
 * does: <code>bin/what-the-nightly-builds-on.sh</code>, which reads the inputs and builds every job's
 * key, and the step <code>decide</code> of the job <code>what-changed</code> in
 * <code>.github/workflows/nightly.yaml</code>. This test runs both, the script against stand-ins for
 * curl and git which answer as the snapshot repository, the registry and the blueprints' repository
 * would, and the step's bash as the workflow holds it. It holds them to what the README's section
 * "What CI runs" says: which inputs every job builds on, that VanillaBP's newest snapshot is the
 * highest snapshot version of the platform the repository lists together with the
 * <code>spi-for-java</code> that snapshot was built with, that a snapshot which is not newer than
 * the root POM's VanillaBP is no input to build against, that reading it takes a limited time, that a key holds for one week beginning on
 * Sunday, that an input which cannot be read runs its jobs, that a job runs only where its inputs
 * are new, and that the run of Sunday, a pull request and a person's start run every job.
 */
@ExtendWith(SuppressOutputExtension.class)
class NightlyChangeDetectionTest {

    private static final Path ROOT = CoverageGate.repositoryRoot("coverage.repository.root");

    private static final String WORKFLOW = ".github/workflows/nightly.yaml";

    private static final List<String> JOBS = List.of("pinned-engine", "latest-engine", "latest-vanillabp",
            "native-image",
            "blueprints");

    /** The jobs which build on VanillaBP's newest snapshot: the job against it, and the blueprints. */
    private static final Set<String> JOBS_ON_THE_NEWEST_SNAPSHOT = Set.of("latest-vanillabp", "blueprints");

    private static final String COMMIT = "3fbb73420be504177df9b48748dd6e2c20bf4242";

    /** The newest upload of the platform's snapshots. */
    private static final String SNAPSHOT = "20261022.153345-23";

    /** The snapshot versions of the platform the repository lists, the newest neither first nor last. */
    private static final String SNAPSHOT_VERSIONS = "2.0.0-SNAPSHOT 2.0.10-SNAPSHOT 2.0.9-SNAPSHOT";

    private static final String NEWEST_SNAPSHOT_VERSION = "2.0.10-SNAPSHOT";

    /**
     * The <code>spi-for-java</code> the POM of the platform's newest snapshot names, and its newest
     * upload. Both differ from the platform's, so a script which mixed the two up is seen.
     */
    private static final String SPI_FOR_JAVA_OF_THE_PLATFORM = "2.0.7-SNAPSHOT";

    private static final String SPI_FOR_JAVA_SNAPSHOT = "20261021.101112-7";

    private static final String NEWEST_SNAPSHOT = "adapter-platform-integration 2.0.10-%s, spi-for-java 2.0.7-%s"
            .formatted(SNAPSHOT, SPI_FOR_JAVA_SNAPSHOT);

    private static final String DIGEST = "sha256:a5bcf1e0b203d47bcfe1a633c07647bd50531e439ab5c27661a5098bc624b2cb";

    private static final String BLUEPRINTS = "7acfef0827cbd7d88022aef40a9bfcf7bf7eef9d";

    private static final Pattern VANILLABP_ARTIFACT = Pattern.compile(
            "<groupId>io\\.vanillabp</groupId>\\s*<artifactId>([^<]+)</artifactId>");

    private static final Pattern BLUEPRINTS_REPOSITORY = Pattern.compile("(?m)^REPOSITORY=(.+)$");

    /**
     * The time of a run of Monday, and its week as <code>date -u +%Y-%U</code> names it: weeks begin
     * on Sunday. The times of the tests are the schedule's, in UTC.
     */
    private static final String TODAY = "2026-10-26 02:37 UTC";

    private static final String WEEK = "2026-43";

    /** The schedule of the runs from Monday to Saturday. */
    private static final String WEEKDAY = "37 2 * * 1-6";

    @TempDir
    private Path temporary;

    private Path adapter;

    @BeforeEach
    void copyTheScriptAndWriteTheStandIns() {
        adapter = temporary.resolve("adapter");
        for (final var file : List.of("bin/what-the-nightly-builds-on.sh", "bin/build-blueprints-on-zenbpm.sh",
                "pom.xml")) {
            copy(ROOT.resolve(file), adapter.resolve(file));
        }
        writeStandIns();
    }

    @Test
    @DisplayName("The script names every input and every job's key, and the same inputs give the same keys")
    void theScriptNamesEveryInputAndEveryKey() {
        final var outputs = inputs(Map.of());

        assertEquals(COMMIT, outputs.get("adapter"));
        final var named = new TreeSet<String>();
        for (final var artifact : outputs
                .get("vanillabp")
                .split(", ")) {
            assertTrue(artifact.matches("[a-z0-9-]+ [0-9]+\\.[0-9]+\\.[0-9]+(-%s)?".formatted(Pattern.quote(SNAPSHOT))),
                    () -> """
                            The script has to name '%s' by its release, or by the timestamp and build \
                            number of its newest snapshot, '%s'.""".formatted(artifact, SNAPSHOT));
            named.add(artifact.substring(0, artifact.indexOf(' ')));
        }
        assertEquals(artifactsOfTheRootPom(), named,
                "The script has to read every io.vanillabp artifact of the root POM.");
        assertEquals(NEWEST_SNAPSHOT, outputs.get("vanillabp-latest"), """
                VanillaBP's newest snapshot is the highest snapshot version of the platform the \
                repository lists, whatever its metadata names as 'latest', by the timestamp and build \
                number of its newest upload, and the spi-for-java the POM of that upload names, by \
                its own newest upload.""");
        assertEquals(NEWEST_SNAPSHOT_VERSION, outputs.get("adapter-platform-latest"));
        assertEquals(SPI_FOR_JAVA_OF_THE_PLATFORM, outputs.get("spi-for-java-latest"));
        assertEquals(DIGEST, outputs.get("engine"));
        assertEquals(BLUEPRINTS, outputs.get("blueprints"));
        assertEquals(WEEK, outputs.get("week"));
        for (final var job : JOBS) {
            assertTrue(outputs
                    .get(job
                            + "-key")
                    .matches("nightly-%s-[0-9a-f]{64}".formatted(job)),
                    () -> "The key of '%s' is '%s'."
                            .formatted(job, outputs.get(job
                                    + "-key")));
        }
        assertEquals(keys(outputs), keys(inputs(Map.of())), "The same inputs have to give the same keys.");
    }

    /**
     * A key which held from one week into the next would let a build of Sunday, which runs every
     * job, fail against inputs an earlier night passed with: it saves nothing, the earlier key stays,
     * Monday skips the job, and GitHub reports the skipped job as passed.
     */
    @Test
    @DisplayName("A key holds from Sunday to Saturday, and every job gets a new one on Sunday")
    void aKeyHoldsForOneWeekBeginningOnSunday() {
        final var sunday = keys(inputs(Map.of("TODAY", "2026-10-25 02:37 UTC")));

        assertEquals(sunday, keys(inputs(Map.of())), "Monday is in the week of the Sunday before it.");
        assertEquals(sunday, keys(inputs(Map.of("TODAY", "2026-10-31 02:37 UTC"))), "Saturday is in the week as well.");
        assertEquals(Set.copyOf(JOBS), changed(keys(inputs(Map.of("TODAY", "2026-10-24 02:37 UTC"))), sunday),
                "Every job gets a new key on Sunday.");
        assertEquals(Set.copyOf(JOBS), changed(sunday, keys(inputs(Map.of("TODAY", "2026-11-01 02:37 UTC")))),
                "Every job gets a new key on the next Sunday.");
    }

    @Test
    @DisplayName("A release of VanillaBP is named by itself, without asking the snapshot repository")
    void aReleaseIsNamedByItself() {
        writeARootPomNaming("2.0.0");

        final var outputs = inputs(Map.of("SNAPSHOT", ""));

        assertEquals("spi-for-java 2.0.0, test-utils 2.0.1", outputs.get("vanillabp"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, empty(outputs), """
                A release never changes, so the jobs which build on it alone have their keys also \
                where the snapshot repository does not answer.""");
    }

    /**
     * The <code>latest</code> of the repository's metadata named <code>2.0.0-SNAPSHOT</code> while
     * <code>2.0.1-SNAPSHOT</code> was there, and a list sorted as text puts <code>2.0.10</code>
     * before <code>2.0.9</code>.
     */
    @Test
    @DisplayName("A new snapshot version of the platform is the newest one, and changes the keys of latest-vanillabp and blueprints only")
    void aNewSnapshotVersionIsTheNewestOne() {
        final var before = inputs(Map.of());
        final var after = inputs(Map.of("SNAPSHOT_VERSIONS", "2.1.0-SNAPSHOT %s".formatted(SNAPSHOT_VERSIONS)));

        assertEquals("2.1.0-SNAPSHOT", after.get("adapter-platform-latest"));
        assertEquals(SPI_FOR_JAVA_OF_THE_PLATFORM, after.get("spi-for-java-latest"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, changed(keys(before), keys(after)),
                "Only 'latest-vanillabp' and 'blueprints' build on VanillaBP's newest snapshot.");
    }

    /**
     * VanillaBP's platform is built with the <code>spi-for-java</code> its own POM names. The newest
     * snapshot of <code>spi-for-java</code> taken on its own may be one the platform does not build
     * with yet, and a build of that pair could fail for something no release of VanillaBP holds.
     */
    @Test
    @DisplayName("The spi-for-java of the newest snapshot is the one the platform's POM names, a release by itself and a snapshot by its upload")
    void theSpiForJavaIsTheOneThePlatformWasBuiltWith() {
        final var before = inputs(Map.of());

        final var release = inputs(Map.of("SPI_FOR_JAVA_OF_THE_PLATFORM", "2.0.6", "UNREADABLE", "spi-for-java"));
        assertEquals("adapter-platform-integration 2.0.10-%s, spi-for-java 2.0.6".formatted(SNAPSHOT), release.get(
                "vanillabp-latest"), "A release of spi-for-java is named by itself, and nothing is asked about it.");
        assertEquals("2.0.6", release.get("spi-for-java-latest"));
        assertEquals(NEWEST_SNAPSHOT_VERSION, release.get("adapter-platform-latest"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, changed(keys(before), keys(release)));

        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, changed(keys(before), keys(inputs(Map.of("SPI_FOR_JAVA_SNAPSHOT",
                "20261027.040506-8")))), """
                        A new upload of the spi-for-java snapshot the platform is built with is a new \
                        VanillaBP, also where the platform itself was not uploaded again.""");
    }

    /**
     * Right after the root POM moved to a release, VanillaBP's main may not have published its next
     * snapshot yet. The newest snapshot is then the one the release was made from. A build against
     * it would test a step back and report it as what VanillaBP changes next.
     */
    @Test
    @DisplayName("A newest snapshot which is not newer than the root POM's VanillaBP is none to build against, and no input is unread")
    void aSnapshotBehindTheRootPomIsNoneToBuildAgainst() {
        for (final var listed : List.of("2.0.0-SNAPSHOT", "1.9.9-SNAPSHOT 2.0.0-SNAPSHOT")) {
            final var behind = inputs(Map.of("SNAPSHOT_VERSIONS", listed));
            assertEquals("none-newer", behind.get("vanillabp-latest"), () -> """
                    The root POM names the release 2.0.0, and the repository lists '%s'."""
                    .formatted(listed));
            assertEquals("", behind.get("adapter-platform-latest"));
            assertEquals("", behind.get("spi-for-java-latest"));
            assertEquals(Set.of(), empty(behind), """
                    Nothing is unread, so every job has its key; 'latest-vanillabp' then ends without \
                    a build.""");
        }

        writeTheRootPomOnThePlatform("2.0.10");
        assertEquals("none-newer", inputs(Map.of()).get("vanillabp-latest"),
                "The snapshot a release was made from is older than the release.");

        writeTheRootPomOnThePlatform("2.0.11-SNAPSHOT");
        assertEquals("none-newer", inputs(Map.of()).get("vanillabp-latest"));

        writeTheRootPomOnThePlatform(NEWEST_SNAPSHOT_VERSION);
        assertEquals(NEWEST_SNAPSHOT, inputs(Map.of()).get("vanillabp-latest"),
                "Where the root POM names the newest snapshot itself, that snapshot is the one to build against.");

        writeTheRootPomOnThePlatform("2.0.9");
        assertEquals(NEWEST_SNAPSHOT, inputs(Map.of()).get("vanillabp-latest"));
    }

    @Test
    @DisplayName("A changed input changes the keys of exactly the jobs which build on it")
    void aChangedInputChangesTheKeysOfItsJobs() {
        final var before = keys(inputs(Map.of()));

        assertEquals(Set.copyOf(JOBS), changed(before, keys(inputs(Map.of("COMMIT",
                "0000000000000000000000000000000000000001")))), "Every job builds on the adapter's commit.");
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, changed(before, keys(inputs(Map.of("SNAPSHOT",
                "20261027.010203-24")))), """
                        The root POM names a release of VanillaBP, so a new upload of a snapshot is new \
                        for 'latest-vanillabp', and for 'blueprints', which name their VanillaBP \
                        themselves.""");
        assertEquals(Set.of("latest-engine"), changed(before, keys(inputs(Map.of("DIGEST", "sha256:%s".formatted("1"
                .repeat(64)))))), "Only 'latest-engine' builds on the engine's newest build.");
        assertEquals(Set.of("blueprints"), changed(before, keys(inputs(Map.of("LS_REMOTE",
                "0000000000000000000000000000000000000002\trefs/heads/main")))),
                "Only 'blueprints' builds on the blueprints' main.");
    }

    @Test
    @DisplayName("Where the root POM names a snapshot of VanillaBP, a new upload of it changes the key of every job")
    void aSnapshotInTheRootPomIsAnInputOfEveryJob() {
        writeARootPomNaming("2.0.0-SNAPSHOT");
        final var before = inputs(Map.of());

        assertEquals("spi-for-java 2.0.0-%s, test-utils 2.0.1".formatted(SPI_FOR_JAVA_SNAPSHOT), before.get(
                "vanillabp"));
        assertEquals(Set.copyOf(JOBS), changed(keys(before), keys(inputs(Map.of("SPI_FOR_JAVA_SNAPSHOT",
                "20261027.010203-24")))), "Every job builds on a snapshot the root POM names.");
        assertEquals(Set.copyOf(JOBS), empty(inputs(Map.of("SNAPSHOT", ""))),
                "A snapshot of the root POM which cannot be read leaves every key empty.");
    }

    /**
     * The snapshot is the input of a job which may fail. Reading it happens in the job which decides
     * for every job, and that job has ten minutes. curl waits between its attempts as long as an
     * answer asks, so without a limit of its own a slow repository would cost the nightly its
     * required job.
     */
    @Test
    @DisplayName("A snapshot repository which does not answer costs only the time set for it, and leaves the newest snapshot unread")
    void aSlowSnapshotRepositoryCostsOnlyItsTime() {
        final var started = System.nanoTime();
        final var slow = inputs(Map.of("SLOW_SNAPSHOT_REPOSITORY", "yes", "LATEST_BUDGET_SECONDS", "2"));
        final var seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);

        assertEquals("unread", slow.get("vanillabp-latest"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, empty(slow));
        assertTrue(seconds < 20, () -> """
                The stand-in answers after 30 seconds, and the script may spend 2 on VanillaBP's \
                newest snapshot, but it took %d.""".formatted(seconds));
    }

    @Test
    @DisplayName("An input which cannot be read leaves the keys of exactly its jobs empty, and the script still ends with 0")
    void anUnreadInputLeavesTheKeysOfItsJobsEmpty() {
        final var unreadSnapshot = inputs(Map.of("SNAPSHOT", ""));
        assertEquals("unread", unreadSnapshot.get("vanillabp-latest"));
        assertEquals("", unreadSnapshot.get("adapter-platform-latest"));
        assertEquals("", unreadSnapshot.get("spi-for-java-latest"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, empty(unreadSnapshot),
                "Only 'latest-vanillabp' and 'blueprints' build on VanillaBP's newest snapshot.");

        for (final var unreadable : List.of(Map.of("UNREADABLE", "adapter-platform-integration"), Map.of(
                "UNREADABLE", "spi-for-java"), Map.of("SPI_FOR_JAVA_OF_THE_PLATFORM", ""))) {
            final var unreadHalf = inputs(unreadable);
            assertEquals("unread", unreadHalf.get("vanillabp-latest"), unreadable::toString);
            assertEquals("", unreadHalf.get("adapter-platform-latest"), () -> """
                    With %s one half of VanillaBP is unread. That leaves both versions empty, so the \
                    job builds against no half of VanillaBP.""".formatted(unreadable));
            assertEquals("", unreadHalf.get("spi-for-java-latest"), unreadable::toString);
            assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, empty(unreadHalf), unreadable::toString);
        }

        final var noSnapshotListed = inputs(Map.of("SNAPSHOT_VERSIONS", "2.0.0 2.0.1"));
        assertEquals("unread", noSnapshotListed.get("vanillabp-latest"));
        assertEquals(JOBS_ON_THE_NEWEST_SNAPSHOT, empty(noSnapshotListed),
                "A repository which lists no snapshot names no newest one.");

        final var unreadDigest = inputs(Map.of("DIGEST", ""));
        assertEquals("unread", unreadDigest.get("engine"));
        assertEquals(Set.of("latest-engine"), empty(unreadDigest), "Only 'latest-engine' builds on the engine.");

        final var noToken = inputs(Map.of("TOKEN", ""));
        assertEquals("unread", noToken.get("engine"));
        assertEquals(Set.of("latest-engine"), empty(noToken), "Without a token the registry names no digest.");

        final var unreadBlueprints = inputs(Map.of("LS_REMOTE", ""));
        assertEquals("unread", unreadBlueprints.get("blueprints"));
        assertEquals(Set.of("blueprints"), empty(unreadBlueprints), "Only 'blueprints' builds on the blueprints.");
    }

    @Test
    @DisplayName("From Monday to Saturday a job runs only where its key was not seen, and an unseen key runs its job")
    void aWeekdayRunsOnlyTheJobsWhoseInputsAreNew() {
        final var nothingNew = decide("schedule", WEEKDAY, Set.copyOf(JOBS));
        assertEquals(decisions("skip", "skip", "skip", "skip", "skip"), nothingNew.decisions());
        assertTrue(nothingNew
                .summary()
                .contains("no job runs, because nothing any of them builds on changed since its last run this week."),
                nothingNew.summary());
        assertTrue(nothingNew
                .summary()
                .contains("in the week `%s`".formatted(WEEK)), nothingNew.summary());
        assertTrue(nothingNew
                .summary()
                .contains("VanillaBP's newest snapshot `%s`".formatted(NEWEST_SNAPSHOT)), nothingNew.summary());

        final var newEngine = decide("schedule", WEEKDAY, Set.of("pinned-engine", "latest-vanillabp", "native-image",
                "blueprints"));
        assertEquals(decisions("skip", "run", "skip", "skip", "skip"), newEngine.decisions());
        assertTrue(newEngine
                .summary()
                .contains(
                        "running `latest-engine`; skipped, because nothing they build on changed since their last run this "
                                + "week: "
                                + "`pinned-engine`, `latest-vanillabp`, `native-image`, `blueprints`."),
                newEngine.summary());

        final var newSnapshot = decide("schedule", WEEKDAY, Set.of("pinned-engine", "latest-engine", "native-image"));
        assertEquals(decisions("skip", "skip", "run", "skip", "run"), newSnapshot.decisions());

        final var unread = decide("schedule", WEEKDAY, Set.of());
        assertEquals(decisions("run", "run", "run", "run", "run"), unread.decisions(), """
                A key which was not looked up, because an input could not be read, has to run its job.""");
    }

    @Test
    @DisplayName("The run of Sunday, a pull request and a person's start run every job, also where every key was seen")
    void sundayAPullRequestAndADispatchRunEveryJob() {
        final var sunday = String.valueOf(map(decidingStep().get("env"), "the env of 'decide'").get("EVERY_JOB_ON"));
        final var everyJob = decisions("run", "run", "run", "run", "run");

        final var ofSunday = decide("schedule", sunday, Set.copyOf(JOBS));
        assertEquals(everyJob, ofSunday.decisions());
        assertTrue(ofSunday
                .summary()
                .contains("every job runs, because this is the run of Sunday."), ofSunday.summary());

        final var ofAPullRequest = decide("pull_request", "", Set.copyOf(JOBS));
        assertEquals(everyJob, ofAPullRequest.decisions());
        assertTrue(ofAPullRequest
                .summary()
                .contains("every job runs, because a pull request started this run."), ofAPullRequest.summary());

        final var ofAPerson = decide("workflow_dispatch", "", Set.copyOf(JOBS));
        assertEquals(everyJob, ofAPerson.decisions());
        assertTrue(ofAPerson
                .summary()
                .contains("every job runs, because a person started this run."), ofAPerson.summary());
    }

    /**
     * The job runs also where 'what-changed' failed, and then nothing was handed on. A build without
     * the two versions would be the build of the release, recorded as a build against the snapshot.
     */
    @Test
    @DisplayName("The job against VanillaBP's newest snapshot builds where both versions were handed on, ends without a build where no snapshot is newer, and fails where nothing was handed on")
    void theJobAgainstTheNewestSnapshotBuildsOnlyWhereThereIsOne() {
        final var both = namingTheNewestSnapshot(NEWEST_SNAPSHOT, NEWEST_SNAPSHOT_VERSION,
                SPI_FOR_JAVA_OF_THE_PLATFORM);
        assertEquals(0, both.status(), both.output());
        assertEquals(Map.of("build", "yes"), lines(both.githubOutput()));

        final var noneNewer = namingTheNewestSnapshot("none-newer", "", "");
        assertEquals(0, noneNewer.status(), noneNewer.output());
        assertEquals(Map.of("build", "no"), lines(noneNewer.githubOutput()));

        for (final var handedOn : List.of(List.of("unread", "", ""), List.of("", "", ""), List.of(NEWEST_SNAPSHOT,
                NEWEST_SNAPSHOT_VERSION, ""), List.of(NEWEST_SNAPSHOT, "", SPI_FOR_JAVA_OF_THE_PLATFORM))) {
            final var nothing = namingTheNewestSnapshot(handedOn.get(0), handedOn.get(1), handedOn.get(2));
            assertNotEquals(0, nothing.status(), () -> "%s is nothing to build against: %s".formatted(handedOn,
                    nothing.output()));
            assertEquals(Map.of(), lines(nothing.githubOutput()), handedOn::toString);
            assertTrue(nothing
                    .output()
                    .contains("'what-changed' handed on no snapshot of VanillaBP"), nothing.output());
        }
    }

    /** The outputs of the script for the inputs the stand-ins answer, changed by <code>changes</code>. */
    private Map<String, String> inputs(final Map<String, String> changes) {
        final var environment = new HashMap<String, String>();
        environment.put("COMMIT", COMMIT);
        environment.put("SNAPSHOT", SNAPSHOT);
        environment.put("SNAPSHOT_VERSIONS", SNAPSHOT_VERSIONS);
        environment.put("SPI_FOR_JAVA_OF_THE_PLATFORM", SPI_FOR_JAVA_OF_THE_PLATFORM);
        environment.put("SPI_FOR_JAVA_SNAPSHOT", SPI_FOR_JAVA_SNAPSHOT);
        environment.put("SLOW_SNAPSHOT_REPOSITORY", "");
        environment.put("DIGEST", DIGEST);
        environment.put("TOKEN", "a-token");
        environment.put("LS_REMOTE", "%s\trefs/heads/main".formatted(BLUEPRINTS));
        environment.put("UNREADABLE", "");
        environment.put("TODAY", TODAY);
        // where it is still Saturday evening when it is Sunday morning in UTC, so a script which
        // read the day of the runner's time zone would fail; GitHub's runners are set to UTC
        environment.put("TZ", "America/New_York");
        environment.putAll(changes);
        final var run = run(List.of("bash", adapter
                .resolve("bin/what-the-nightly-builds-on.sh")
                .toString()), environment);
        assertEquals(0, run.status(), run.output());
        assertEquals(run
                .stdout()
                .strip(),
                run
                        .githubOutput()
                        .strip(),
                "The script has to write what it prints into the step's outputs as well.");
        return lines(run.githubOutput());
    }

    /** What the step 'decide' writes, for an event, its schedule and the jobs whose key was seen. */
    private Decision decide(
        final String event,
        final String schedule,
        final Set<String> seen
    ) {
        final var step = decidingStep();
        final var environment = new HashMap<String, String>();
        environment.put("EVENT", event);
        environment.put("SCHEDULE", schedule);
        environment.put("EVERY_JOB_ON", String.valueOf(map(step.get("env"), "the env of 'decide'").get(
                "EVERY_JOB_ON")));
        environment.put("ADAPTER", COMMIT);
        environment.put("VANILLABP", "spi-for-java 2.0.0");
        environment.put("VANILLABP_LATEST", NEWEST_SNAPSHOT);
        environment.put("ENGINE", DIGEST);
        environment.put("BLUEPRINTS", BLUEPRINTS);
        environment.put("WEEK", WEEK);
        for (final var job : JOBS) {
            environment.put("SEEN_%s".formatted(job
                    .replace('-', '_')
                    .toUpperCase()), seen.contains(job) ? "true" : "");
        }
        final var script = temporary.resolve("decide.sh");
        write(script, String.valueOf(step.get("run")));
        // the shell GitHub runs a step's 'run' with where the step names none
        final var run = run(List.of("bash", "-e", script.toString()), environment);
        assertEquals(0, run.status(), run.output());
        return new Decision(lines(run.githubOutput()), run.summary());
    }

    private static Map<String, String> decisions(
        final String pinnedEngine,
        final String latestEngine,
        final String latestVanillaBp,
        final String nativeImage,
        final String blueprints
    ) {
        return Map.of("pinned-engine", pinnedEngine, "latest-engine", latestEngine, "latest-vanillabp",
                latestVanillaBp, "native-image", nativeImage, "blueprints", blueprints);
    }

    /** The root POM of this repository with another version of VanillaBP's platform. */
    private void writeTheRootPomOnThePlatform(final String version) {
        try {
            final var pom = Files.readString(ROOT.resolve("pom.xml"));
            final var onThePlatform = pom.replaceAll("<adapter-platform\\.version>[^<]+</adapter-platform\\.version>",
                    "<adapter-platform.version>%s</adapter-platform.version>".formatted(version));
            assertNotEquals(pom, onThePlatform, "The root POM names no 'adapter-platform.version' any more.");
            write(adapter.resolve("pom.xml"), onThePlatform);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A root POM which names <code>spi-for-java</code> by a property of this version, and a release. */
    private void writeARootPomNaming(final String version) {
        write(adapter.resolve("pom.xml"), """
                <project>
                  <properties>
                    <spi-for-java.version>%s</spi-for-java.version>
                  </properties>
                  <dependencyManagement>
                    <dependencies>
                      <dependency>
                        <groupId>io.vanillabp</groupId>
                        <artifactId>spi-for-java</artifactId>
                        <version>${spi-for-java.version}</version>
                      </dependency>
                      <dependency>
                        <groupId>io.vanillabp</groupId>
                        <artifactId>test-utils</artifactId>
                        <version>2.0.1</version>
                      </dependency>
                    </dependencies>
                  </dependencyManagement>
                </project>
                """.formatted(version));
    }

    private static Map<String, String> keys(final Map<String, String> outputs) {
        final var keys = new LinkedHashMap<String, String>();
        for (final var job : JOBS) {
            keys.put(job, outputs.get(job
                    + "-key"));
        }
        return keys;
    }

    private static Set<String> changed(
        final Map<String, String> before,
        final Map<String, String> after
    ) {
        final var changed = new TreeSet<String>();
        for (final var job : JOBS) {
            assertNotEquals("", after.get(job), () -> "The key of '%s' is empty.".formatted(job));
            if (!before
                    .get(job)
                    .equals(after.get(job))) {
                changed.add(job);
            }
        }
        return changed;
    }

    private static Set<String> empty(final Map<String, String> outputs) {
        final var empty = new TreeSet<String>();
        for (final var job : JOBS) {
            if (outputs
                    .get(job
                            + "-key")
                    .isEmpty()) {
                empty.add(job);
            }
        }
        return empty;
    }

    /** The repository <code>bin/build-blueprints-on-zenbpm.sh</code> clones the blueprints from. */
    private static String blueprintsRepository() {
        try {
            final var repository = BLUEPRINTS_REPOSITORY
                    .matcher(Files.readString(ROOT.resolve("bin/build-blueprints-on-zenbpm.sh")));
            assertTrue(repository.find(), "bin/build-blueprints-on-zenbpm.sh names no REPOSITORY any more.");
            return repository.group(1);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Set<String> artifactsOfTheRootPom() {
        try {
            final var artifacts = new TreeSet<String>();
            VANILLABP_ARTIFACT
                    .matcher(Files.readString(ROOT.resolve("pom.xml")))
                    .results()
                    .forEach(artifact -> artifacts.add(artifact.group(1)));
            return artifacts;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lines <code>name=value</code> of a step's outputs. */
    private static Map<String, String> lines(final String outputs) {
        final var lines = new LinkedHashMap<String, String>();
        for (final var line : outputs.split("\n")) {
            final var equals = line.indexOf('=');
            if (equals > 0) {
                lines.put(line.substring(0, equals), line.substring(equals + 1));
            }
        }
        return lines;
    }

    private static Map<String, Object> decidingStep() {
        return step("what-changed", "decide");
    }

    private static Map<String, Object> step(
        final String name,
        final String id
    ) {
        try {
            final var workflow = map(new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(ROOT
                    .resolve(WORKFLOW))), WORKFLOW);
            final var job = map(map(workflow.get("jobs"), "jobs").get(name), "jobs.%s".formatted(name));
            for (final var step : (List<?>) job.get("steps")) {
                final var candidate = map(step, "a step of '%s'".formatted(name));
                if (id.equals(candidate.get("id"))) {
                    return candidate;
                }
            }
            throw new AssertionError("'%s' of '%s' has no step of the id '%s' any more."
                    .formatted(name, WORKFLOW, id));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What the step 'vanillabp' of 'latest-vanillabp' does with what 'what-changed' handed on. */
    private Run namingTheNewestSnapshot(
        final String latest,
        final String adapterPlatform,
        final String spiForJava
    ) {
        final var script = temporary.resolve("vanillabp.sh");
        write(script, String.valueOf(step("latest-vanillabp", "vanillabp").get("run")));
        return run(List.of("bash", "-e", script.toString()), Map.of("LATEST", latest, "ADAPTER_PLATFORM",
                adapterPlatform, "SPI_FOR_JAVA", spiForJava));
    }

    private Run run(
        final List<String> command,
        final Map<String, String> environment
    ) {
        try {
            final var output = Files.createTempFile(temporary, "output", ".txt");
            final var stdout = Files.createTempFile(temporary, "stdout", ".txt");
            final var githubOutput = Files.createTempFile(temporary, "github-output", ".txt");
            final var summary = Files.createTempFile(temporary, "summary", ".txt");
            final var builder = new ProcessBuilder(command)
                    .redirectError(output.toFile())
                    .redirectOutput(stdout.toFile());
            builder
                    .environment()
                    .putAll(environment);
            builder
                    .environment()
                    .put("PATH", "%s:%s".formatted(temporary.resolve("stand-ins"), System.getenv("PATH")));
            builder
                    .environment()
                    .put("STAND_INS", temporary
                            .resolve("stand-ins")
                            .toString());
            builder
                    .environment()
                    .put("ADAPTER", adapter.toString());
            builder
                    .environment()
                    .put("BLUEPRINTS_REPOSITORY", blueprintsRepository());
            builder
                    .environment()
                    .put("GITHUB_OUTPUT", githubOutput.toString());
            builder
                    .environment()
                    .put("GITHUB_STEP_SUMMARY", summary.toString());
            final var process = builder.start();
            if (!process.waitFor(1, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new AssertionError("%s did not end within a minute:%n%s".formatted(command, Files.readString(
                        output)));
            }
            return new Run(process.exitValue(), "%s%n%s".formatted(Files.readString(stdout),
                    Files.readString(output)), Files
                            .readString(stdout), Files.readString(githubOutput), Files.readString(summary));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final InterruptedException e) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new AssertionError(e);
        }
    }

    /**
     * The stand-ins: git names <code>ADAPTER</code> as the checkout and <code>COMMIT</code> as its
     * commit, and answers <code>ls-remote</code> of the main of the repository the blueprints are
     * cloned from with <code>LS_REMOTE</code>. curl answers for the snapshot repository: the metadata
     * of an artifact with the versions <code>SNAPSHOT_VERSIONS</code>, the first of them as its
     * <code>latest</code>; the metadata of a version with the upload <code>SNAPSHOT</code>, and with
     * <code>SPI_FOR_JAVA_SNAPSHOT</code> for <code>spi-for-java</code>; and the POM of the platform's
     * upload <code>SNAPSHOT</code> with the property <code>SPI_FOR_JAVA_OF_THE_PLATFORM</code>. It
     * answers none of these for the artifact <code>UNREADABLE</code> or where <code>SNAPSHOT</code>
     * is empty, and only after 30 seconds where <code>SLOW_SNAPSHOT_REPOSITORY</code> is set. It
     * answers the registry's token with <code>TOKEN</code> and the digest of the engine's tag with
     * <code>DIGEST</code>. An empty value is an answer of 4xx or 5xx, or a
     * repository which names nothing. date is the system's, asked about the time <code>TODAY</code>
     * instead of now, so the format the script asks for is the one tested.
     */
    private void writeStandIns() {
        final var standIns = temporary.resolve("stand-ins");
        write(standIns.resolve("git"),
                """
                        #!/usr/bin/env bash
                        [ "$1" != -C ] || shift 2
                        case "$*" in
                          "rev-parse --show-toplevel") echo "$ADAPTER" ;;
                          "rev-parse HEAD") echo "$COMMIT" ;;
                          "ls-remote $BLUEPRINTS_REPOSITORY refs/heads/main") [ -n "$LS_REMOTE" ] || exit 128; printf '%s\\n' "$LS_REMOTE" ;;
                          *) exit 3 ;;
                        esac
                        """);
        write(standIns.resolve("curl"),
                """
                        #!/usr/bin/env bash
                        url="${*: -1}"
                        case "$url" in
                          */io/vanillabp/*)
                            # exec: the sleep has to end with this stand-in, or it keeps the pipe open
                            [ -z "$SLOW_SNAPSHOT_REPOSITORY" ] || exec sleep 30
                            path="${url#*/io/vanillabp/}"
                            artifact="${path%%/*}"
                            [ -n "$SNAPSHOT" ] && [ "$artifact" != "$UNREADABLE" ] || exit 22
                            upload="$SNAPSHOT"
                            [ "$artifact" != spi-for-java ] || upload="$SPI_FOR_JAVA_SNAPSHOT"
                            case "$path" in
                              */*/maven-metadata.xml)
                                printf '<metadata><versioning><snapshot><timestamp>%s</timestamp><buildNumber>%s</buildNumber></snapshot></versioning></metadata>\\n' \\
                                  "${upload%-*}" "${upload##*-}" ;;
                              */maven-metadata.xml)
                                printf '<metadata><versioning><latest>%s</latest><versions>\\n' "${SNAPSHOT_VERSIONS%% *}"
                                printf '<version>%s</version>\\n' $SNAPSHOT_VERSIONS
                                printf '</versions></versioning></metadata>\\n' ;;
                              adapter-platform-integration/*-SNAPSHOT/*.pom)
                                version="$(basename "$(dirname "$path")")"
                                [ "$(basename "$path")" = "adapter-platform-integration-${version%-SNAPSHOT}-$SNAPSHOT.pom" ] || exit 22
                                printf '<project><version>%s</version><properties>\\n' "$version"
                                [ -z "$SPI_FOR_JAVA_OF_THE_PLATFORM" ] || printf '<spi-for-java.version>%s</spi-for-java.version>\\n' "$SPI_FOR_JAVA_OF_THE_PLATFORM"
                                printf '</properties></project>\\n' ;;
                              *) exit 22 ;;
                            esac ;;
                          https://ghcr.io/token*)
                            [ -n "$TOKEN" ] || exit 22
                            printf '{"token":"%s"}\\n' "$TOKEN" ;;
                          https://ghcr.io/v2/*)
                            [ -n "$TOKEN" ] && [ -n "$DIGEST" ] && [[ " $* " == *" --header Authorization: Bearer $TOKEN "* ]] || exit 22
                            printf 'HTTP/2 200\\r\\ncontent-type: application/vnd.oci.image.index.v1+json\\r\\ndocker-content-digest: %s\\r\\n\\r\\n' "$DIGEST" ;;
                          *) exit 6 ;;
                        esac
                        """);
        write(standIns.resolve("date"), """
                #!/usr/bin/env bash
                PATH=/usr/bin:/bin exec date --date "$TODAY" "$@"
                """);
        for (final var command : List.of("git", "curl", "date")) {
            standIns
                    .resolve(command)
                    .toFile()
                    .setExecutable(true);
        }
    }

    private static void copy(
        final Path from,
        final Path to
    ) {
        try {
            Files.createDirectories(to.getParent());
            Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(
        final Path file,
        final String content
    ) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(
        final Object value,
        final String where
    ) {
        assertTrue(value instanceof Map<?, ?>, () -> "'%s' of '%s' is no mapping but '%s'".formatted(where, WORKFLOW,
                value));
        return (Map<String, Object>) value;
    }

    /** What a script printed, wrote into the step's outputs and appended to the summary. */
    private record Run(
        int status,
        String output,
        String stdout,
        String githubOutput,
        String summary
    ) {
    }

    /** What the step 'decide' wrote: every job's decision and the summary line. */
    private record Decision(
        Map<String, String> decisions,
        String summary
    ) {
    }

}
