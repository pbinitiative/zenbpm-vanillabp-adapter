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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A claimed process whose model brings an execution listener of its own on its start event, booted
 * on Spring Boot: the start ends before anything is deployed, naming file, module, process and the
 * start event, because nothing of the application serves a listener of the model and the workflow
 * would wait at its job for good. The engine is a server standing in for ZenBPM.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmModelledListenerBootTest {

    // the process of the sample workflow service with a listener of type 'sample-started' on its
    // start event
    private static final String WITH_A_LISTENER = "classpath*:with-bpmn-listener";

    private static final String REFUSAL = """
            BPMN file 'SampleWorkflowService.bpmn' of workflow module 'smoke-app' uses what ZenBPM cannot run:
              VanillaBP serves no execution listener of the model, unlike allow-listeners of the Camunda 8 adapter, so a workflow would wait at these for good. It serves only its own listener on the start events, through which it hears that the workflow started. Take these out of the model; marking them implemented-externally does not let them pass:
                - SampleWorkflowService/Start (execution listener of eventType="end" and type 'sample-started')
            Model them with what ZenBPM runs, or take them out of the file.""";

    private StandInEngine engine;

    @BeforeEach
    void startTheEngine() {
        engine = StandInEngine.takingEveryFile();
    }

    @AfterEach
    void stopTheEngine() {
        engine.close();
    }

    @Test
    @DisplayName("A listener the model brings on the start event of a claimed process ends the start, naming file, module, process and start event, and nothing is deployed")
    void aModelledListenerEndsTheStart() {
        final var failure = assertThrows(Exception.class, () -> run("vanillabp.prioritized-adapters=zenbpm",
                "vanillabp.adapters.zenbpm.rest-address=%s".formatted(engine.address()),
                "vanillabp.adapters.zenbpm.resources-location=%s".formatted(WITH_A_LISTENER)).close());
        final var messages = new ArrayList<String>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(cause.getMessage());
        }

        assertAll(
                () -> assertTrue(messages.contains(REFUSAL), messages::toString),
                () -> assertFalse(engine
                        .requests()
                        .stream()
                        .anyMatch(request -> request.startsWith("POST ")), engine.requests()::toString));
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
