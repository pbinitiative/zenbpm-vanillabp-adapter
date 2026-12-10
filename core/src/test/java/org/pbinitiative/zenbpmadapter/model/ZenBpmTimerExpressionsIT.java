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
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.pbinitiative.zenbpmadapter.client.ZenBpmAdapterConfiguration;
import org.pbinitiative.zenbpmadapter.client.ZenBpmApiException;
import org.pbinitiative.zenbpmadapter.client.ZenBpmRestClient;
import org.pbinitiative.zenbpmadapter.client.api.CreateInstanceRequest;
import org.pbinitiative.zenbpmadapter.client.api.IncidentRef;
import org.pbinitiative.zenbpmadapter.client.api.ProcessInstanceRef;
import org.pbinitiative.zenbpmadapter.test.EngineUnderTest;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Timers written as FEEL expressions on the pinned engine. The check of a file refuses the ones which
 * are wrong as they are written. It lets the others pass, because judging them takes a FEEL parser,
 * and the engine refuses those it can never run when the file is deployed. An expression which reads
 * a variable the workflow does not have is found only when the timer is created, which becomes an
 * incident.
 */
@ExtendWith(SuppressOutputExtension.class)
@Testcontainers(disabledWithoutDocker = true)
class ZenBpmTimerExpressionsIT {

    /**
     * How long a case waits for what the engine does in milliseconds.
     */
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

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

