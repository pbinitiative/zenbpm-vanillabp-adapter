/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.client;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.pbinitiative.zenbpmadapter.test.EngineUnderTest;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which engine the deployment of a workflow module refuses, because it does not list the features
 * the adapter's models rely on, and what the refusal says.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmEngineFeaturesTest {

    private static final String ADAPTER_ID = "orders";

    private static final Duration REQUEST_TIMEOUT = Duration.ofMillis(300);

    private FakeEngine engine;

    @BeforeEach
    void startTheEngine() {
        engine = FakeEngine.started();
    }

    @AfterEach
    void stopTheEngine() {
        engine.close();
    }

    @Test
    @DisplayName("An engine which lists every required feature, among others, is taken")
    void anEngineListingTheFeaturesIsTaken() {
        engine.answers("GET", "/system/status", 200, status(
                "\"features\": [\"somethingElse\", \"executionListener.startEventEnd\"]"));

        try (var factory = askedFactory()) {
            assertDoesNotThrow(() -> ZenBpmEngineFeatures.requireThemOf(factory));
        }
    }

    @Test
    @DisplayName("An engine which lists other features is refused, naming adapter id, engine, commits, the missing feature and the fix")
    void anEngineListingOtherFeaturesIsRefused() {
        engine.answers("GET", "/system/status", 200, status("\"features\": [\"somethingElse\"]"));

        try (var factory = askedFactory()) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmEngineFeatures.requireThemOf(
                    factory));

            assertEquals(
                    """
                            ZenBPM adapter 'orders' does not deploy to the engine at %s (vanillabp.adapters.orders.rest-address). \
                            The engine reports commit 0123456789ab, and this adapter was tested with engine commit %s. Its \
                            GET /system/status does not list 'executionListener.startEventEnd' among its features \
                            [somethingElse]. The adapter learns that a workflow started through an execution listener on the \
                            start events of the model, which an engine without the feature 'executionListener.startEventEnd' \
                            ignores, so no start would be reported. Run an engine built from engine commit %s or later, or an \
                            engine release which lists 'executionListener.startEventEnd' in the features of \
                            GET /system/status; in a cluster, run that engine on every node."""
                            .formatted(engine.address(), EngineUnderTest.pinnedCommit(),
                                    EngineUnderTest.pinnedCommit()),
                    refusal.getMessage());
        }
    }

    @Test
    @DisplayName("An engine which lists no features at all is refused as one older than the execution listeners")
    void anEngineWithoutFeaturesIsRefused() {
        engine.answers("GET", "/system/status", 200, status(null));

        try (var factory = askedFactory()) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmEngineFeatures.requireThemOf(
                    factory));

            assertTrue(refusal
                    .getMessage()
                    .contains(
                            "Its GET /system/status lists no features at all, as an engine older than the execution listeners answers."),
                    refusal::getMessage);
        }
    }

    @Test
    @DisplayName("An engine whose features cannot be read is refused as one whose status could not be read")
    void malformedFeaturesAreRefused() {
        engine.answers("GET", "/system/status", 200, status("\"features\": \"executionListener.startEventEnd\""));

        try (var factory = askedFactory()) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmEngineFeatures.requireThemOf(
                    factory));

            assertAll(
                    () -> assertTrue(refusal
                            .getMessage()
                            .contains("did not say which commit it runs"), refusal::getMessage),
                    () -> assertTrue(refusal
                            .getMessage()
                            .contains("Its GET /system/status could not be read at startup: "), refusal::getMessage));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("statusesWhichCannotBeRead")
    @DisplayName("An engine whose status could not be read is refused, naming why")
    void anUnreadableStatusIsRefused(
        final String what,
        final FakeEngine.Handler answer,
        final String why
    ) {
        engine.answers("GET", "/system/status", answer);

        try (var factory = askedFactory()) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmEngineFeatures.requireThemOf(
                    factory));

            assertAll(
                    () -> assertTrue(refusal
                            .getMessage()
                            .contains("The engine did not say which commit it runs"), refusal::getMessage),
                    () -> assertTrue(refusal
                            .getMessage()
                            .contains("Its GET /system/status could not be read at startup: "), refusal::getMessage),
                    () -> assertTrue(refusal
                            .getMessage()
                            .contains(why), refusal::getMessage));
        }
    }

    @Test
    @DisplayName("An engine which was never asked is refused, as one whose status could not be read")
    void anEngineNeverAskedIsRefused() {
        try (var factory = new ZenBpmClientFactory(ADAPTER_ID, configuration(), () -> "shop")) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmEngineFeatures.requireThemOf(
                    factory));

            assertTrue(refusal
                    .getMessage()
                    .contains("Its GET /system/status could not be read at startup. "), refusal::getMessage);
        }
    }

    static Stream<Arguments> statusesWhichCannotBeRead() {
        return Stream.of(
                Arguments.of("a 500", answer(500, "{\"code\":\"TECHNICAL_ERROR\",\"message\":\"database is locked\"}"),
                        "status 500"),
                Arguments.of("a 403", answer(403, "{\"code\":\"FORBIDDEN\",\"message\":\"not for you\"}"),
                        "status 403"),
                Arguments.of("no answer in time", (FakeEngine.Handler) exchange -> {
                    try {
                        Thread.sleep(REQUEST_TIMEOUT.multipliedBy(3));
                    } catch (final InterruptedException e) {
                        Thread
                                .currentThread()
                                .interrupt();
                    }
                    FakeEngine.respond(exchange, 200, status(null));
                }, "GET /system/status"));
    }

    // a factory whose engine was asked what it runs, as the deployment asks before it requires
    private ZenBpmClientFactory askedFactory() {
        final var factory = new ZenBpmClientFactory(ADAPTER_ID, configuration(), () -> "shop");
        ZenBpmEnvironmentInfo.logOnce(factory, new ZenBpmFindings(new CollectedStartupReport()));
        return factory;
    }

    private ZenBpmAdapterConfiguration configuration() {
        final var configuration = new ZenBpmAdapterConfiguration();
        configuration.setRestAddress(engine.address());
        configuration.setRequestTimeout(REQUEST_TIMEOUT);
        return configuration;
    }

    private static FakeEngine.Handler answer(
        final int status,
        final String body
    ) {
        return exchange -> FakeEngine.respond(exchange, status, body);
    }

    private static String status(final String features) {
        return """
                {"git":{"commitId":"0123456789ab"},"build":{"version":"1.2.0"},"nodes":{"node-1":{}}%s}"""
                .formatted(features == null ? "" : ", %s".formatted(features));
    }

}
