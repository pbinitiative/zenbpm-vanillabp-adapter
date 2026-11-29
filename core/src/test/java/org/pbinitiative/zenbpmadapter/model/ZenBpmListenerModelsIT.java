/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.pbinitiative.zenbpmadapter.client.ZenBpmAdapterConfiguration;
import org.pbinitiative.zenbpmadapter.client.ZenBpmApiException;
import org.pbinitiative.zenbpmadapter.client.ZenBpmRestClient;
import org.pbinitiative.zenbpmadapter.test.EngineUnderTest;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The listeners of a model on the pinned engine: the check of a file refuses exactly the listeners
 * the engine refuses with <code>400</code>, and lets pass every one it deploys. Each case is one
 * model, checked as a process nobody claims, so only the engine's rules apply, and deployed as it
 * was written, and each says which of the two it is, so a fixture both sides take by mistake fails
 * too. A case the engine changes its mind about fails here, whichever way it goes.
 */
@ExtendWith(SuppressOutputExtension.class)
@Testcontainers(disabledWithoutDocker = true)
class ZenBpmListenerModelsIT {

    @Container
    private static final EngineUnderTest ENGINE = new EngineUnderTest();

    private static ZenBpmRestClient rest;

    @BeforeAll
    static void connect() {
        final var configuration = new ZenBpmAdapterConfiguration();
        configuration.setRestAddress(ENGINE.restAddress());
        rest = new ZenBpmRestClient("listeners", configuration);
    }

