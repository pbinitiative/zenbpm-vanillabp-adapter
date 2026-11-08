/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * How the start listeners are written into a claimed model: on every start event of the process
 * itself, and nowhere else, without touching anything else of the model or its diagram.
 */
@ExtendWith(SuppressOutputExtension.class)
class ZenBpmStartListenersTest {

    private static final String JOB_TYPE = "vanillabp__started__shop__Orders";

    @Test
    @DisplayName("A start listener of the end of the event stands on every start event of the process itself, plain, message and timer alike, and in front of its outgoing flow")
    void aListenerStandsOnEveryStartEventOfTheProcessItself() {
        final var model = read();

        ZenBpmStartListeners.write(model, JOB_TYPE);

        final var elements = ZenBpmInputMappings.elementsById(model.document());
        assertAll(
                () -> assertEquals(Map.of("ByMessage", List.of("end "
                        + JOB_TYPE), "ByTimer", List.of(
                                "end "
                                        + JOB_TYPE),
                        "Plain", List.of("end "
                                + JOB_TYPE)),
                        listenersByStartEvent(model.document())),
                () -> assertEquals(List.of("extensionElements", "outgoing"), children(elements.get("Plain"))),
                () -> assertEquals(List.of("extensionElements", "outgoing", "messageEventDefinition"), children(
                        elements.get("ByMessage"))));
    }

    @Test
    @DisplayName("The start events of an embedded and of an event sub-process get no listener")
    void nothingButTheStartsOfTheProcessItselfGetsAListener() {
        final var model = read();

        ZenBpmStartListeners.write(model, JOB_TYPE);

        assertAll(
                () -> assertTrue(ZenBpmModelReader
                        .executionListenersOf(ZenBpmInputMappings
                                .elementsById(model.document())
                                .get("Packing_Start"))
                        .isEmpty()),
                () -> assertTrue(ZenBpmModelReader
                        .executionListenersOf(ZenBpmInputMappings
                                .elementsById(model.document())
                                .get("Complaint"))
                        .isEmpty()));
    }

    @Test
    @DisplayName("Nothing but the listeners is written: every element, every flow and the whole diagram stay as drawn")
    void nothingElseOfTheModelChanges() {
        final var model = read();
        final var before = everythingButTheListeners(read().document());

        ZenBpmStartListeners.write(model, JOB_TYPE);

        assertEquals(before, everythingButTheListeners(model.document()));
    }

    @Test
    @DisplayName("A model wired twice carries one listener per start event")
    void aSecondWritingWritesNothing() {
        final var model = read();

        ZenBpmStartListeners.write(model, JOB_TYPE);
        ZenBpmStartListeners.write(model, JOB_TYPE);

        assertEquals(Map.of("ByMessage", List.of("end "
                + JOB_TYPE), "ByTimer", List.of(
                        "end "
                                + JOB_TYPE),
                "Plain",
                List.of("end "
                        + JOB_TYPE)),
                listenersByStartEvent(model.document()));
    }

    @Test
    @DisplayName("A start event which carries a listener of another event type gets the start listener beside it, which the deployment of a process nobody claims leaves to the engine")
    void aListenerOfAnotherEventTypeGetsTheStartListenerBesideIt() {
        final var model = inline("""
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="other">
                  <bpmn:process id="Orders" isExecutable="true">
                    <bpmn:startEvent id="Plain">
                      <bpmn:extensionElements>
                        <zenbpm:executionListeners>
                          <zenbpm:executionListener eventType="start" type="%s" />
                        </zenbpm:executionListeners>
                      </bpmn:extensionElements>
                    </bpmn:startEvent>
                  </bpmn:process>
                </bpmn:definitions>
                """.formatted(JOB_TYPE));

        ZenBpmStartListeners.write(model, JOB_TYPE);

        assertEquals(Map.of("Plain", List.of("start "
                + JOB_TYPE,
                "end "
                        + JOB_TYPE)),
                listenersByStartEvent(model
                        .document()));
    }

