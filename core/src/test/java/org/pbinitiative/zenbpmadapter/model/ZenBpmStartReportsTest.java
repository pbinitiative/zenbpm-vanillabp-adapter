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
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which start events of a model report the start of a workflow, through the start listener of this
 * build or the start marker of an earlier one, and which do not.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmStartReportsTest {

    private static final String JOB_TYPE = "vanillabp__started__shop__Orders";

    @Test
    @DisplayName("A start event with the start listener reports its start through it, one followed by a start marker through the marker, and one with neither does not report it")
    void eachStartEventSaysHowItReports() {
        final var model = model(
                """
                        <bpmn:startEvent id="Listening">
                          <bpmn:extensionElements>
                            <zenbpm:executionListeners>
                              <zenbpm:executionListener eventType="end" type="vanillabp__started__shop__Orders" />
                            </zenbpm:executionListeners>
                          </bpmn:extensionElements>
                        </bpmn:startEvent>
                        <bpmn:startEvent id="Marked" />
                        <bpmn:serviceTask id="vanillabp__started__Marked">
                          <bpmn:extensionElements><zenbpm:taskDefinition type="vanillabp__started__shop__Orders" /></bpmn:extensionElements>
                        </bpmn:serviceTask>
                        <bpmn:startEvent id="Silent" />
                        """);

        assertAll(
                () -> assertEquals(Map.of("Listening", ZenBpmStartReports.How.LISTENER, "Marked",
                        ZenBpmStartReports.How.MARKER), ZenBpmStartReports.of(model, JOB_TYPE)),
                () -> assertTrue(ZenBpmStartReports.reportsAStart(model)));
    }

    @Test
    @DisplayName("A start event which carries both a marker and the listener, as a marked model wired again would, is taken for a listener")
    void bothIsAListener() {
        final var model = model(
                """
                        <bpmn:startEvent id="Both">
                          <bpmn:extensionElements>
                            <zenbpm:executionListeners>
                              <zenbpm:executionListener eventType="end" type="vanillabp__started__shop__Orders" />
                            </zenbpm:executionListeners>
                          </bpmn:extensionElements>
                        </bpmn:startEvent>
                        <bpmn:serviceTask id="vanillabp__started__Both">
                          <bpmn:extensionElements><zenbpm:taskDefinition type="vanillabp__started__shop__Orders" /></bpmn:extensionElements>
                        </bpmn:serviceTask>
                        """);

        assertEquals(Map.of("Both", ZenBpmStartReports.How.LISTENER), ZenBpmStartReports.of(model, JOB_TYPE));
    }

    @Test
    @DisplayName("A listener or a marker of another job type, a listener of another event type, and one on a start event of a sub-process report no start under this job type")
    void otherListenersAndMarkersReportNothing() {
        final var model = model(
                """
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
                        <bpmn:startEvent id="OtherMarker" />
                        <bpmn:serviceTask id="vanillabp__started__OtherMarker">
                          <bpmn:extensionElements><zenbpm:taskDefinition type="vanillabp__started__Invoices" /></bpmn:extensionElements>
                        </bpmn:serviceTask>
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

        assertEquals(Map.of(), ZenBpmStartReports.of(model, JOB_TYPE));
    }

    @Test
    @DisplayName("A model whose start events carry neither listener nor marker reports no start, whatever the job type")
    void aModelWithNeitherReportsNoStart() {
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
