/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.client;

import java.util.List;
import java.util.Optional;

import org.pbinitiative.zenbpmadapter.client.api.EngineStatus;

/**
 * The features of the engine which the deployment of this adapter relies on, and the refusal of
 * an engine which does not list them.
 * <p>
 * The adapter learns that a workflow started through an execution listener it writes on the start
 * events of the model. An engine which does not run that listener deploys the model all the same,
 * because it ignores extension elements it does not know, and every start would then go unreported
 * without a word. So the deployment of a workflow module first asks for the features the engine
 * listed in <code>GET /system/status</code> when its adapter id read the status at startup. It
 * refuses an engine which does not list them, which lists no features at all, or whose status
 * could not be read. The engine lists a feature only while every node of its cluster carries it,
 * so a cluster in the middle of an upgrade is refused as well. A feature list is not a version and
 * nothing switches on it: the features are required, see decision 71 in the repository's
 * DECISIONS.md.
 */
public final class ZenBpmEngineFeatures {

    /**
     * The engine runs an <code>end</code> execution listener on a start event of a process.
     */
    public static final String START_EVENT_END_LISTENER = "executionListener.startEventEnd";

    /**
     * Every feature the deployment requires.
     */
    public static final List<String> REQUIRED = List.of(START_EVENT_END_LISTENER);

    private ZenBpmEngineFeatures() {
    }

    /**
     * Refuses the deployment of a workflow module where the engine of its adapter id does not list
     * every required feature, or did not say which features it has.
     *
     * @param factory The factory of the adapter id, after {@link ZenBpmEnvironmentInfo} asked the
     *            engine
     * @throws IllegalStateException Naming the adapter id, the engine, the commits, what is missing
     *             and the fix
     */
    public static void requireThemOf(final ZenBpmClientFactory factory) {
        final var adapterId = factory.getAdapterId();
        final var status = factory.engineStatusAtStart();
        final var missing = whatIsMissing(status, factory.engineStatusFailureAtStart(), adapterId);
        if (missing.isEmpty()) {
            return;
        }
        final var testedCommit = ZenBpmEnvironmentInfo.testedCommit();
        final var reported = status
                .map(EngineStatus::commit)
                .map("reports commit %s"::formatted)
                .orElse("did not say which commit it runs");
        throw new IllegalStateException("""
                ZenBPM adapter '%s' does not deploy to the engine at %s (%s). The engine %s, and this \
                adapter was tested with engine commit %s. %s. The adapter learns that a workflow started \
                through an execution listener on the start events of the model, which an engine without \
                the feature '%s' ignores, so no start would be reported. Run an engine built from engine \
                commit %s or later, or an engine release which lists '%s' in the features of \
                GET /system/status; in a cluster, run that engine on every node."""
                .formatted(adapterId, factory
                        .configuration()
                        .engineAddress(), ZenBpmAdapterConfiguration.propertyKey(adapterId, "rest-address"), reported,
                        testedCommit, missing.get(), START_EVENT_END_LISTENER, testedCommit,
                        START_EVENT_END_LISTENER));
    }

    /**
     * What the engine lacks of the required features, in words which start a sentence.
     *
     * @param status What the engine reported at startup, empty where it did not answer
     * @param failure Why it did not answer, where it did not
     * @param adapterId The adapter id, which a failure's message names and the words leave out
     * @return What is missing, empty where the engine lists every required feature
     */
    static Optional<String> whatIsMissing(
        final Optional<EngineStatus> status,
        final Optional<RuntimeException> failure,
        final String adapterId
    ) {
        if (status.isEmpty()) {
            return Optional.of(failure
                    .map(e -> "Its GET /system/status could not be read at startup: %s".formatted(ZenBpmErrors
                            .withoutAdapterId(adapterId, e)))
                    .orElse("Its GET /system/status could not be read at startup"));
        }
        final var features = status
                .get()
                .features();
        if (features.isEmpty()) {
            return Optional.of(
                    "Its GET /system/status lists no features at all, as an engine older than the execution listeners answers");
        }
        final var missing = REQUIRED
                .stream()
                .filter(feature -> !features
                        .get()
                        .contains(feature))
                .toList();
        if (missing.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("Its GET /system/status does not list '%s' among its features %s".formatted(String.join(
                "', '", missing), features.get()));
    }

}