    @Test
    @DisplayName("A model which carries the start markers an earlier build wrote is left as it is")
    void aModelWithItsMarkersIsLeftAsItIs() {
        final var model = inline(
                """
                        <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                            xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="marked">
                          <bpmn:process id="Orders" isExecutable="true">
                            <bpmn:startEvent id="Plain"><bpmn:outgoing>vanillabp__started__Plain__flow</bpmn:outgoing></bpmn:startEvent>
                            <bpmn:sequenceFlow id="vanillabp__started__Plain__flow" sourceRef="Plain" targetRef="vanillabp__started__Plain" />
                            <bpmn:serviceTask id="vanillabp__started__Plain">
                              <bpmn:extensionElements><zenbpm:taskDefinition type="vanillabp__started__shop__Orders" /></bpmn:extensionElements>
                              <bpmn:incoming>vanillabp__started__Plain__flow</bpmn:incoming>
                            </bpmn:serviceTask>
                          </bpmn:process>
                        </bpmn:definitions>
                        """);

        ZenBpmStartListeners.write(model, JOB_TYPE);

        assertTrue(ZenBpmModelReader.isAsWritten(model));
    }

    @Test
    @DisplayName("A model which writes BPMN without a prefix and declares the engine's namespace under another one gets its listener in that namespace")
    void theListenerTakesTheModelsPrefixes() {
        final var model = inline("""
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zen="http://zenbpm.pbinitiative.org/1.0" id="unprefixed">
                  <process id="Orders" isExecutable="true">
                    <startEvent id="Plain" />
                  </process>
                </definitions>
                """);

        ZenBpmStartListeners.write(model, JOB_TYPE);

        final var written = new String(ZenBpmModelWriter.bytesOf(model), StandardCharsets.UTF_8);
        assertTrue(written.contains(
                """
                        <extensionElements><zen:executionListeners><zen:executionListener eventType="end" type="%s"/></zen:executionListeners></extensionElements>"""
                        .formatted(JOB_TYPE)),
                written);
    }

    // every element of the document by its path, with its attributes, leaving out the listeners
    // and an extensionElements which holds nothing else
    private static List<String> everythingButTheListeners(final Document document) {
        final var found = new ArrayList<String>();
        walk(document.getDocumentElement(), "", found);
        return found;
    }

    private static void walk(
        final Element element,
        final String path,
        final List<String> found
    ) {
        final var localName = element.getLocalName();
        if ("executionListeners".equals(localName) || ("extensionElements".equals(localName) && children(element)
                .stream()
                .allMatch("executionListeners"::equals))) {
            return;
        }
        final var attributes = new TreeMap<String, String>();
        for (var index = 0; index < element
                .getAttributes()
                .getLength(); index++) {
            final var attribute = element
                    .getAttributes()
                    .item(index);
            attributes.put(attribute.getNodeName(), attribute.getNodeValue());
        }
        final var here = "%s/%s".formatted(path, localName);
        found.add("%s %s %s".formatted(here, attributes, children(element).isEmpty() ? element
                .getTextContent()
                .trim() : ""));
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element nested) {
                walk(nested, here, found);
            }
        }
    }

    private static Map<String, List<String>> listenersByStartEvent(final Document document) {
        final var found = new TreeMap<String, List<String>>();
        final var startEvents = document.getElementsByTagNameNS(ZenBpmModelReader.BPMN, "startEvent");
        for (var index = 0; index < startEvents.getLength(); index++) {
            final var startEvent = (Element) startEvents.item(index);
            final var listeners = ZenBpmModelReader
                    .executionListenersOf(startEvent)
                    .stream()
                    .map(listener -> "%s %s".formatted(listener.getAttribute("eventType"), listener.getAttribute(
                            "type")))
                    .toList();
            if (!listeners.isEmpty()) {
                found.put(startEvent.getAttribute("id"), listeners);
            }
        }
        return found;
    }

    private static List<String> children(final Element element) {
        final var found = new ArrayList<String>();
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element named) {
                found.add(named.getLocalName());
            }
        }
        return found;
    }

    private static ZenBpmBpmnModel inline(final String bpmn) {
        return ZenBpmModelReader
                .read("shop", "inline.bpmn", new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                .getFirst();
    }

    private static ZenBpmBpmnModel read() {
        try (InputStream file = ZenBpmStartListenersTest.class.getResourceAsStream("/models/markers.bpmn")) {
            return ZenBpmModelReader
                    .read("shop", "markers.bpmn", file)
                    .getFirst();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
