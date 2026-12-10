/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.pbinitiative.zenbpmadapter.client.ZenBpmAdapterConfiguration;
import org.pbinitiative.zenbpmadapter.client.ZenBpmApiException;
import org.pbinitiative.zenbpmadapter.client.ZenBpmRestClient;
import org.pbinitiative.zenbpmadapter.client.api.CreateInstanceRequest;
import org.pbinitiative.zenbpmadapter.client.api.ProcessInstanceRef;
import org.pbinitiative.zenbpmadapter.test.EngineUnderTest;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Timers written as FEEL expressions on the pinned engine. The check of a file lets every one of
 * them pass, because the engine itself refuses the ones it can never run, naming the element, when
 * the file is deployed. An expression which reads a variable the workflow does not have is found
 * only when the workflow reaches the timer, which becomes an incident.
 */
@ExtendWith(SuppressOutputExtension.class)
@Testcontainers(disabledWithoutDocker = true)
class ZenBpmTimerExpressionsIT {

    private static final String CATCH = """
            <bpmn:startEvent id="S" />
            <bpmn:intermediateCatchEvent id="X">%s</bpmn:intermediateCatchEvent>
            <bpmn:endEvent id="E" />
            """;

    private static final String BOUNDARY = """
            <bpmn:startEvent id="S" />
            <bpmn:userTask id="Y" />
            <bpmn:boundaryEvent id="X" attachedToRef="Y" cancelActivity="false">%s</bpmn:boundaryEvent>
            <bpmn:endEvent id="E" />
            """;

    private static final String START = """
            <bpmn:startEvent id="X">%s</bpmn:startEvent>
            <bpmn:endEvent id="E" />
            """;

    @Container
    private static final EngineUnderTest ENGINE = new EngineUnderTest();

    private static ZenBpmRestClient rest;

    @BeforeAll
    static void connect() {
        final var configuration = new ZenBpmAdapterConfiguration();
        configuration.setRestAddress(ENGINE.restAddress());
        rest = new ZenBpmRestClient("timers", configuration);
    }

    @AfterAll
    static void closeTheClient() {
        rest.close();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deployed")
    @DisplayName("The check and the engine take an expression on each event which waits for a timer")
    void theEngineDeploys(
        final String name,
        final String elements,
        final String kind,
        final String value
    ) {
        final var bpmn = bpmn(processIdOf(name), elements, kind, value);

        assertAll(
                () -> assertDoesNotThrow(() -> check(bpmn)),
                () -> assertTrue(rest
                        .deployBpmn(bpmn.getBytes(StandardCharsets.UTF_8))
                        .created()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refused")
    @DisplayName("The check passes what the engine refuses itself, naming the element")
    void theEngineRefuses(
        final String name,
        final String elements,
        final String kind,
        final String value
    ) {
        final var bpmn = bpmn(processIdOf(name), elements, kind, value);

        assertDoesNotThrow(() -> check(bpmn));
        final var refusal = assertThrows(ZenBpmApiException.class, () -> rest.deployBpmn(bpmn.getBytes(
                StandardCharsets.UTF_8)));

        assertAll(
                () -> assertEquals(400, refusal.getStatus()),
                () -> assertTrue(refusal
                        .getEngineMessage()
                        .contains("\"X\""), refusal::getEngineMessage));
    }

    @Test
    @DisplayName("A timer whose expression reads a variable the workflow does not have is an incident which names the expression")
    void aMissingVariableIsAnIncident() {
        final var processId = "WaitingForNothing";
        rest.deployBpmn(
                """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="Definitions_%1$s">
                          <bpmn:process id="%1$s" isExecutable="true">
                            <bpmn:startEvent id="S"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
                            <bpmn:intermediateCatchEvent id="X">
                              <bpmn:incoming>F1</bpmn:incoming>
                              <bpmn:outgoing>F2</bpmn:outgoing>
                              <bpmn:timerEventDefinition><bpmn:timeDuration>=delay</bpmn:timeDuration></bpmn:timerEventDefinition>
                            </bpmn:intermediateCatchEvent>
                            <bpmn:endEvent id="E"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
                            <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="X" />
                            <bpmn:sequenceFlow id="F2" sourceRef="X" targetRef="E" />
                          </bpmn:process>
                        </bpmn:definitions>
                        """
                        .formatted(processId)
                        .getBytes(StandardCharsets.UTF_8));
        final var start = CreateInstanceRequest.latestVersionOf(processId);

        final var without = rest.createInstance(start);
        final var with = rest.createInstance(start.withVariables(Map.of("delay", "PT1H")));

        final var incidents = rest.incidentsOf(without.key());
        assertAll(
                () -> assertEquals(1, incidents.size()),
                () -> assertEquals("X", incidents
                        .getFirst()
                        .elementId()),
                () -> assertTrue(incidents
                        .getFirst()
                        .message()
                        .contains("=delay"), incidents::toString),
                () -> assertEquals(ProcessInstanceRef.State.ACTIVE, with.state()),
                () -> assertTrue(rest
                        .incidentsOf(with.key())
                        .isEmpty()));
    }

    static Stream<Arguments> deployed() {
        return Stream.of(
                Arguments.of("a date of a catch event", CATCH, "timeDate", "=dueAt"),
                Arguments.of("a duration of a catch event", CATCH, "timeDuration", "=duration(\"PT1H\")"),
                Arguments.of("an expression in a CDATA section", CATCH, "timeDuration",
                        "<![CDATA[=if a < b then \"PT1H\" else \"PT2H\"]]>"),
                Arguments.of("a duration of a boundary event", BOUNDARY, "timeDuration", "=reminderAfter"),
                Arguments.of("a cycle of a boundary event", BOUNDARY, "timeCycle", "=reminderCycle"),
                Arguments.of("a date of the start event of a process", START, "timeDate",
                        "=now() + duration(\"P30D\")"));
    }

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("no FEEL", CATCH, "timeDuration", "=if then"),
                Arguments.of("a start event of a process which reads a variable", START, "timeDate", "=dueAt"),
                Arguments.of("a duration on the start event of a process", START, "timeDuration",
                        "=duration(\"PT1H\")"));
    }

    private static String processIdOf(final String name) {
        return "Waiting_%d".formatted(Math.abs(name.hashCode()));
    }

    private static void check(final String bpmn) {
        final var model = ZenBpmModelReader
                .read("shop", "waiting.bpmn", new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                .getFirst();
        ZenBpmUnsupportedConstructs.check("shop", model, true, ZenBpmStartListeners.jobTypeOf(model
                .bpmnProcessId()));
    }

    private static String bpmn(
        final String processId,
        final String elements,
        final String kind,
        final String value
    ) {
        final var timer = "<bpmn:timerEventDefinition id=\"T\"><bpmn:%1$s>%2$s</bpmn:%1$s></bpmn:timerEventDefinition>"
                .formatted(kind, value);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="Definitions_%1$s">
                  <bpmn:process id="%1$s" isExecutable="true">
                    %2$s
                  </bpmn:process>
                </bpmn:definitions>
                """.formatted(processId, elements.formatted(timer));
    }

}
