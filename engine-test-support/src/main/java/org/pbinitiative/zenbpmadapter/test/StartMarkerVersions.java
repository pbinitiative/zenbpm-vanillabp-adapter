/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * Turns a model this build of the adapter deployed into the model an earlier build deployed of the
 * same process: the start listener of each start event left out, and a start marker task behind
 * the event in its place, which takes over the flows leaving the event and carries the listener's
 * job type. So a test holds a version of the old shape on the engine, as an application which ran
 * an earlier build left it, without that earlier build.
 */
public final class StartMarkerVersions {

    private static final String BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL";

    private static final String STARTED = "vanillabp__started__";

    private StartMarkerVersions() {
    }

    /**
     * The model with start markers in place of its start listeners.
     *
     * @param bpmn The model as the engine holds it
     * @return The model of the old shape
     * @throws Exception Where the model cannot be read or written
     */
    public static byte[] withStartMarkersInsteadOfListeners(final String bpmn) throws Exception {
        final var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        final var document = factory
                .newDocumentBuilder()
                .parse(new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)));
        for (final var listener : elements(document, "*", "executionListener")) {
            final var type = listener.getAttribute("type");
            if (!type.startsWith(STARTED)) {
                continue;
            }
            final var listeners = (Element) listener.getParentNode();
            final var extensionElements = (Element) listeners.getParentNode();
            final var startEvent = (Element) extensionElements.getParentNode();
            extensionElements.removeChild(listeners);
            if (elementChildren(extensionElements).isEmpty()) {
                startEvent.removeChild(extensionElements);
            }
            insertAMarkerBehind(document, startEvent, type);
        }
        final var written = new ByteArrayOutputStream();
        TransformerFactory
                .newInstance()
                .newTransformer()
                .transform(new DOMSource(document), new StreamResult(written));
        return written.toByteArray();
    }

    private static void insertAMarkerBehind(
        final Document document,
        final Element startEvent,
        final String type
    ) {
        final var prefix = startEvent.getPrefix();
        final var eventId = startEvent.getAttribute("id");
        final var markerId = STARTED + eventId;
        final var flowId = "%s__flow".formatted(markerId);
        final var container = startEvent.getParentNode();
        final var marker = document.createElementNS(BPMN, qualified(prefix, "serviceTask"));
        marker.setAttribute("id", markerId);
        final var extensions = document.createElementNS(BPMN, qualified(prefix, "extensionElements"));
        final var taskDefinition = document.createElementNS("http://zenbpm.pbinitiative.org/1.0",
                "zenbpm:taskDefinition");
        taskDefinition.setAttribute("type", type);
        extensions.appendChild(taskDefinition);
        marker.appendChild(extensions);
        marker.appendChild(reference(document, prefix, "incoming", flowId));
        for (final var outgoing : elements(startEvent, BPMN, "outgoing")) {
            marker.appendChild(outgoing);
        }
        startEvent.appendChild(reference(document, prefix, "outgoing", flowId));
        for (final var flow : elements(document, BPMN, "sequenceFlow")) {
            if (eventId.equals(flow.getAttribute("sourceRef"))) {
                flow.setAttribute("sourceRef", markerId);
            }
        }
        final var flow = document.createElementNS(BPMN, qualified(prefix, "sequenceFlow"));
        flow.setAttribute("id", flowId);
        flow.setAttribute("sourceRef", eventId);
        flow.setAttribute("targetRef", markerId);
        container.insertBefore(marker, startEvent.getNextSibling());
        container.insertBefore(flow, marker.getNextSibling());
    }

    private static Element reference(
        final Document document,
        final String prefix,
        final String localName,
        final String flowId
    ) {
        final var reference = document.createElementNS(BPMN, qualified(prefix, localName));
        reference.setTextContent(flowId);
        return reference;
    }

    private static String qualified(
        final String prefix,
        final String localName
    ) {
        return prefix == null ? localName : "%s:%s".formatted(prefix, localName);
    }

    // the elements below the node, copied, so the document may change while they are walked
    private static List<Element> elements(
        final Object node,
        final String namespace,
        final String localName
    ) {
        final var nodes = node instanceof Document document ? document.getElementsByTagNameNS(namespace, localName)
                : ((Element) node).getElementsByTagNameNS(namespace, localName);
        final var found = new ArrayList<Element>();
        for (var index = 0; index < nodes.getLength(); index++) {
            found.add((Element) nodes.item(index));
        }
        return found;
    }

    private static List<Element> elementChildren(final Element element) {
        final var found = new ArrayList<Element>();
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element named) {
                found.add(named);
            }
        }
        return found;
    }

}
