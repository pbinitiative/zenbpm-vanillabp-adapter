/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

/**
 * Writes the start listeners into the model of a process a workflow service claims: an
 * <code>end</code> execution listener on every start event of the process itself. The engine hands
 * it out as a job when a token reaches the start event, and the token leaves the start event only
 * once the job is completed, so nothing of the workflow runs before. The job is how the adapter
 * hears that a workflow started, see decision 70 in the repository's DECISIONS.md.
 * <p>
 * None, message and timer start events alike get one. The start events of embedded and event
 * sub-processes get none: the engine runs those as instances of their own and runs no listener
 * there. Nothing else is written, no element, no flow and no shape, so the diagram stays as it was
 * drawn. No <code>retries</code> are written, so the engine's default applies, as it did for the
 * start markers before.
 * <p>
 * A start event which a start marker follows gets no listener: a model the application supplies
 * with the markers an earlier build of this adapter wrote is left as it is. A start event which
 * carries the listener already gets no second one, so a model wired twice is written once.
 */
public final class ZenBpmStartListeners {

    /**
     * The event type of the listener: the end of the start event.
     */
    static final String EVENT_TYPE = "end";

    private ZenBpmStartListeners() {
    }

    /**
     * Writes a start listener on every start event of the process itself.
     *
     * @param model The model of the process's file
     * @param jobType The job type of the listeners, see
     *            {@link ZenBpmMarkerTasks#startMarkerJobType(String)}
     */
    public static void write(
        final ZenBpmBpmnModel model,
        final String jobType
    ) {
        final var elements = ZenBpmInputMappings.elementsById(model.document());
        for (final var startEvent : model.startEvents()) {
            final var element = elements.get(startEvent.elementId());
            if (elements.containsKey(ZenBpmMarkerTasks.STARTED + startEvent.elementId()) || ZenBpmModelReader
                    .executionListenersOf(element)
                    .stream()
                    .anyMatch(listener -> EVENT_TYPE.equals(listener.getAttribute("eventType")) && jobType.equals(
                            listener.getAttribute("type")))) {
                continue;
            }
            final var listeners = ZenBpmInputMappings.addExtension(element, "executionListeners");
            final var listener = ZenBpmInputMappings.addChildOf(listeners, "executionListener");
            listener.setAttribute("eventType", EVENT_TYPE);
            listener.setAttribute("type", jobType);
        }
    }

}
