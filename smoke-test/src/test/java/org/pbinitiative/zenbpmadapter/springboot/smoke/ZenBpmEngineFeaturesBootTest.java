/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.springboot.smoke;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An engine which does not list the features the adapter's models rely on, booted on Spring Boot:
 * the start ends before any file reaches the engine, naming the adapter id, the engine, what is
 * missing and the fix; with <code>deployment-failure: warn</code> on an adapter id which is nowhere
 * first, the application boots and the log holds the same refusal. So does an engine whose status
 * cannot be read. The engine is a server standing in for ZenBPM.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmEngineFeaturesBootTest {

    private static final String WITH_BPMN = "classpath*:with-bpmn";

    private static final String MISSING = "Its GET /system/status does not list 'executionListener.startEventEnd' among its features [somethingElse]";

    private StandInEngine engine;

    @AfterEach
    void stopTheEngine() {
        engine.close();
    }

    @Test
    @DisplayName("An engine without the start listener ends the start before any file is deployed, naming the adapter id, the engine, the missing feature and the fix")
    void anEngineWithoutTheFeatureEndsTheStart() {
        engine = StandInEngine.answeringItsStatusWith(200, statusListing("\"somethingElse\""));

        final var failure = assertThrows(Exception.class, () -> run("vanillabp.prioritized-adapters=zenbpm",
                "vanillabp.adapters.zenbpm.rest-address=%s".formatted(engine.address()),
                "vanillabp.adapters.zenbpm.name-clash-avoidance=use-prefix",
                "vanillabp.adapters.zenbpm.resources-location=%s".formatted(WITH_BPMN)).close());
        final var refusal = refusalIn(failure);

        assertAll(
                () -> assertTrue(refusal.startsWith(
                        "ZenBPM adapter 'zenbpm' does not deploy to the engine at %s (vanillabp.adapters.zenbpm.rest-address). The engine reports commit "
                                .formatted(engine.address())),
                        refusal),
                () -> assertTrue(refusal.contains(MISSING), refusal),
                () -> assertTrue(refusal.endsWith("in a cluster, run that engine on every node."), refusal),
                () -> assertFalse(deployedAnything(), engine.requests()::toString));
    }

    @Test
    @DisplayName("An engine whose status cannot be read ends the start before any file is deployed")
    void anUnreadableStatusEndsTheStart() {
        engine = StandInEngine.answeringItsStatusWith(500,
                "{\"code\":\"TECHNICAL_ERROR\",\"message\":\"database is locked\"}");

        final var failure = assertThrows(Exception.class, () -> run("vanillabp.prioritized-adapters=zenbpm",
                "vanillabp.adapters.zenbpm.rest-address=%s".formatted(engine.address()),
                "vanillabp.adapters.zenbpm.name-clash-avoidance=use-prefix",
                "vanillabp.adapters.zenbpm.resources-location=%s".formatted(WITH_BPMN)).close());
        final var refusal = refusalIn(failure);

        assertAll(
                () -> assertTrue(refusal.contains("The engine did not say which commit it runs"), refusal),
                () -> assertTrue(refusal.contains("Its GET /system/status could not be read at startup: "), refusal),
                () -> assertFalse(deployedAnything(), engine.requests()::toString));
    }

    @Test
    @DisplayName("An engine without the start listener lets the application boot where the adapter id is nowhere first and set to 'warn', and nothing is deployed")
    void anEngineWithoutTheFeatureOfANowhereFirstAdapterIdLetsTheApplicationBoot(final CapturedOutput output) {
        engine = StandInEngine.answeringItsStatusWith(200, statusListing("\"somethingElse\""));

        try (var context = run("vanillabp.prioritized-adapters=dummy,zenbpm", "vanillabp.adapters.dummy.type=dummy",
                "vanillabp.adapters.dummy.test=7",
                "vanillabp.adapters.dummy.resources-location=%s".formatted(WITH_BPMN),
                "vanillabp.adapters.zenbpm.type=zenbpm", "vanillabp.adapters.zenbpm.deployment-failure=warn",
                "vanillabp.adapters.zenbpm.rest-address=%s".formatted(engine.address()),
                "vanillabp.adapters.zenbpm.name-clash-avoidance=use-prefix",
                "vanillabp.adapters.zenbpm.resources-location=%s".formatted(WITH_BPMN))) {
            final var log = output.getAllOfThisTest();
            final var failure = log.indexOf("Deployment of workflow module 'smoke-app' failed for adapter 'zenbpm'!");

            assertAll(
                    () -> assertTrue(context.isActive()),
                    () -> assertTrue(failure >= 0, log),
                    () -> assertTrue(log.indexOf(MISSING, failure) > 0, log),
                    () -> assertFalse(deployedAnything(), engine.requests()::toString));
        }
    }

    private boolean deployedAnything() {
        return engine
                .requests()
                .stream()
                .anyMatch(request -> request.startsWith("POST "));
    }

    // the adapter's message, above the platform's which wraps it
    private static String refusalIn(final Throwable failure) {
        final var messages = new ArrayList<String>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(cause.getMessage());
        }
        return messages
                .stream()
                .filter(message -> (message != null) && message.startsWith("ZenBPM adapter 'zenbpm' does not deploy"))
                .findFirst()
                .orElse(String.join("\n", messages.stream().map(String::valueOf).toList()));
    }

    private static String statusListing(final String features) {
        return "{\"git\":{\"commitId\":\"0123456789ab\"},\"build\":{\"version\":\"1.2.0\"},\"nodes\":{\"node-1\":{}},\"features\":[%s]}"
                .formatted(features);
    }

    // command-line arguments win over every other source of properties
    private static ConfigurableApplicationContext run(final String... properties) {
        return new SpringApplicationBuilder(SmokeTestApplication.class)
                .web(WebApplicationType.NONE)
                .run(Stream
                        .of(properties)
                        .map("--%s"::formatted)
                        .toArray(String[]::new));
    }

}
