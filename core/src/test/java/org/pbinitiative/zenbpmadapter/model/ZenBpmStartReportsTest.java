/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which start events of a model report the start of a workflow through the start listener, and
 * which do not.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmStartReportsTest {

    private static final String JOB_TYPE = "vanillabp__started__shop__Orders";

    @Test
    @DisplayName("A start event with the start listener reports its start, and one without it does not")
    void aStartEventWithTheListenerReportsItsStart() {
        final var model = model("""
                <bpmn:startEvent id="Listening">
                  <bpmn:extensionElements>
                    <zenbpm:executionListeners>
                      <zenbpm:executionListener eventType="end" type="vanillabp__started__shop__Orders" />
                    </zenbpm:executionListeners>
                  </bpmn:extensionElements>
                </bpmn:startEvent>
                <bpmn:startEvent id="Silent" />
                """);

        assertAll(
                () -> assertEquals(Set.of("Listening"), ZenBpmStartReports.of(model, JOB_TYPE)),
                () -> assertTrue(ZenBpmStartReports.reportsAStart(model)));
    }

    @Test
    @DisplayName("A listener of another job type, a listener of another event type, and one on a start event of a sub-process report no start under this job type")
    void otherListenersReportNothing() {
        final var model = model("""
                <bpmn:startEvent id="OtherType">
                  <bpmn:extensionElements>
                    <zenbpm:executionListeners>
                      <zenbpm:executionListener eventType="end" type="vanillabp__started__Invoices" />
                    </zenbpm:executionListeners>
                  </bpmn:extensionElements>
                </bpmn:startEvent>
                <bpmn:startEvent id="OtherEvent">
                  <bpmn:extensionElements>
                    <zenbpm:executionListeners>
                      <zenbpm:executionListener eventType="start" type="vanillabp__started__shop__Orders" />
                    </zenbpm:executionListeners>
                  </bpmn:extensionElements>
                </bpmn:startEvent>
                <bpmn:subProcess id="Inner">
                  <bpmn:startEvent id="InnerStart">
                    <bpmn:extensionElements>
                      <zenbpm:executionListeners>
                        <zenbpm:executionListener eventType="end" type="vanillabp__started__shop__Orders" />
                      </zenbpm:executionListeners>
                    </bpmn:extensionElements>
                  </bpmn:startEvent>
                </bpmn:subProcess>
                """);

        assertEquals(Set.of(), ZenBpmStartReports.of(model, JOB_TYPE));
    }

    @Test
    @DisplayName("A model whose start events carry no start listener of any process reports no start")
    void aModelWithoutAStartListenerReportsNoStart() {
        final var model = model("""
                <bpmn:startEvent id="Silent">
                  <bpmn:extensionElements>
                    <zenbpm:executionListeners>
                      <zenbpm:executionListener eventType="end" type="order-started" />
                    </zenbpm:executionListeners>
                  </bpmn:extensionElements>
                </bpmn:startEvent>
                """);

        assertFalse(ZenBpmStartReports.reportsAStart(model));
    }

    private static ZenBpmBpmnModel model(final String elements) {
        final var bpmn = """
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="reports">
                  <bpmn:process id="Orders" isExecutable="true">
                %s  </bpmn:process>
                </bpmn:definitions>
                """.formatted(elements);
        return ZenBpmModelReader
                .read("shop", "reports.bpmn", new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                .getFirst();
    }

}
