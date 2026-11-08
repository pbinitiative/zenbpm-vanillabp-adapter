/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Which start events of a model report the start of a workflow, and how: through the start
 * listener this build writes, see {@link ZenBpmStartListeners}, or through the start marker an
 * earlier build wrote, see {@link ZenBpmMarkerTasks}. Both are served under one job type, so a
 * version of either shape the engine still holds is served alike, see decision 70 in the
 * repository's DECISIONS.md.
 */
public final class ZenBpmStartReports {

    /**
     * How a start event reports the start of a workflow.
     */
    public enum How {

        /**
         * An <code>end</code> execution listener on the start event.
         */
        LISTENER,

        /**
         * A start marker task behind the start event.
         */
        MARKER

    }

    private ZenBpmStartReports() {
    }

    /**
     * The start events of the process itself which report their start under a job type.
     *
     * @param model The model, as the engine holds it or as this start deploys it
     * @param jobType The job type of the process's start reports, see
     *            {@link ZenBpmMarkerTasks#startMarkerJobType(String)}
     * @return The start events by id, in the order of the model, each with how it reports; a start
     *         event which carries both is taken for a listener
     */
    public static Map<String, How> of(
        final ZenBpmBpmnModel model,
        final String jobType
    ) {
        final var elements = ZenBpmInputMappings.elementsById(model.document());
        final var markerTasks = model
                .tasks()
                .stream()
                .filter(task -> jobType.equals(task.taskDefinition()))
                .map(task -> task.activityId())
                .toList();
        final var reports = new LinkedHashMap<String, How>();
        for (final var startEvent : model.startEvents()) {
            final var id = startEvent.elementId();
            if (ZenBpmModelReader
                    .executionListenersOf(elements.get(id))
                    .stream()
                    .anyMatch(listener -> ZenBpmStartListeners.EVENT_TYPE.equals(listener.getAttribute(
                            "eventType")) && jobType.equals(listener.getAttribute("type")))) {
                reports.put(id, How.LISTENER);
            } else if (markerTasks.contains(ZenBpmMarkerTasks.STARTED + id)) {
                reports.put(id, How.MARKER);
            }
        }
        return reports;
    }

    /**
     * Whether a model reports the start of a workflow at any start event of the process itself,
     * whatever the job type, as a model the engine holds under another name-clash-avoidance mode
     * names it.
     *
     * @param model The model
     * @return Whether one start event reports its start
     */
    public static boolean reportsAStart(final ZenBpmBpmnModel model) {
        final var elements = ZenBpmInputMappings.elementsById(model.document());
        return model
                .startEvents()
                .stream()
                .anyMatch(startEvent -> elements
                        .containsKey(ZenBpmMarkerTasks.STARTED + startEvent.elementId()) || ZenBpmModelReader
                                .executionListenersOf(elements.get(startEvent.elementId()))
                                .stream()
                                .anyMatch(listener -> ZenBpmStartListeners.EVENT_TYPE.equals(listener.getAttribute(
                                        "eventType")) && listener
                                                .getAttribute("type")
                                                .startsWith(ZenBpmMarkerTasks.STARTED)));
    }

}
