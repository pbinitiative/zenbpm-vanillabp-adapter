/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.coverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.vanillabp.integration.test.utils.CoverageGate;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * <code>bin/release.sh</code> runs the steps of <code>.github/workflows/release.yaml</code>, and
 * nothing runs its refusals before the first tag is pushed, which is the one run that must not get
 * them wrong. This test runs each command against stand-ins for git, curl, the GitHub CLI and Maven,
 * which answer as GitHub, the engine's registry, Maven Central and a build would, and holds the
 * script to what the README's section "Releasing" says: which tag releases which version, that a
 * release refuses a version the documents do not name, a commit which is not on <code>main</code>, an
 * environment which asks for no approval, an engine pin which is no engine release, a tag without notes and a POM naming a snapshot, that
 * the build stages exactly the published files, that the bundle carries them unchanged with
 * signatures and checksums which fit, and what the upload makes of every answer of Maven Central.
 * The signatures are made and checked by gpg itself, with keys which live as long as a test.
 */
@ExtendWith(SuppressOutputExtension.class)
class ReleaseScriptTest {

    private static final Path ROOT = CoverageGate.repositoryRoot("coverage.repository.root");

    private static final String RELEASED_COMMIT = "9b8a0f02b02915b47f707b5b380e2a66a4a10e9e";

    private static final String RELEASED_DIGEST = "sha256:295ca2a270b747615aff5f7fee193224df418f8a7aa55e606cd47ee152c23157";

    private static final String RELEASED_IMAGE = "ghcr.io/pbinitiative/zenbpm@%s".formatted(RELEASED_DIGEST);

    private static final String COMMIT = "653615d8d1a8b81ca33eebc3e3a433b272bb8ffc";

    private static final String DEPLOYMENT = "28570f16-da32-4c14-bd2e-c1acc0782365";

    private static final Map<String, String> CENTRAL_TOKEN = Map.of("MAVEN_CENTRAL_USERNAME", "somebody",
            "MAVEN_CENTRAL_TOKEN", "a-secret");

    private static final String FIX = "as the README's section 'Supported engine version' says";

    @TempDir
    private Path temporary;

    private Path adapter;

    @BeforeEach
    void copyTheScriptsAndWriteTheStandIns() {
        adapter = temporary.resolve("adapter");
        for (final var script : List.of("bin/release.sh", "bin/published-artifacts.sh", "pom.xml")) {
            copy(ROOT.resolve(script), adapter.resolve(script));
        }
        writeStandIns();
    }

