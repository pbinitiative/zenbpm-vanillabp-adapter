/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.deployment;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.pbinitiative.zenbpmadapter.client.FakeEngine;
import org.pbinitiative.zenbpmadapter.client.ZenBpmAdapterConfiguration;
import org.pbinitiative.zenbpmadapter.client.ZenBpmClientFactory;
import org.pbinitiative.zenbpmadapter.model.ZenBpmBpmnModel;
import org.pbinitiative.zenbpmadapter.model.ZenBpmModelReader;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which tagged model is refused because its tag names a version an earlier adapter build deployed
 * with start markers, and what the refusal says.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmMarkerTagsTest {

    private static final String FILE = "BPMN file 'order.bpmn' of workflow module 'shop' (process 'Order')";

    private static final ObjectMapper JSON = new ObjectMapper();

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
    @DisplayName("A tag the engine holds on a version with start markers refuses a model without them, naming the file, the tag, the version and the fix")
    void aTagAMarkerVersionCarriesIsRefused() throws Exception {
        holds("release-1", order("release-1", true));

        try (var factory = factory()) {
            final var refusal = assertThrows(IllegalStateException.class, () -> ZenBpmMarkerTags
                    .refuseATagAMarkerVersionCarries(factory, "shop", FILE, "Order", model(order("release-1",
                            false))));

            assertEquals("""
                    ZenBPM adapter 'orders' does not deploy BPMN file 'order.bpmn' of workflow module 'shop' \
                    (process 'Order'): the engine holds version 1 of the process under the version tag \
                    'release-1', and that version was deployed by an earlier build of this adapter, which wrote a \
                    start marker task into the model. This build writes an execution listener on the start event \
                    instead, so the model differs from version 1, and the engine takes no second version under one \
                    tag. Give the model a new versionTag; the workflows of version 1 keep running and are still \
                    served.""", refusal.getMessage());
        }
    }

    @Test
    @DisplayName("A tag the engine holds on a version without start markers is left to the engine")
    void aTagAVersionWithoutMarkersCarriesPasses() throws Exception {
        holds("release-1", order("release-1", false));

        try (var factory = factory()) {
            assertDoesNotThrow(() -> ZenBpmMarkerTags.refuseATagAMarkerVersionCarries(factory, "shop", FILE, "Order",
                    model(order("release-1", false))));
        }
    }

    @Test
    @DisplayName("A tag no version carries passes")
    void aTagNoVersionCarriesPasses() throws Exception {
        holds("release-0", order("release-0", true));

        try (var factory = factory()) {
            assertDoesNotThrow(() -> ZenBpmMarkerTags.refuseATagAMarkerVersionCarries(factory, "shop", FILE, "Order",
                    model(order("release-1", false))));
        }
    }

    @Test
    @DisplayName("A model without a tag, one with a blank tag, and one which carries its markers, pass without a request")
    void anUntaggedOrMarkedModelAsksNothing() {
        try (var factory = factory()) {
            assertAll(
                    () -> assertDoesNotThrow(() -> ZenBpmMarkerTags.refuseATagAMarkerVersionCarries(factory, "shop",
                            FILE, "Order", model(order(null, false)))),
                    () -> assertDoesNotThrow(() -> ZenBpmMarkerTags.refuseATagAMarkerVersionCarries(factory, "shop",
                            FILE, "Order", model(order("release-1", true)))),
                    () -> assertDoesNotThrow(() -> ZenBpmMarkerTags.refuseATagAMarkerVersionCarries(factory, "shop",
                            FILE, "Order", model(order(" ", false)))),
                    () -> assertTrue(engine
                            .requests()
                            .isEmpty(),
                            () -> engine
                                    .requests()
                                    .toString()));
        }
    }

    private void holds(
        final String tag,
        final String bpmn
    ) throws Exception {
        engine.answers("GET", "/v1/process-definitions", 200, """
                {"items": [{"key": 9, "version": 1, "versionTag": "%s", "bpmnProcessId": "Order"}], "totalCount": 1}"""
                .formatted(tag));
        engine.answers("GET", "/v1/process-definitions/9", 200, """
                {"key":9,"version":1,"versionTag":"%s","bpmnProcessId":"Order","bpmnData":%s}"""
                .formatted(tag, JSON.writeValueAsString(bpmn)));
    }

    private ZenBpmClientFactory factory() {
        final var configuration = new ZenBpmAdapterConfiguration();
        configuration.setRestAddress(engine.address());
        return new ZenBpmClientFactory("orders", configuration, () -> "shop");
    }

    private static ZenBpmBpmnModel model(final String bpmn) {
        return ZenBpmModelReader
                .read("shop", "order.bpmn", new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                .getFirst();
    }

    // the process Order, tagged where a tag is given, with the start marker an earlier build wrote
    // where asked for
    private static String order(
        final String tag,
        final boolean marked
    ) {
        final var versionTag = tag == null ? "" : """
                <bpmn:extensionElements><zenbpm:versionTag value="%s" /></bpmn:extensionElements>""".formatted(tag);
        final var flow = marked
                ? """
                        <bpmn:sequenceFlow id="vanillabp__flow__Start" sourceRef="Start" targetRef="vanillabp__started__Start" />
                        <bpmn:serviceTask id="vanillabp__started__Start">
                          <bpmn:extensionElements><zenbpm:taskDefinition type="vanillabp__started__Order" /></bpmn:extensionElements>
                        </bpmn:serviceTask>
                        <bpmn:sequenceFlow id="Flow" sourceRef="vanillabp__started__Start" targetRef="Done" />"""
                : """
                        <bpmn:sequenceFlow id="Flow" sourceRef="Start" targetRef="Done" />""";
        return """
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="order">
                  <bpmn:process id="Order" isExecutable="true">
                    %s
                    <bpmn:startEvent id="Start" />
                    %s
                    <bpmn:endEvent id="Done" />
                  </bpmn:process>
                </bpmn:definitions>
                """.formatted(versionTag, flow);
    }

}
