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
 * drawn. No <code>retries</code> are written, so the engine's default applies. A start event which
 * carries the listener already gets no second one, so a model wired twice is written once.
 */
public final class ZenBpmStartListeners {

    /**
     * The name the start report goes by where the configuration resolves a value of a task for it,
     * such as its <code>job-timeout</code>, and in the messages about its job.
     */
    public static final String START_REPORT_TASK = ZenBpmMarkerTasks.RESERVED_PREFIX
            + "started";

    /**
     * The start of the job type of every start report, which the id of the process follows.
     */
    public static final String JOB_TYPE_PREFIX = START_REPORT_TASK
            + "__";

    /**
     * The event type of the listener: the end of the start event.
     */
    static final String EVENT_TYPE = "end";

    private ZenBpmStartListeners() {
    }

    /**
     * The job type of the start report of a process: one per process, and the same whatever the
     * name-clash-avoidance mode, because the id of the process is part of it, so no other process
     * on the engine shares it.
     *
     * @param scopedBpmnProcessId The id under which the engine holds the process
     * @return The job type
     */
    public static String jobTypeOf(final String scopedBpmnProcessId) {
        return JOB_TYPE_PREFIX + scopedBpmnProcessId;
    }

    /**
     * Writes a start listener on every start event of the process itself.
     *
     * @param model The model of the process's file
     * @param jobType The job type of the listeners, see {@link #jobTypeOf(String)}
     */
    public static void write(
        final ZenBpmBpmnModel model,
        final String jobType
    ) {
        final var elements = ZenBpmInputMappings.elementsById(model.document());
        for (final var startEvent : model.startEvents()) {
            final var element = elements.get(startEvent.elementId());
            if (ZenBpmModelReader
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