    @Test
    @DisplayName("A tag v<major>.<minor>.<patch> releases its version, and no tag the one the documents name")
    void theVersionIsTheTagWithoutItsV() {
        assertEquals(new Run(0, "2.0.0\n"), release(Map.of(), "version", "v2.0.0"));
        assertEquals(new Run(0, "12.30.4\n"), release(Map.of(), "version", "v12.30.4"));

        write(adapter.resolve("pom.xml"),
                "<project>\n  <properties>\n    <revision>3.0.1-SNAPSHOT</revision>\n    <released.version>3.1.0</released.version>\n  </properties>\n</project>\n");
        assertEquals(new Run(0, "3.1.0\n"), release(Map.of(), "version"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2.0.0", "v2.0", "v2.0.0-rc1", "v2.0.0-SNAPSHOT", "vnext", "v2.0.0.1"
    })
    @DisplayName("A tag of another form releases nothing")
    void aTagOfAnotherFormIsRefused(final String tag) {
        final var run = release(Map.of(), "version", tag);

        assertEquals(1, run.status(), run.output());
        assertTrue(run
                .output()
                .contains("A release tag reads v<major>.<minor>.<patch>, for example v2.0.0, but this one is '%s'."
                        .formatted(tag)),
                run.output());
    }

    @Test
    @DisplayName("A commit of main is released as the version the documents name")
    void aCommitOfMainIsReleasedAsTheVersionOfTheDocuments() {
        final var released = releasedVersion();
        for (final var status : List.of("identical", "behind")) {
            assertEquals(
                    new Run(0, "The documents name %s as the release, and the commit %s is on main.\n".formatted(
                            released,
                            COMMIT)),
                    release(Map.of("COMPARED", status), "source", released));
        }
        assertEquals("api repos/pbinitiative/zenbpm-vanillabp-adapter/compare/main...%s".formatted(COMMIT),
                calls("gh").getFirst());
    }

    @Test
    @DisplayName("A commit which is not on main, or which GitHub does not know, is refused")
    void aCommitWhichIsNotOnMainIsRefused() {
        for (final var status : List.of("ahead", "diverged", "")) {
            assertRefused(release(Map.of("COMPARED", status), "source", releasedVersion()),
                    "The commit %s is not on main".formatted(COMMIT));
        }
    }

    @Test
    @DisplayName("Where GitHub gives no answer about the commit or the tag, the refusal blames neither")
    void anAnswerWhichIsMissingBlamesNothing() {
        final var failure = Map.of("GH_FAILS", "gh: API rate limit exceeded (HTTP 403)");

        for (final var run : List.of(release(failure, "source", releasedVersion()), release(failure, "notes", "v2.0.0",
                temporary
                        .resolve("notes.md")
                        .toString()),
                release(failure, "approval"))) {
            assertRefused(run, "Nothing is wrong with the tag: run the job again.");
            assertTrue(run
                    .output()
                    .contains("API rate limit exceeded"), run.output());
        }
    }

    @Test
    @DisplayName("An environment with a reviewer, no way past it and tags only is accepted")
    void anEnvironmentWhichAsksForAnApprovalIsAccepted() {
        assertEquals(new Run(0, "A release waits for the approval of a reviewer of the environment 'release'.\n"),
                release(Map.of("ENVIRONMENT", "3 false true"), "approval"));
        assertEquals(List.of("api repos/pbinitiative/zenbpm-vanillabp-adapter/environments/release",
                "api repos/pbinitiative/zenbpm-vanillabp-adapter/environments/release/deployment-branch-policies?per_page=100"),
                calls("gh"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "'' | tag v* | This repository has no environment 'release'. GitHub would create it without any rule", //
            "0 false true | tag v* | names no required reviewer", //
            "1 true true | tag v* | lets an administrator publish a release past its reviewers", //
            "1 false false | tag v* | It is open to: every branch and tag.", //
            "1 false true | branch main, tag v* | It is open to: branch main, tag v*.", //
            "1 false true | tag * | It is open to: tag *.", //
            "1 false true | tag v* and more | It is open to: tag v* and more.", //
            "1 false true | none | It is open to: nothing."
    })
    @DisplayName("An environment which lets a release through without an approval, or is open to more than the tags v*, is refused")
    void anEnvironmentWhichAsksForNoApprovalIsRefused(
        final String environment,
        final String openTo,
        final String expected
    ) {
        assertRefused(release(Map.of("ENVIRONMENT", environment, "OPEN_TO", openTo), "approval"), expected);
    }

    @Test
    @DisplayName("A version other than the one the documents name is refused")
    void aVersionTheDocumentsDoNotNameIsRefused() {
        assertRefused(release(Map.of("COMPARED", "identical"), "source", "99.0.0"),
                "tell an application to take the release '%s', but this release would be '99.0.0'. Set 'released.version'"
                        .formatted(releasedVersion()));
        assertEquals(List.of(), calls("gh"));
    }

    @Test
    @DisplayName("A pin on a build of the engine's main is refused, with the keys and the fix, also in the summary")
    void aPinOnTheEnginesMainIsRefused() throws IOException {
        // the root POM as it stands, without the release a re-pin writes into it, so this test
        // holds before and after the first re-pin
        final var pom = adapter.resolve("pom.xml");
        write(pom, Files
                .readString(pom)
                .replaceAll("\\s*<zenbpm\\.version>[^<]*</zenbpm\\.version>", ""));
        final var summary = temporary.resolve("summary.md");
        final var run = release(Map.of("GITHUB_STEP_SUMMARY", summary.toString()), "engine");

        assertEquals(1, run.status(), run.output());
        for (final var expected : List.of("The engine pin is no engine release", "names no 'zenbpm.version'",
                "'zenbpm.commit' %s".formatted(System.getProperty("zenbpm.commit")),
                "'zenbpm.image' %s".formatted(System
                        .getProperty("zenbpm.image")),
                FIX)) {
            assertTrue(run
                    .output()
                    .contains(expected), () -> "'%s' is missing from: %s".formatted(expected, run.output()));
        }
        assertTrue(Files
                .readString(summary)
                .contains("The engine pin is no engine release"), "the refusal is written into the job's summary");
        assertEquals(List.of(), calls("git"), "nothing is asked of GitHub where no release is named");
    }

    @Test
    @DisplayName("An engine release is accepted where the commit is the tag's and the image the digest of the tag's image")
    void anEngineReleaseIsAccepted() {
        pinEngine("v1.9.0", RELEASED_COMMIT, RELEASED_IMAGE);

        final var run = release(Map.of("LS_REMOTE", "%s\trefs/tags/v1.9.0".formatted(RELEASED_COMMIT)), "engine");

        assertEquals(new Run(0, "The engine pin is the engine release v1.9.0: commit %s, image %s.\n".formatted(
                RELEASED_COMMIT, RELEASED_IMAGE)), run);
        assertEquals(
                List.of("ls-remote https://github.com/pbinitiative/zenbpm.git refs/tags/v1.9.0 refs/tags/v1.9.0^{}"),
                calls("git"));
        assertTrue(calls("curl")
                .getLast()
                .endsWith("https://ghcr.io/v2/pbinitiative/zenbpm/manifests/v1.9.0"), () -> calls("curl").toString());
    }

    @Test
    @DisplayName("Of an annotated tag of the engine, the commit it points at is compared")
    void theCommitOfAnAnnotatedTagIsCompared() {
        pinEngine("v1.9.0", RELEASED_COMMIT, RELEASED_IMAGE);

        final var run = release(Map.of("LS_REMOTE",
                "1111111111111111111111111111111111111111\trefs/tags/v1.9.0\n%s\trefs/tags/v1.9.0^{}"
                        .formatted(RELEASED_COMMIT)),
                "engine");

        assertEquals(0, run.status(), run.output());
    }

    @Test
    @DisplayName("A commit other than the one the engine's tag points at is refused")
    void anotherCommitIsRefused() {
        pinEngine("v1.9.0", "bdd795a399b6484d062d52ac90c0d0725cb0ad91", RELEASED_IMAGE);

        final var run = release(Map.of("LS_REMOTE", "%s\trefs/tags/v1.9.0".formatted(RELEASED_COMMIT)), "engine");

        assertRefused(run,
                "The engine's tag v1.9.0 points at commit %s, but 'zenbpm.commit' of the root pom.xml is 'bdd795a399b6484d062d52ac90c0d0725cb0ad91'."
                        .formatted(RELEASED_COMMIT));
    }

    @Test
    @DisplayName("An image other than the one the engine's tag names is refused")
    void anotherImageIsRefused() {
        final var image = "ghcr.io/pbinitiative/zenbpm@sha256:d7808e30821a7349e0f42476d8aaa21ff92fc752c0ccc432771764d307b87ed0";
        pinEngine("v1.9.0", RELEASED_COMMIT, image);

        final var run = release(Map.of("LS_REMOTE", "%s\trefs/tags/v1.9.0".formatted(RELEASED_COMMIT)), "engine");

        assertRefused(run,
                "The engine's image ghcr.io/pbinitiative/zenbpm:v1.9.0 is %s, but 'zenbpm.image' of the root pom.xml is '%s'."
                        .formatted(RELEASED_IMAGE, image));
    }

    @Test
    @DisplayName("A tag the engine does not have, or whose image the registry does not hold, is refused")
    void aMissingReleaseIsRefused() {
        pinEngine("v9.9.9", RELEASED_COMMIT, RELEASED_IMAGE);
        assertRefused(release(Map.of("LS_REMOTE", ""), "engine"), "The engine has no tag 'v9.9.9'");

        assertRefused(release(Map.of("LS_REMOTE", "%s\trefs/tags/v9.9.9".formatted(RELEASED_COMMIT), "DIGEST", ""),
                "engine"), "The engine's registry has no image ghcr.io/pbinitiative/zenbpm:v9.9.9.");
    }

    @Test
    @DisplayName("A pre-release of the engine is no engine release")
    void aPreReleaseIsRefused() {
        pinEngine("v1.9.0-rc2", RELEASED_COMMIT, RELEASED_IMAGE);

        assertRefused(release(Map.of(), "engine"),
                "'zenbpm.version' of the root pom.xml is 'v1.9.0-rc2', which names no engine release.");
        assertEquals(List.of(), calls("git"));
    }

    @Test
    @DisplayName("The notes are the message of the annotated tag, without its signature")
    void theNotesAreTheMessageOfTheTag() throws IOException {
        final var notes = temporary.resolve("notes.md");
        final var run = release(Map.of("TAG_OBJECT", "tag 0123abcd", "TAG_MESSAGE", """
                The first release.

                - every feature
                -----BEGIN PGP SIGNATURE-----
                abc
                -----END PGP SIGNATURE-----"""), "notes", "v2.0.0", notes.toString());

        assertEquals(0, run.status(), run.output());
        assertEquals("The first release.\n\n- every feature\n", Files.readString(notes));
        assertEquals(List.of("api repos/pbinitiative/zenbpm-vanillabp-adapter/git/ref/tags/v2.0.0",
                "api repos/pbinitiative/zenbpm-vanillabp-adapter/git/tags/0123abcd"), calls("gh"));
    }

    @Test
    @DisplayName("A tag which is missing, lightweight or without a message gives no notes and is refused")
    void aTagWithoutNotesIsRefused() {
        final var notes = temporary
                .resolve("notes.md")
                .toString();

        assertRefused(release(Map.of(), "notes", "v2.0.0", notes), "This repository has no tag 'v2.0.0' on GitHub");
        assertRefused(release(Map.of("TAG_OBJECT", "commit 0123abcd"), "notes", "v2.0.0", notes),
                "The tag 'v2.0.0' is a lightweight tag");
        assertRefused(release(Map.of("TAG_OBJECT", "tag 0123abcd", "TAG_MESSAGE", "  "), "notes", "v2.0.0", notes),
                "The message of the tag 'v2.0.0' is empty");
    }

    @Test
    @DisplayName("The build stages exactly the published files of the version, with every test, into a local directory")
    void theBuildStagesExactlyThePublishedFiles() {
        final var release = temporary.resolve("release");

        final var run = release(Map.of(), "stage", "2.0.0", release.toString());

        assertEquals(0, run.status(), run.output());
        assertTrue(run
                .output()
                .contains(
                        "    zenbpm-vanillabp-adapter-spring-boot/zenbpm-vanillabp-adapter-spring-boot-2.0.0-sources.jar"),
                run.output());
        final var build = calls("mvn").getFirst();
        for (final var argument : List.of(" -Drevision=2.0.0 ", " -Dmaven.install.skip=true ",
                " -DaltDeploymentRepository=github::file://%s/repository ".formatted(release), " deploy")) {
            assertTrue(build.contains(argument), () -> "'%s' is missing from the build: %s".formatted(argument, build));
        }
        assertFalse(build.matches(".*(skipTests|skipITs|maven\\.test\\.skip).*"), "the release runs every test");
    }

    @Test
    @DisplayName("A missing or an additional file of the staged release is refused")
    void anotherSetOfFilesIsRefused() {
        assertRefused(release(Map.of("MISSING", "zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0-sources.jar"),
                "stage", "2.0.0", temporary
                        .resolve("missing")
                        .toString()),
                "missing:    zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0-sources.jar");
        assertRefused(release(
                Map.of("EXTRA", "zenbpm-vanillabp-adapter-smoke-test/zenbpm-vanillabp-adapter-smoke-test-2.0.0.jar"),
                "stage", "2.0.0", temporary
                        .resolve("extra")
                        .toString()),
                "unexpected: zenbpm-vanillabp-adapter-smoke-test/zenbpm-vanillabp-adapter-smoke-test-2.0.0.jar");
    }

    @Test
    @DisplayName("A failed build stages nothing, and a version of another form or a used directory is not built")
    void aFailedOrRefusedBuildStagesNothing() {
        final var release = temporary.resolve("release");
        final var failed = release(Map.of("BUILD_FAILS", "yes"), "stage", "2.0.0", release.toString());
        assertEquals(1, failed.status(), failed.output());
        assertFalse(failed
                .output()
                .contains("Staged"), failed.output());

        assertRefused(release(Map.of(), "stage", "2.0", release.toString()),
                "A release version reads <major>.<minor>.<patch>");
        write(release.resolve("repository/left.txt"), "a former run");
        assertRefused(release(Map.of(), "stage", "2.0.0", release.toString()), "/repository is not empty");
        assertEquals(1, calls("mvn").size(), "only the first build ran");
    }

    @Test
    @DisplayName("A staged POM which names a snapshot is refused, naming it and the VanillaBP versions")
    void aSnapshotIsRefused() {
        final var release = stage();
        write(release.resolve(
                "repository/org/pbinitiative/zenbpm/zenbpm-vanillabp-adapter/2.0.0/zenbpm-vanillabp-adapter-2.0.0.pom"),
                """
                        <project>
                          <artifactId>zenbpm-vanillabp-adapter</artifactId>
                          <version>2.0.0</version>
                          <dependencies>
                            <dependency>
                              <groupId>io.vanillabp</groupId>
                              <artifactId>vanillabp-adapter-spi</artifactId>
                              <version>2.0.0-SNAPSHOT</version>
                            </dependency>
                          </dependencies>
                        </project>
                        """);

        final var run = release(Map.of(), "dependencies", release.toString());

        assertRefused(run, "    zenbpm-vanillabp-adapter-2.0.0.pom: vanillabp-adapter-spi 2.0.0-SNAPSHOT");
        assertTrue(run
                .output()
                .contains("Set 'spi-for-java.version' and 'adapter-platform.version' of the root pom.xml"),
                run.output());
    }

    @Test
    @DisplayName("A staged release which names releases only is accepted")
    void releasesOnlyAreAccepted() {
        final var run = release(Map.of(), "dependencies", stage().toString());

        assertEquals(new Run(0, "No POM of the release names a snapshot.\n"), run);
    }

    @Test
    @DisplayName("The rehearsal bundles with a throw-away key, finds every staged file signed and unchanged, and keeps no bundle")
    void theRehearsalChecksTheBundle() {
        final var release = stage();

        final var run = release(Map.of(), "rehearse", release.toString());

        assertEquals(0, run.status(), run.output());
        assertTrue(run
                .output()
                .endsWith("The bundle holds the 17 staged files unchanged, each signed and with its checksums.\n"),
                run.output());
        assertFalse(Files.exists(release.resolve("bundle.zip")),
                "a bundle signed with a throw-away key must not be handed to the job 'publish'");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "DROPPED | .jar.asc | missing:    zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0.jar.asc", //
            "CHANGED | .jar | The bundle changed zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0.jar.", //
            "CHANGED | .jar.asc | The signature of zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0.jar in the bundle does not fit", //
            "CHANGED | .jar.md5 | A checksum of zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0.jar in the bundle does not fit", //
            "CHANGED | .jar.sha1 | A checksum of zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-2.0.0.jar in the bundle does not fit"
    })
    @DisplayName("The rehearsal refuses a bundle which lacks a file, changed one, or holds a signature or checksum which does not fit")
    void theRehearsalRefusesABundleWhichDoesNotFit(
        final String damage,
        final String file,
        final String expected
    ) {
        // a release of the core alone, because signing every file takes most of the time of this test
        write(adapter.resolve("bin/published-artifacts.sh"), """
                #!/usr/bin/env bash
                {
                  for file in .jar -sources.jar -javadoc.jar .pom; do
                    echo "zenbpm-vanillabp-adapter/zenbpm-vanillabp-adapter-$1$file"
                  done
                  echo "zenbpm-vanillabp-adapter-parent/zenbpm-vanillabp-adapter-parent-$1.pom"
                } | sort
                """);
        assertRefused(release(Map.of(damage, "zenbpm-vanillabp-adapter-2.0.0%s".formatted(file)), "rehearse",
                stage().toString()), expected);
    }

    @Test
    @DisplayName("Without a key, with something which is no key, or without a staged release, nothing is bundled")
    void nothingIsBundledWithoutAKey() {
        final var release = stage();

        assertRefused(release(Map.of("MAVEN_GPG_PASSPHRASE", "x"), "bundle", release.toString()),
                "These variables are empty: MAVEN_GPG_PRIVATE_KEY. On GitHub they are secrets of the organisation");
        assertRefused(release(Map.of("MAVEN_GPG_PASSPHRASE", "x", "MAVEN_GPG_PRIVATE_KEY", "no key"), "bundle", release
                .toString()), "MAVEN_GPG_PRIVATE_KEY holds no key gpg can import");
        assertRefused(release(Map.of(), "bundle", temporary.toString()), "holds no staged release");
        assertFalse(Files.exists(release.resolve("bundle.zip")));
    }

    @Test
    @DisplayName("A staged release which lost a file on its way to the signing is not bundled")
    void anIncompleteReleaseIsNotBundled() throws IOException {
        final var release = stage();
        Files.delete(release.resolve(
                "repository/org/pbinitiative/zenbpm/zenbpm-vanillabp-adapter-quarkus/2.0.0/zenbpm-vanillabp-adapter-quarkus-2.0.0.jar"));

        for (final var command : List.of("bundle", "rehearse")) {
            assertRefused(release(Map.of("MAVEN_GPG_PASSPHRASE", "x", "MAVEN_GPG_PRIVATE_KEY", "y"), command, release
                    .toString()),
                    "missing:    zenbpm-vanillabp-adapter-quarkus/zenbpm-vanillabp-adapter-quarkus-2.0.0.jar");
        }
        assertFalse(Files.exists(release.resolve("bundle.zip")));
    }

    @Test
    @DisplayName("A wrong passphrase is refused, and no key is left behind, neither then nor after a rehearsal")
    void noKeyIsLeftBehind() throws IOException {
        // short, because the agent of gpg listens on a socket in it, whose path may have 107 characters
        final var workspace = Files.createTempDirectory("keys");
        final var release = stage();
        final var tmpdir = Map.of("TMPDIR", workspace.toString());
        try {
            assertEquals(0, release(tmpdir, "rehearse", release.toString()).status());
            assertEquals(List.of(), List.of(workspace
                    .toFile()
                    .list()), "a rehearsal leaves nothing behind");

            final var environment = new HashMap<>(tmpdir);
            environment.put("MAVEN_GPG_PRIVATE_KEY", secretKey("right"));
            environment.put("MAVEN_GPG_PASSPHRASE", "wrong");
            assertRefused(release(environment, "bundle", release.toString()),
                    "MAVEN_GPG_PASSPHRASE has to be the passphrase of the key in MAVEN_GPG_PRIVATE_KEY");
            assertEquals(List.of(), List.of(workspace
                    .toFile()
                    .list()), "a refused signature leaves no key behind");
        } finally {
            Files.delete(workspace);
        }
    }

    @Test
    @DisplayName("Where gpg cannot make the key of the rehearsal, the refusal says why")
    void aRehearsalWithoutAKeySaysWhy() {
        final var release = stage().toString();
        final var gpg = temporary.resolve("stand-ins/gpg");
        write(gpg, "#!/usr/bin/env bash\necho 'gpg: no entropy today' >&2\nexit 2\n");
        gpg
                .toFile()
                .setExecutable(true);

        assertRefused(release(Map.of(), "rehearse", release),
                "gpg could not make the throw-away key of the rehearsal: gpg: no entropy today");
    }

    @Test
    @DisplayName("The upload hands the bundle to Maven Central, which publishes it once it is valid, and waits until it is published")
    void theUploadWaitsUntilMavenCentralPublished() throws IOException {
        final var run = release(central("STATES", "PENDING VALIDATING none PUBLISHING PUBLISHED"), "upload",
                bundled().toString());

        assertEquals(0, run.status(), run.output());
        assertTrue(run
                .output()
                .endsWith("Maven Central published 2.0.0.\n"), run.output());
        final var calls = calls("curl");
        assertEquals(7, calls.size(), calls::toString);
        assertTrue(calls
                .getFirst()
                .endsWith(
                        "https://central.sonatype.com/api/v1/publisher/published?namespace=org.pbinitiative.zenbpm&name=zenbpm-vanillabp-adapter-parent&version=2.0.0"),
                calls::toString);
        assertTrue(calls
                .get(1)
                .endsWith(
                        "--form bundle=@%s;type=application/octet-stream https://central.sonatype.com/api/v1/publisher/upload?name=zenbpm-vanillabp-adapter-2.0.0&publishingType=AUTOMATIC"
                                .formatted(temporary.resolve("release/bundle.zip"))),
                calls::toString);
        assertTrue(calls
                .getLast()
                .endsWith("--request POST https://central.sonatype.com/api/v1/publisher/status?id=%s".formatted(
                        DEPLOYMENT)),
                calls::toString);
        assertEquals("header = \"Authorization: Bearer c29tZWJvZHk6YS1zZWNyZXQ=\"\n",
                Files.readString(temporary.resolve(
                        "stand-ins/curl.config")));
        assertFalse("%s%s".formatted(calls, run.output()).contains("c29tZWJvZHk6YS1zZWNyZXQ="),
                "the token is an argument of no process and stands in no log");
    }

    @Test
    @DisplayName("A version Maven Central holds already is not uploaded again, so the job can be run again")
    void aPublishedVersionIsNotUploadedAgain() {
        assertEquals(new Run(0, "Maven Central holds 2.0.0 already; nothing was uploaded.\n"),
                release(central("HELD", "{\"published\":true} 200"), "upload", bundled().toString()));
        assertEquals(1, calls("curl").size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "error 500", "{} 200", "lost"
    })
    @DisplayName("Where Maven Central does not say whether it holds the version, nothing is uploaded")
    void nothingIsUploadedWhereMavenCentralDoesNotAnswer(final String answer) {
        assertRefused(release(central("HELD", answer), "upload", bundled().toString()),
                "Maven Central did not say whether it holds 2.0.0 already, so nothing was uploaded");
        assertEquals(1, calls("curl").size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "lost", "gateway 502"
    })
    @DisplayName("An upload without an answer may have arrived, so the refusal sends the reader to the portal first")
    void anUploadWithoutAnAnswerMayHaveArrived(final String answer) {
        assertRefused(release(central("UPLOADED", answer), "upload", bundled().toString()),
                "may have taken it all the same. Look at https://central.sonatype.com/publishing/deployments before you run this job again");
    }

    @Test
    @DisplayName("A refused deployment ends the upload with the reasons Maven Central gives")
    void aRefusedDeploymentSaysWhy() {
        assertRefused(release(central("STATES", "VALIDATING FAILED"), "upload", bundled().toString()),
                "Maven Central refused the deployment %s and published nothing of it: {\"deploymentState\":\"FAILED\",\"errors\":{\"a\":[\"Javadocs must be provided\"]}}"
                        .formatted(DEPLOYMENT));
    }

    @Test
    @DisplayName("A refused token names the two secrets, and no answer but a deployment id is waited for")
    void aRefusedUploadIsNotWaitedFor() {
        final var release = bundled().toString();

        assertRefused(release(central("HELD", "Invalid auth 401"), "upload", release),
                "Maven Central answered 401: MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_TOKEN are no user token");
        assertRefused(release(central("UPLOADED", "Bad bundle 400"), "upload", release),
                "Maven Central did not take the upload of 2.0.0: Bad bundle");
        assertRefused(release(central("UPLOADED", "maintenance 200"), "upload", release),
                "Maven Central answered the upload of 2.0.0 with no deployment id but: maintenance");
        assertTrue(calls("curl")
                .stream()
                .noneMatch(call -> call.contains("/status")));
    }

    @Test
    @DisplayName("A token refused after the upload ends the wait at once and names the deployment, and any other refused look is made again")
    void aTokenRefusedAfterTheUploadEndsTheWait() {
        final var release = bundled().toString();

        assertEquals(0, release(central("STATES", "404 429 PUBLISHED"), "upload", release).status());

        final var looks = calls("curl").size();
        assertRefused(release(central("STATES", "401 PUBLISHED"), "upload", release),
                "Maven Central took the upload of 2.0.0, but refuses the token now, so nobody here sees how the deployment %s ends."
                        .formatted(DEPLOYMENT));
        assertEquals(looks + 3, calls("curl").size(), "the version, the upload and one look");
    }

    @Test
    @DisplayName("A deployment which is never published ends the upload and says where to follow it")
    void aDeploymentIsNotWaitedForWithoutAnEnd() {
        final var environment = central("STATES", "PUBLISHING");
        environment.put("CENTRAL_PATIENCE", "1");

        assertRefused(release(environment, "upload", bundled().toString()),
                "The deployment %s of 2.0.0 is still 'PUBLISHING'. Follow it at https://central.sonatype.com/publishing/deployments"
                        .formatted(DEPLOYMENT));
    }

    @Test
    @DisplayName("An upload without a token, a staged release or a bundle uploads nothing, and a command without its arguments is refused")
    void nothingIsUploadedWithoutABundle() {
        assertRefused(release(CENTRAL_TOKEN, "upload", temporary.toString()), "holds no staged release");
        final var release = stage().toString();
        assertRefused(release(CENTRAL_TOKEN, "upload", release), "holds no bundle.zip");
        assertRefused(release(Map.of("MAVEN_CENTRAL_USERNAME", "somebody"), "upload", release),
                "These variables are empty: MAVEN_CENTRAL_TOKEN.");
        assertEquals(List.of(), calls("curl"));

        for (final var command : List.of(List.of("stage", "2.0.0"), List.of("engine", "x"), List.of("publish"), List.of(
                "source"))) {
            final var arguments = new String[command.size()];
            final var run = release(Map.of(), command.toArray(arguments));
            assertEquals(2, run.status(), run.output());
            assertTrue(run
                    .output()
                    .contains("bin/release.sh stage <version> <dir>"), run.output());
        }
    }

    private void assertRefused(
        final Run run,
        final String expected
    ) {
        assertEquals(1, run.status(), run.output());
        assertTrue(run
                .output()
                .contains(expected), () -> "'%s' is missing from: %s".formatted(expected, run.output()));
    }

    /** A staged release of 2.0.0, as the stand-in of Maven builds it. */
    private Path stage() {
        final var release = temporary.resolve("release");
        final var run = release(Map.of(), "stage", "2.0.0", release.toString());
        assertEquals(0, run.status(), run.output());
        return release;
    }

    /** A staged release with a bundle, whose content the upload does not read. */
    private Path bundled() {
        final var release = stage();
        write(release.resolve("bundle.zip"), "a bundle");
        return release;
    }

    /** The armored export of a new signing key with the given passphrase. */
    private String secretKey(final String passphrase) throws IOException {
        final var home = Files.createTempDirectory("key");
        final var armored = temporary.resolve("key.asc");
        try {
            final var process = new ProcessBuilder("bash", "-c", """
                    set -e
                    chmod 700 "$0"
                    gpg="gpg --homedir $0 --batch --quiet --pinentry-mode loopback --passphrase $1"
                    $gpg --quick-generate-key 'A key of a test' default default 1d
                    $gpg --armor --export-secret-keys >"$2"
                    gpgconf --homedir "$0" --kill all
                    rm -rf "$0"
                    """, home.toString(), passphrase, armored.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(temporary
                            .resolve("key.log")
                            .toFile())
                    .start();
            assertTrue(process.waitFor(1, TimeUnit.MINUTES) && (process.exitValue() == 0), () -> "gpg made no key");
            return Files.readString(armored);
        } catch (final InterruptedException e) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new AssertionError(e);
        }
    }

    /** What an upload needs, and one more answer of Maven Central. */
    private static Map<String, String> central(
        final String answer,
        final String value
    ) {
        final var environment = new HashMap<>(CENTRAL_TOKEN);
        environment.put("CENTRAL_PAUSE", "0");
        environment.put(answer, value);
        return environment;
    }

    /** The release the root POM says the documents name. */
    private String releasedVersion() {
        try {
            final var released = Pattern
                    .compile("<released\\.version>([^<]+)</released\\.version>")
                    .matcher(Files.readString(ROOT.resolve("pom.xml")));
            assertTrue(released.find(), "the root POM names no 'released.version'");
            return released.group(1);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void pinEngine(
        final String version,
        final String commit,
        final String image
    ) {
        write(adapter.resolve("pom.xml"), """
                <project>
                  <properties>
                    <revision>2.0.0-SNAPSHOT</revision>
                    <zenbpm.version>%s</zenbpm.version>
                    <zenbpm.commit>%s</zenbpm.commit>
                    <zenbpm.image>%s</zenbpm.image>
                  </properties>
                </project>
                """.formatted(version, commit, image));
    }

    private Run release(
        final Map<String, String> environment,
        final String... arguments
    ) {
        final var command = new ArrayList<String>();
        command.add("bash");
        command.add(adapter
                .resolve("bin/release.sh")
                .toString());
        command.addAll(List.of(arguments));
        final var all = new HashMap<String, String>();
        all.put("PATH", "%s:%s".formatted(temporary.resolve("stand-ins"), System.getenv("PATH")));
        all.put("STAND_INS", temporary
                .resolve("stand-ins")
                .toString());
        all.put("ADAPTER", adapter.toString());
        all.put("DIGEST", RELEASED_DIGEST);
        all.putAll(environment);
        try {
            final var output = Files.createTempFile(temporary, "output", ".txt");
            final var builder = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(output.toFile());
            builder
                    .environment()
                    .remove("GITHUB_STEP_SUMMARY");
            builder
                    .environment()
                    .keySet()
                    .removeIf(name -> "GITHUB_REPOSITORY".equals(name) || name.startsWith("MAVEN_"));
            builder
                    .environment()
                    .putAll(all);
            final var process = builder.start();
            if (!process.waitFor(1, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new AssertionError("%s did not end within a minute:%n%s".formatted(command,
                        Files.readString(output)));
            }
            return new Run(process.exitValue(), Files.readString(output));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final InterruptedException e) {
            Thread
                    .currentThread()
                    .interrupt();
            throw new AssertionError(e);
        }
    }

    /** What a stand-in was called with, one line per call. */
    private List<String> calls(final String command) {
        final var calls = temporary.resolve("stand-ins/%s.calls".formatted(command));
        try {
            return Files.exists(calls) ? Files.readAllLines(calls) : List.of();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The stand-ins: git answers <code>ls-remote</code> with <code>LS_REMOTE</code> and names
     * {@link #COMMIT} as the commit checked out; curl answers the registry's token and the digest
     * <code>DIGEST</code> of a tag's image, and for Maven Central <code>HELD</code>, the answer and
     * the status where it is asked for the version, <code>UPLOADED</code>, the same for an upload,
     * <code>lost</code> for no answer, and one of
     * <code>STATES</code> for each look at the deployment, <code>none</code> for no answer and the
     * last one for every look after it, and a status such as <code>429</code> for a refused look; gh answers the tag's reference with <code>TAG_OBJECT</code>,
     * its message with <code>TAG_MESSAGE</code>, a comparison with <code>COMPARED</code> and the rules of
     * the environment, as GitHub's JSON which the script's own jq expression reads, with
     * <code>ENVIRONMENT</code>, the number of its reviewers, whether administrators pass and whether
     * it is restricted, and <code>OPEN_TO</code>, or everything with <code>GH_FAILS</code>; Maven
     * stages the published files of the version into the deploy directory a build names, leaving out
     * <code>MISSING</code> and adding <code>EXTRA</code>; zip packs as it does, after it left out
     * <code>DROPPED</code> and changed <code>CHANGED</code>.
     */
    private void writeStandIns() {
        final var standIns = temporary.resolve("stand-ins");
        write(standIns.resolve("git"), """
                #!/usr/bin/env bash
                echo "$*" >>"$STAND_INS/git.calls"
                case "$*" in
                  ls-remote*) [ -z "${LS_REMOTE:-}" ] || printf '%%s\\n' "$LS_REMOTE" ;;
                  "-C $ADAPTER rev-parse HEAD") echo %s ;;
                  *) exit 3 ;;
                esac
                """.formatted(COMMIT));
        write(standIns.resolve("curl"),
                """
                        #!/usr/bin/env bash
                        echo "$*" >>"$STAND_INS/curl.calls"
                        previous=""
                        for argument in "$@"; do
                          [ "$previous" != --config ] || cat "$argument" >"$STAND_INS/curl.config"
                          previous="$argument"
                        done
                        case " $* " in
                          *" https://central.sonatype.com/api/v1/publisher/published"*)
                            held="${HELD:-}"
                            [ -n "$held" ] || held='{"published":false} 200'
                            [ "$held" != lost ] || exit 28
                            printf '%s\\n%s' "${held% *}" "${held##* }" ;;
                          *" https://central.sonatype.com/api/v1/publisher/upload"*)
                            uploaded="${UPLOADED:-28570f16-da32-4c14-bd2e-c1acc0782365 201}"
                            [ "$uploaded" != lost ] || exit 28
                            printf '%s\\n%s' "${uploaded% *}" "${uploaded##* }" ;;
                          *" https://central.sonatype.com/api/v1/publisher/status"*)
                            read -ra states <<<"$STATES"
                            look="$(sed -n 'H; /\\/upload/h; ${x; p}' "$STAND_INS/curl.calls" | grep -c /status)"
                            state="${states[look - 1]:-${states[-1]}}"
                            [ "$state" != none ] || { echo 'curl: (28) timed out' >&2; exit 28; }
                            [[ ! "$state" =~ ^4[0-9][0-9]$ ]] || { printf 'refused\\n%s' "$state"; exit 0; }
                            errors=""
                            [ "$state" != FAILED ] || errors=',"errors":{"a":["Javadocs must be provided"]}'
                            printf '{"deploymentState":"%s"%s}\\n200' "$state" "$errors" ;;
                          *" --head "*)
                            [ -n "$DIGEST" ] || exit 22
                            printf 'HTTP/2 200\\r\\ncontent-type: application/vnd.oci.image.index.v1+json\\r\\ndocker-content-digest: %s\\r\\n\\r\\n' "$DIGEST" ;;
                          *) echo '{"token":"a-token"}' ;;
                        esac
                        """);
        write(standIns.resolve("gh"),
                """
                        #!/usr/bin/env bash
                        echo "$1 $2" >>"$STAND_INS/gh.calls"
                        if [ -n "${GH_FAILS:-}" ]; then echo "$GH_FAILS" >&2; exit 1; fi
                        case "$2" in
                          */git/ref/tags/*) [ -n "${TAG_OBJECT:-}" ] || { echo 'HTTP 404: Not Found' >&2; exit 1; }; echo "$TAG_OBJECT" ;;
                          */deployment-branch-policies*)
                            open_to="${OPEN_TO:-tag v*}"
                            hidden=0
                            if [[ "$open_to" == *" and more" ]]; then open_to="${open_to% and more}"; hidden=1; fi
                            jq -n --arg open_to "$open_to" --argjson hidden "$hidden" '
                              ($open_to | if . == "none" then [] else split(", ") | map(split(" ") | {type: .[0], name: .[1]}) end) as $policies |
                              {total_count: (($policies | length) + $hidden), branch_policies: $policies}' | jq -r "$4" ;;
                          */environments/*)
                            [ -n "${ENVIRONMENT:-}" ] || { echo 'HTTP 404: Not Found' >&2; exit 1; }
                            read -r reviewers bypass restricted <<<"$ENVIRONMENT"
                            jq -n --argjson reviewers "$reviewers" --argjson bypass "$bypass" --argjson restricted "$restricted" '
                              {can_admins_bypass: $bypass,
                               protection_rules: [{type: "branch_policy"}, (if $reviewers > 0 then {type: "required_reviewers", reviewers: [range($reviewers) | {type: "User"}]} else empty end)],
                               deployment_branch_policy: (if $restricted then {protected_branches: false, custom_branch_policies: true} else null end)}' | jq -r "$4" ;;
                          */compare/*) [ -n "${COMPARED:-}" ] || { echo 'HTTP 404: Not Found' >&2; exit 1; }; echo "$COMPARED" ;;
                          */git/tags/*) printf '%s\\n' "$TAG_MESSAGE" ;;
                          *) exit 3 ;;
                        esac
                        """);
        write(standIns.resolve("mvn"),
                """
                        #!/usr/bin/env bash
                        echo "$*" >>"$STAND_INS/mvn.calls"
                        for argument in "$@"; do
                          case "$argument" in
                            -Drevision=*) version="${argument#-Drevision=}" ;;
                            -DaltDeploymentRepository=github::file://*) staging="${argument#-DaltDeploymentRepository=github::file://}" ;;
                          esac
                        done
                        if [ -n "${staging:-}" ]; then
                          if [ -n "${BUILD_FAILS:-}" ]; then echo 'BUILD FAILURE'; exit 1; fi
                          { "$ADAPTER/bin/published-artifacts.sh" "$version"; [ -z "${EXTRA:-}" ] || echo "$EXTRA"; } |
                            while read -r published; do
                              [ "$published" != "${MISSING:-}" ] || continue
                              directory="$staging/org/pbinitiative/zenbpm/${published%%/*}/$version"
                              mkdir -p "$directory"
                              echo "the content of $published" >"$directory/${published#*/}"
                              echo checksum >"$directory/${published#*/}.sha1"
                              echo '<metadata/>' >"$directory/../maven-metadata.xml"
                            done
                          exit 0
                        fi
                        exit 3
                        """);
        write(standIns.resolve("zip"), """
                #!/usr/bin/env bash
                if [ -n "${DROPPED:-}" ]; then find . -name "$DROPPED" -delete; fi
                if [ -n "${CHANGED:-}" ]; then
                  while read -r file; do
                    case "$file" in
                      *.asc) cp "${file%.jar.asc}.pom.asc" "$file" ;;
                      *) echo 0 >"$file" ;;
                    esac
                  done < <(find . -name "$CHANGED")
                fi
                PATH="${PATH#"$STAND_INS:"}" exec zip "$@"
                """);
        for (final var command : List.of("git", "curl", "gh", "mvn", "zip")) {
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

    /** The status a command ended with and everything it printed. */
    private record Run(
        int status,
        String output
    ) {
    }

}