    private static final String EVENT_SUB_PROCESS = """
            <bpmn:startEvent id="S" />
            <bpmn:userTask id="Y" />
            <bpmn:endEvent id="E" />
            <bpmn:subProcess id="P" triggeredByEvent="true">
              <bpmn:startEvent id="X" isInterrupting="false">%s</bpmn:startEvent>
              <bpmn:endEvent id="Q" />
            </bpmn:subProcess>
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
    @DisplayName("The check refuses a timer which is wrong as it is written, as the engine does")
    void theCheckRefusesWhatTheEngineRefuses(
        final String name,
        final String elements,
        final String kind,
        final String value
    ) {
        final var bpmn = bpmn(processIdOf(name), elements, kind, value);

        final var check = assertThrows(IllegalStateException.class, () -> check(bpmn));
        final var refusal = assertThrows(ZenBpmApiException.class, () -> rest.deployBpmn(bpmn.getBytes(
                StandardCharsets.UTF_8)));

        assertAll(
                () -> assertTrue(check
                        .getMessage()
                        .contains("/X ("), check::getMessage),
                () -> assertEquals(400, refusal.getStatus()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedByTheEngineAlone")
    @DisplayName("The check passes what takes a FEEL parser to judge, and the engine refuses it, naming the element")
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
    @DisplayName("A timer whose expression reads a variable the workflow does not have is an incident which names the expression, and once the variable is there, resolving it sets the timer")
    void aMissingVariableIsAnIncident() throws IOException, InterruptedException {
        final var start = waitingAt("WaitingForNothing", "timeDuration", "=delay");

        final var without = rest.createInstance(start);
        final var with = rest.createInstance(start.withVariables(Map.of("delay", "PT1H")));
        final var incidents = rest.incidentsOf(without.key());
        rest.patchVariables(without.key(), Map.of("delay", "PT1H"));
        final var dueBeforeItIsResolved = dueDatesOf(without.key());
        resolve(incidents.getFirst());
        final var dueOnceItIsResolved = awaitedDueDatesOf(without.key());

        assertAll(
                () -> assertEquals(1, incidents.size()),
                () -> assertEquals("X", incidents
                        .getFirst()
                        .elementId()),
                () -> assertTrue(incidents
                        .getFirst()
                        .message()
                        .contains("=delay"), incidents::toString),
                () -> assertEquals(List.of(), dueBeforeItIsResolved),
                () -> assertEquals(1, dueOnceItIsResolved.size()),
                () -> assertEquals(1, dueDatesOf(with.key()).size()),
                () -> assertEquals(List.of(), rest.incidentsOf(with.key())));
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            2030-01-01T09:00:00Z,                     2030-01-01T09:00:00Z
            2030-01-01T09:00:00+01:00,                2030-01-01T08:00:00Z
            2030-01-01T09:00+01:00,
            2030-01-01T09:00:00+01:00[Europe/Vienna],
            """)
    @DisplayName("A date is read with its seconds and an offset; without the seconds in front of an offset, as OffsetDateTime leaves them out at a full minute, and with a zone id, as ZonedDateTime writes it, it is an incident")
    void theTextsOfADate(
        final String text,
        final Instant due
    ) {
        final var start = waitingAt("WaitingForADate", "timeDate", "=dueAt");

        final var instance = rest.createInstance(start.withVariables(Map.of("dueAt", text)));

        assertAll(
                () -> assertEquals(due == null ? List.of() : List.of(due), dueDatesOf(instance.key())),
                () -> assertEquals(due == null ? 1 : 0, rest
                        .incidentsOf(instance.key())
                        .size()));
    }

    @Test
    @DisplayName("A timer inside a multi-instance element reads the item and what the element maps in, and no other variable of the workflow")
    void aTimerInAnIterationReadsWhatIsMappedIn() {
        final var model = """
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="Definitions_%1$s">
                  <bpmn:process id="%1$s" isExecutable="true">
                    <bpmn:startEvent id="S"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
                    <bpmn:subProcess id="Each">
                      <bpmn:extensionElements>%2$s</bpmn:extensionElements>
                      <bpmn:incoming>F1</bpmn:incoming>
                      <bpmn:outgoing>F2</bpmn:outgoing>
                      <bpmn:multiInstanceLoopCharacteristics>
                        <bpmn:extensionElements>
                          <zenbpm:loopCharacteristics inputCollection="=items" inputElement="item" />
                        </bpmn:extensionElements>
                      </bpmn:multiInstanceLoopCharacteristics>
                      <bpmn:startEvent id="I"><bpmn:outgoing>F3</bpmn:outgoing></bpmn:startEvent>
                      <bpmn:intermediateCatchEvent id="X">
                        <bpmn:incoming>F3</bpmn:incoming>
                        <bpmn:outgoing>F4</bpmn:outgoing>
                        <bpmn:timerEventDefinition id="T"><bpmn:timeDuration>=delay</bpmn:timeDuration></bpmn:timerEventDefinition>
                      </bpmn:intermediateCatchEvent>
                      <bpmn:endEvent id="J"><bpmn:incoming>F4</bpmn:incoming></bpmn:endEvent>
                      <bpmn:sequenceFlow id="F3" sourceRef="I" targetRef="X" />
                      <bpmn:sequenceFlow id="F4" sourceRef="X" targetRef="J" />
                    </bpmn:subProcess>
                    <bpmn:endEvent id="E"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
                    <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="Each" />
                    <bpmn:sequenceFlow id="F2" sourceRef="Each" targetRef="E" />
                  </bpmn:process>
                </bpmn:definitions>
                """;
        final var mapping = "<zenbpm:ioMapping><zenbpm:input source=\"=delay\" target=\"delay\" /></zenbpm:ioMapping>";
        final var variables = Map.<String, Object>of("items", List.of(1), "delay", "PT1H");

        final var unmapped = iterationOf(model.formatted("IteratingUnmapped", ""), "IteratingUnmapped", variables);
        final var mapped = iterationOf(model.formatted("IteratingMapped", mapping), "IteratingMapped", variables);
        // the engine shows an iteration before it runs it
        final var incidents = eventually(() -> Optional
                .of(rest.incidentsOf(unmapped))
                .filter(found -> !found.isEmpty()));
        final var due = awaitedDueDatesOf(mapped);

        assertAll(
                () -> assertEquals(1, incidents.size()),
                () -> assertEquals(List.of(), dueDatesOf(unmapped)),
                () -> assertEquals(1, due.size()));
    }

    @Test
    @DisplayName("The engine starts an embedded sub-process without waiting for a timer on its start event, which is why the check refuses one")
    void anEmbeddedSubProcessDoesNotWait() {
        final var bpmn = """
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="Definitions_Embedded">
                  <bpmn:process id="Embedded" isExecutable="true">
                    <bpmn:startEvent id="S"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
                    <bpmn:subProcess id="P">
                      <bpmn:incoming>F1</bpmn:incoming>
                      <bpmn:outgoing>F2</bpmn:outgoing>
                      <bpmn:startEvent id="X">
                        <bpmn:outgoing>F3</bpmn:outgoing>
                        <bpmn:timerEventDefinition id="T"><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition>
                      </bpmn:startEvent>
                      <bpmn:endEvent id="J"><bpmn:incoming>F3</bpmn:incoming></bpmn:endEvent>
                      <bpmn:sequenceFlow id="F3" sourceRef="X" targetRef="J" />
                    </bpmn:subProcess>
                    <bpmn:endEvent id="E"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
                    <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="P" />
                    <bpmn:sequenceFlow id="F2" sourceRef="P" targetRef="E" />
                  </bpmn:process>
                </bpmn:definitions>
                """;
        rest.deployBpmn(bpmn.getBytes(StandardCharsets.UTF_8));

        final var instance = rest.createInstance(CreateInstanceRequest.latestVersionOf("Embedded"));

        assertAll(
                () -> assertEquals(ProcessInstanceRef.State.COMPLETED, eventually(() -> rest
                        .instance(instance.key())
                        .filter(read -> read.state() != ProcessInstanceRef.State.ACTIVE))
                        .state()),
                () -> assertThrows(IllegalStateException.class, () -> check(bpmn)));
    }

    static Stream<Arguments> deployed() {
        return Stream.of(
                Arguments.of("a date of a catch event", CATCH, "timeDate", "=dueAt"),
                Arguments.of("a duration of a catch event", CATCH, "timeDuration", "=duration(\"PT1H\")"),
                Arguments.of("an expression in a CDATA section", CATCH, "timeDuration",
                        "<![CDATA[=if a < b then \"PT1H\" else \"PT2H\"]]>"),
                Arguments.of("a duration of a boundary event", BOUNDARY, "timeDuration", "=reminderAfter"),
                Arguments.of("a cycle of a boundary event", BOUNDARY, "timeCycle", "=reminderCycle"),
                Arguments.of("a date of the start event of an event sub-process", EVENT_SUB_PROCESS, "timeDate",
                        "=deadline"),
                Arguments.of("a date of the start event of a process", START, "timeDate",
                        "=now() + duration(\"P30D\")"));
    }

    static Stream<Arguments> refused() {
        return Stream.of(
                Arguments.of("an empty expression", CATCH, "timeDuration", "="),
                Arguments.of("two equals signs", BOUNDARY, "timeDuration", "==delay"),
                Arguments.of("a duration on the start event of a process", START, "timeDuration",
                        "=duration(\"PT1H\")"));
    }

    static Stream<Arguments> refusedByTheEngineAlone() {
        return Stream.of(
                Arguments.of("no FEEL", CATCH, "timeDuration", "=if then"),
                Arguments.of("a start event of a process which reads a variable", START, "timeDate", "=dueAt"));
    }

    // deploys a process which waits at X, and starts it without variables
    private static CreateInstanceRequest waitingAt(
        final String processId,
        final String kind,
        final String value
    ) {
        rest.deployBpmn("""
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="Definitions_%1$s">
                  <bpmn:process id="%1$s" isExecutable="true">
                    <bpmn:startEvent id="S"><bpmn:outgoing>F1</bpmn:outgoing></bpmn:startEvent>
                    <bpmn:intermediateCatchEvent id="X">
                      <bpmn:incoming>F1</bpmn:incoming>
                      <bpmn:outgoing>F2</bpmn:outgoing>
                      <bpmn:timerEventDefinition id="T"><bpmn:%2$s>%3$s</bpmn:%2$s></bpmn:timerEventDefinition>
                    </bpmn:intermediateCatchEvent>
                    <bpmn:endEvent id="E"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
                    <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="X" />
                    <bpmn:sequenceFlow id="F2" sourceRef="X" targetRef="E" />
                  </bpmn:process>
                </bpmn:definitions>
                """
                .formatted(processId, kind, value)
                .getBytes(StandardCharsets.UTF_8));
        return CreateInstanceRequest.latestVersionOf(processId);
    }

    // the one iteration of a multi-instance element: a child of the element's body
    private static long iterationOf(
        final String bpmn,
        final String processId,
        final Map<String, Object> variables
    ) {
        rest.deployBpmn(bpmn.getBytes(StandardCharsets.UTF_8));
        final var root = rest.createInstance(CreateInstanceRequest
                .latestVersionOf(processId)
                .withVariables(variables));
        final var body = eventually(() -> rest
                .children(root.key())
                .stream()
                .findFirst());
        return eventually(() -> rest
                .children(body.key())
                .stream()
                .findFirst())
                .key();
    }

    private static <T> T eventually(final Supplier<Optional<T>> read) {
        final var deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (true) {
            final var value = read.get();
            if (value.isPresent()) {
                return value.get();
            }
            assertTrue(System.nanoTime() < deadline, () -> "nothing was read within %s".formatted(TIMEOUT));
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
        }
    }

    private static List<Instant> awaitedDueDatesOf(final long instanceKey) {
        return eventually(() -> Optional
                .of(dueDatesOf(instanceKey))
                .filter(found -> !found.isEmpty()));
    }

    private static List<Instant> dueDatesOf(final long instanceKey) {
        final var dueDates = new ArrayList<Instant>();
        ENGINE
                .json("/v1/process-instances/%d/event-subscriptions/timers".formatted(instanceKey))
                .path("items")
                .forEach(timer -> dueDates.add(Instant.parse(timer
                        .path("dueDate")
                        .asText())));
        return dueDates;
    }

    // as an operator does; the adapter never resolves an incident
    private static void resolve(final IncidentRef incident) throws IOException, InterruptedException {
        try (var operator = HttpClient.newHttpClient()) {
            final var answer = operator.send(HttpRequest
                    .newBuilder(URI.create("%s/v1/incidents/%d/resolve".formatted(ENGINE.restAddress(), incident
                            .key())))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(201, answer.statusCode(), answer::body);
        }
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
