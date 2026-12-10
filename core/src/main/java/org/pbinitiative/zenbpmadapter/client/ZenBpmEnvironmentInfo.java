/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.client;

import java.util.Locale;
import java.util.ResourceBundle;
import java.util.regex.Pattern;

import org.pbinitiative.zenbpmadapter.client.api.EngineStatus;

import io.vanillabp.integration.spi.startup.StartupTopic;
import lombok.extern.slf4j.Slf4j;

/**
 * Says once per adapter id which engine the adapter reached: one INFO line with the addresses,
 * the client id, and the version and commit the engine reports in <code>GET /system/status</code>,
 * beside the engine this adapter was tested with.
 * <p>
 * Where the engine runs another commit, that is a finding: the adapter supports the engine it was
 * tested with and nothing newer, see decision 15 in the repository's DECISIONS.md. So it goes to
 * the platform's startup report as a warning about the infrastructure, scoped to the adapter id,
 * and so does an engine which does not say what it runs, as one built without the engine's build
 * scripts, which reports its commit as <code>unknown</code>. The INFO line stays in the log, because
 * which engine the adapter reached is a report about the adapter doing its work, which the startup
 * report leaves out, see decision 60 in the repository's DECISIONS.md. The findings name the release
 * the adapter was tested with, but only the commit is compared: an engine built from
 * <code>main</code> reports the version of the last release, the same for every build since.
 */
@Slf4j
public final class ZenBpmEnvironmentInfo {

    /**
     * What is taken for a commit: at least git's own shortest form of seven characters. The engine
     * reports twelve.
     */
    private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{7,40}");

    private static final Pattern RELEASE = Pattern.compile("v[0-9]+\\.[0-9]+\\.[0-9]+");

    private static final String BUNDLE = "META-INF/vanillabp/adapter-zenbpm";

    private static final String TESTED_COMMIT_KEY = "zenbpm.engine";

    private static final String TESTED_RELEASE_KEY = "zenbpm.engine.release";

    private ZenBpmEnvironmentInfo() {
    }

    /**
     * Asks the engine of an adapter id what it runs and says so, once per adapter id. Never throws
     * because the engine did not answer: that is a finding as well.
     *
     * @param factory The factory of the adapter id; one without clients is skipped
     * @param findings Where a commit the adapter was not tested with, or an engine which did not
     *            say its commit, is reported
     */
    public static void logOnce(
        final ZenBpmClientFactory factory,
        final ZenBpmFindings findings
    ) {
        if (!factory.isConfigured()) {
            return;
        }
        factory.logTheEnvironmentOnce(() -> log(factory, findings));
    }

    /**
     * The engine commit this build of the adapter was tested with, filtered into the adapter's
     * jar by the build.
     *
     * @return The full commit
     */
    static String testedCommit() {
        return fromTheBuild(TESTED_COMMIT_KEY);
    }

    /**
     * The engine this build of the adapter was tested with, as a reader of the log knows it.
     *
     * @return E.g. <code>ZenBPM v1.11.0 (commit b04e7d0f...)</code>
     */
    static String testedEngine() {
        return engineOf(fromTheBuild(TESTED_RELEASE_KEY), testedCommit());
    }

    /**
     * An engine, named by its release where it is one.
     *
     * @param release The release tag; anything else, as the key the build could not fill in while
     *            the pin is a build of the engine's main, names no release
     * @param commit The commit
     * @return The release with its commit, else the commit
     */
    static String engineOf(
        final String release,
        final String commit
    ) {
        return RELEASE
                .matcher(release)
                .matches() ? "ZenBPM %s (commit %s)".formatted(release, commit)
                        : "engine commit %s".formatted(
                                commit);
    }

    private static String fromTheBuild(final String key) {
        return ResourceBundle
                .getBundle(BUNDLE, Locale.ROOT)
                .getString(key);
    }

    private static EngineStatus log(
        final ZenBpmClientFactory factory,
        final ZenBpmFindings findings
    ) {
        final var adapterId = factory.getAdapterId();
        final var configuration = factory.configuration();
        final var testedEngine = testedEngine();
        final var scope = ZenBpmFindings.ofAdapter(adapterId);
        final EngineStatus status;
        try {
            status = factory
                    .rest()
                    .status();
        } catch (final RuntimeException e) {
            findings.warn(StartupTopic.INFRASTRUCTURE, scope,
                    """
                            The engine at %s did not say which version it runs: %s. So it is unknown whether it runs %s, \
                            which this adapter was tested with, and an engine this adapter was not tested with is \
                            not supported. Check that the engine answers GET /system/status; the next start asks again."""
                            .formatted(configuration.engineAddress(), ZenBpmErrors.withoutAdapterId(adapterId, e),
                                    testedEngine));
            return null;
        }
        log.info(
                "ZenBPM[{}]: engine at {}, job stream at {} with client id '{}': version {}, commit {}, node(s) {}; this adapter was tested with {}",
                adapterId, configuration.engineAddress(), configuration.grpcAddressInUse(), factory.clientId(), status
                        .version(),
                status.commit(), String.join(", ", status.nodes()), testedEngine);
        if (!saysItsCommit(status)) {
            findings.warn(StartupTopic.INFRASTRUCTURE, scope,
                    """
                            The engine reports version %s, but not which commit it was built from ('%s'), so this adapter \
                            cannot tell whether it is %s, which it was tested with. The version alone does not say it, \
                            because later builds of the engine report the version of the last release as well. An engine \
                            you built yourself, for example in an IDE, often reports no commit, and while you develop \
                            that is fine where you know what you built. Everywhere else run the engine's released \
                            image, which reports its commit."""
                            .formatted(status.version(), status.commit(), testedEngine));
        } else if (!isTested(status.commit())) {
            findings.warn(StartupTopic.INFRASTRUCTURE, scope,
                    """
                            The engine runs commit %s (it reports version %s), but this adapter was tested with %s, and an \
                            engine is supported only where it was tested. Run that engine, or an adapter release tested \
                            with this one."""
                            .formatted(status.commit(), status.version(), testedEngine));
        }
        return status;
    }

    // the engine shortens its commit, so the one it reports is a beginning of the tested one
    private static boolean isTested(final String reported) {
        return testedCommit()
                .toLowerCase(Locale.ROOT)
                .startsWith(reported.toLowerCase(Locale.ROOT));
    }

    private static boolean saysItsCommit(final EngineStatus status) {
        return (status.commit() != null) && COMMIT
                .matcher(status.commit())
                .matches();
    }

}
