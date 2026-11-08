/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.quarkus.smoke;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A claimed process whose model brings an execution listener of its own on its start event, booted
 * on Quarkus: the start ends before anything is deployed, naming file, module, process and the
 * start event, because VanillaBP needs that place for the listener through which it hears that a
 * workflow started. The engine is a server standing in for ZenBPM.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmModelledListenerTest {

    private static final StandInEngine ENGINE = StandInEngine.takingEveryFile();

    @RegisterExtension
    static final QuarkusExtensionTest extensionTest = SmokeApplication
            .withBpmnFiles("with-bpmn-listener")
            .overrideConfigKey("vanillabp.prioritized-adapters", "zenbpm")
            .overrideConfigKey("vanillabp.adapters.zenbpm.rest-address", ENGINE.address())
            .overrideConfigKey("vanillabp.adapters.zenbpm.resources-location", "classpath*:with-bpmn-listener")
            .assertException(failure -> assertAll(
                    () -> assertEquals(
                            """
                                    BPMN file 'SampleWorkflowService.bpmn' of workflow module 'smoke-app' uses what ZenBPM cannot run:
                                      VanillaBP hears that the workflow started through an execution listener of its own on these start events, and the engine runs one listener per start event. Serving a listener of the model is not supported, unlike allow-listeners of the Camunda 8 adapter:
                                        - SampleWorkflowService/Start (execution listener of type 'sample-started')
                                    Model them with what ZenBPM runs, or take them out of the file.""",
                            SmokeApplication.rootMessageOf(failure)),
                    () -> assertTrue(ENGINE
                            .requests()
                            .stream()
                            .noneMatch(request -> request.startsWith("POST ")), ENGINE.requests()::toString)));

    @AfterAll
    static void stopTheEngine() {
        ENGINE.close();
    }

    @Test
    @DisplayName("A listener the model brings on the start event of a claimed process ends the start, naming file, module, process and start event, and nothing is deployed")
    void aModelledListenerEndsTheStart() {
        // never runs: the start fails, and the extension checks how
    }

}