    @AfterAll
    static void closeTheClient() {
        rest.close();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("models")
    void theCheckRefusesWhatTheEngineRefuses(
        final String name,
        final boolean refused,
        final String element,
        final String startEventExtensions,
        final String processExtensions,
        final String outsideTheExtensions
    ) {
        final var processId = "Listening_%d".formatted(Math.abs(name.hashCode()));
        final var bpmn = bpmn(processId, element, startEventExtensions, processExtensions, outsideTheExtensions);

        final var adapter = refusalOfTheCheck(bpmn);
        final var engine = refusalOfTheEngine(bpmn);

        assertAll(
                () -> assertEquals(refused, engine.isPresent(), () -> engine.orElse("deployed")),
                () -> assertEquals(refused, adapter.isPresent(), () -> adapter.orElse("passed")));
    }

    static Stream<Arguments> models() {
        final var task = "<zenbpm:taskDefinition type=\"work\" />";
        return Stream.of(
                // what the engine runs
                runs("start and end listeners on a service task",
                        element("serviceTask", task + listeners(listener("start", "a"), listener("end", "b")), ""), "",
                        ""),
                runs("an end listener on a send task",
                        element("sendTask", task + listeners(listener("end", "b")), ""),
                        "", ""),
                runs("a start listener on a user task",
                        element("userTask", listeners(listener("start", "b")), ""), "",
                        ""),
                runs("a listener on a business rule task with a task definition", element("businessRuleTask",
                        task + listeners(listener("end", "b")), ""), "", ""),
                runs("a listener on a message throw event",
                        element("intermediateThrowEvent", task + listeners(listener("end", "b")),
                                "<bpmn:messageEventDefinition messageRef=\"Message_M\" />"),
                        "", ""),
                runs("two end listeners of different types on a start event", element("serviceTask", task, ""),
                        listeners(listener("end", "vanillabp__started__x"), listener("end", "order-started")), ""),
                runs("retries and backoff the engine reads", element("serviceTask",
                        task + listeners(listener("end", "b", "retries=\"+3\" retryBackoff=\"PT1S, P1W,PT10M\"")), ""),
                        "", ""),
                runs("a backoff of zero years and a day",
                        element("serviceTask",
                                task + listeners(listener("end", "b", "retries=\"0\" retryBackoff=\"P0Y1D\"")), ""),
                        "", ""),
                runs("a manual task", element("manualTask", "", ""), "", ""),
                runs("an empty taskListeners element", element("userTask", "<zenbpm:taskListeners />", ""),
                        "", ""),
                runs("an execution listener on the process element", element("serviceTask", task, ""), "",
                        listeners(listener("end", "process-ended"))),
                runs("an execution listener directly in the process element", element("serviceTask", task, ""), "",
                        "", "|"
                                + listener("end", "loose")
                                + listeners(listener("end", "wrapped"))),
                runs("a business rule task whose called decision names none", element("businessRuleTask",
                        "<zenbpm:calledDecision decisionId=\"\" resultVariable=\"r\" />"
                                + task
                                + listeners(listener(
                                        "end", "b")),
                        ""), "", ""),
                // what the engine refuses
                refuses("an execution listener directly in a task, outside its extensionElements", element(
                        "serviceTask", task, listener("end", "b")), "", ""),
                refuses("an execution listener directly in the definitions", element("serviceTask", task, ""), "", "",
                        listener("end", "everywhere")
                                + "|"),
                refuses("a listener on a business rule task whose task definition names no type", element(
                        "businessRuleTask", "<zenbpm:taskDefinition type=\"\" />"
                                + listeners(listener("end", "b")),
                        ""), "", ""),
                refuses("retries larger than a long", element("serviceTask", task + listeners(listener("end", "b",
                        "retries=\"99999999999999999999\"")), ""), "", ""),
                refuses("a backoff in years", element("serviceTask", task + listeners(listener("end", "b",
                        "retryBackoff=\"P1Y\"")), ""), "", ""),
                refuses("a listener on a receive task",
                        element("receiveTask", listeners(listener("end", "b")), ""), "",
                        ""),
                refuses("a listener on a multi-instance service task",
                        element("serviceTask", task + listeners(listener("end", "b")), """
                                <bpmn:multiInstanceLoopCharacteristics>
                                  <bpmn:extensionElements>
                                    <zenbpm:loopCharacteristics inputCollection="=items" />
                                  </bpmn:extensionElements>
                                </bpmn:multiInstanceLoopCharacteristics>"""), "", ""),
                refuses("a listener on a business rule task calling a decision", element("businessRuleTask",
                        "<zenbpm:calledDecision decisionId=\"d\" resultVariable=\"r\" />"
                                + task
                                + listeners(listener("end", "b")),
                        ""), "", ""),
                refuses("a listener on a business rule task without a task definition", element(
                        "businessRuleTask", listeners(listener("end", "b")), ""), "", ""),
                refuses("a listener on a link throw event",
                        element("intermediateThrowEvent", listeners(listener("end", "b")),
                                "<bpmn:linkEventDefinition name=\"l\" />"),
                        "", ""),
                refuses("a cancel listener on a user task",
                        element("userTask", listeners(listener("cancel", "b")), ""), "",
                        ""),
                refuses("a start listener on a start event", element("serviceTask", task, ""),
                        listeners(listener("start", "a")), ""),
                refuses("two listeners of one event type and type",
                        element("serviceTask", task + listeners(listener("end",
                                "b"), listener("end", " b")), ""),
                        "", ""),
                refuses("retries as an expression",
                        element("serviceTask", task + listeners(listener("end", "b", "retries=\"=n\"")), ""), "", ""),
                refuses("negative retries",
                        element("serviceTask", task + listeners(listener("end", "b", "retries=\"-1\"")),
                                ""),
                        "", ""),
                refuses("retries which are no number",
                        element("serviceTask", task + listeners(listener("end", "b", "retries=\"abc\"")), ""), "", ""),
                refuses("a backoff which is no duration",
                        element("serviceTask", task + listeners(listener("end", "b", "retryBackoff=\"nonsense\"")), ""),
                        "", ""),
                refuses("a backoff in months",
                        element("serviceTask", task + listeners(listener("end", "b", "retryBackoff=\"P1M\"")), ""), "",
                        ""),
                refuses("a backoff with an empty entry",
                        element("serviceTask", task + listeners(listener("end", "b", "retryBackoff=\"PT1S,\"")), ""),
                        "", ""),
                refuses("a blank type", element("serviceTask", task + listeners(listener("end", " ", "")), ""), "",
                        ""),
                refuses("a listener inside another extension element", element("serviceTask",
                        "<zenbpm:taskDefinition type=\"work\">"
                                + listeners(listener("end", "b"))
                                + "</zenbpm:taskDefinition>",
                        ""),
                        "", ""),
                refuses("a task listener on a user task", element("userTask",
                        """
                                <zenbpm:taskListeners><zenbpm:taskListener eventType="complete" type="audit" /></zenbpm:taskListeners>""",
                        ""), "", ""),
                refuses("a task listener on the process element", element("serviceTask", task, ""), "",
                        """
                                <zenbpm:taskListeners><zenbpm:taskListener eventType="complete" type="audit" /></zenbpm:taskListeners>"""),
                refuses("a listener on a manual task", element("manualTask", listeners(listener("end", "b")), ""),
                        "", ""));
    }

    private static Arguments runs(
        final String name,
        final String element,
        final String startEventExtensions,
        final String processExtensions
    ) {
        return runs(name, element, startEventExtensions, processExtensions, "");
    }

    // the last argument is written into the definitions and into the process element, outside
    // their extensionElements: what stands before a '|' into the definitions, the rest into the
    // process
    private static Arguments runs(
        final String name,
        final String element,
        final String startEventExtensions,
        final String processExtensions,
        final String outsideTheExtensions
    ) {
        return Arguments.of(name, false, element, startEventExtensions, processExtensions, outsideTheExtensions);
    }

    private static Arguments refuses(
        final String name,
        final String element,
        final String startEventExtensions,
        final String processExtensions
    ) {
        return refuses(name, element, startEventExtensions, processExtensions, "");
    }

    private static Arguments refuses(
        final String name,
        final String element,
        final String startEventExtensions,
        final String processExtensions,
        final String outsideTheExtensions
    ) {
        return Arguments.of(name, true, element, startEventExtensions, processExtensions, outsideTheExtensions);
    }

    // the element X between the start event S and the end event E, with the given extensions and
    // the given BPMN children behind its references
    private static String element(
        final String kind,
        final String extensions,
        final String children
    ) {
        return """
                <bpmn:%1$s id="X">
                  <bpmn:extensionElements>%2$s</bpmn:extensionElements>
                  <bpmn:incoming>F1</bpmn:incoming>
                  <bpmn:outgoing>F2</bpmn:outgoing>
                  %3$s
                </bpmn:%1$s>""".formatted(kind, extensions, children);
    }

    // one executionListeners element holding the given listeners
    private static String listeners(final String... listeners) {
        return "<zenbpm:executionListeners>%s</zenbpm:executionListeners>".formatted(String.join("", listeners));
    }

    private static String listener(
        final String eventType,
        final String type,
        final String attributes
    ) {
        return "<zenbpm:executionListener eventType=\"%s\" type=\"%s\" %s />".formatted(eventType, type,
                attributes);
    }

    private static String listener(
        final String eventType,
        final String type
    ) {
        return listener(eventType, type, "");
    }

    private static String bpmn(
        final String processId,
        final String element,
        final String startEventExtensions,
        final String processExtensions,
        final String outsideTheExtensions
    ) {
        final var outside = outsideTheExtensions.split("\\|", -1);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="Definitions_%1$s">
                  <bpmn:message id="Message_M" name="m" />
                  %5$s
                  <bpmn:process id="%1$s" isExecutable="true">
                    <bpmn:extensionElements>%4$s</bpmn:extensionElements>
                    %6$s
                    <bpmn:startEvent id="S">
                      <bpmn:extensionElements>%3$s</bpmn:extensionElements>
                      <bpmn:outgoing>F1</bpmn:outgoing>
                    </bpmn:startEvent>
                    %2$s
                    <bpmn:endEvent id="E"><bpmn:incoming>F2</bpmn:incoming></bpmn:endEvent>
                    <bpmn:sequenceFlow id="F1" sourceRef="S" targetRef="X" />
                    <bpmn:sequenceFlow id="F2" sourceRef="X" targetRef="E" />
                  </bpmn:process>
                </bpmn:definitions>
                """.formatted(processId, element, startEventExtensions, processExtensions, outside[0],
                outside.length > 1
                        ? outside[1]
                        : "");
    }

    private static Optional<String> refusalOfTheCheck(final String bpmn) {
        final var model = ZenBpmModelReader
                .read("shop", "listening.bpmn", new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                .getFirst();
        try {
            ZenBpmUnsupportedConstructs.check("shop", model, false, ZenBpmStartListeners.jobTypeOf(model
                    .bpmnProcessId()));
            return Optional.empty();
        } catch (final IllegalStateException e) {
            return Optional.of(e.getMessage());
        }
    }

    private static Optional<String> refusalOfTheEngine(final String bpmn) {
        try {
            rest.deployBpmn(bpmn.getBytes(StandardCharsets.UTF_8));
            return Optional.empty();
        } catch (final ZenBpmApiException e) {
            if (e.getStatus() != 400) {
                throw e;
            }
            return Optional.of(e.getEngineMessage());
        }
    }

}
