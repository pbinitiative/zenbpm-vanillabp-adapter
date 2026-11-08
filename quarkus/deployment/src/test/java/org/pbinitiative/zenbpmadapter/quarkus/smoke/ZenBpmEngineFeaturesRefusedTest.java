/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.quarkus.smoke;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An engine without the start listener ends the start on Quarkus before any file is deployed, naming the adapter id, the engine, the missing feature and the fix. The engine is a server standing in for ZenBPM.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmEngineFeaturesRefusedTest {

    private static final StandInEngine ENGINE = StandInEngine.answeringItsStatusWith(200,
            "{\"git\":{\"commitId\":\"0123456789ab\"},\"build\":{\"version\":\"1.2.0\"},\"nodes\":{\"node-1\":{}},\"features\":[\"somethingElse\"]}");

    @RegisterExtension
    static final QuarkusExtensionTest extensionTest = SmokeApplication
            .withBpmnFiles()
            .overrideConfigKey("vanillabp.prioritized-adapters", "zenbpm")
            .overrideConfigKey("vanillabp.adapters.zenbpm.rest-address", ENGINE.address())
            .overrideConfigKey("vanillabp.adapters.zenbpm.name-clash-avoidance", "use-prefix")
            .overrideConfigKey("vanillabp.adapters.zenbpm.resources-location", SmokeApplication.WITH_BPMN)
            .assertException(failure -> assertTrue(SmokeApplication
                    .messagesOf(failure)
                    .contains(
                            "ZenBPM adapter 'zenbpm' does not deploy to the engine at %s (vanillabp.adapters.zenbpm.rest-address)."
                                    .formatted(ENGINE.address())) && SmokeApplication
                                            .messagesOf(failure)
                                            .contains(
                                                    "Its GET /system/status does not list 'executionListener.startEventEnd' among its features [somethingElse]") && ENGINE
                                                            .requests()
                                                            .stream()
                                                            .noneMatch(request -> request.startsWith("POST ")),
                    () -> "%s %s".formatted(SmokeApplication.messagesOf(failure), ENGINE.requests())));

    @AfterAll
    static void stopTheEngine() {
        ENGINE.close();
    }

    @Test
    @DisplayName("An engine without the start listener ends the start before any file is deployed")
    void anEngineWithoutTheFeatureEndsTheStart() {
        // never runs: the start fails, and the extension checks how
    }

}
