/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Predicate;

import org.w3c.dom.Element;

/**
 * Which start events of a model, as the engine holds it or as this start deploys it, report the
 * start of a workflow: those which carry the start listener, see {@link ZenBpmStartListeners} and
 * decision 70 in the repository's DECISIONS.md.
 */
public final class ZenBpmStartReports {

    private ZenBpmStartReports() {
    }

    /**
     * The start events of the process itself which report their start under a job type.
     *
     * @param model The model
     * @param jobType The job type of the process's start reports, see
     *            {@link ZenBpmStartListeners#jobTypeOf(String)}
     * @return The ids of the start events, in the order of the model
     */
    public static Set<String> of(
        final ZenBpmBpmnModel model,
        final String jobType
    ) {
        return reporting(model, jobType::equals);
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
        return !reporting(model, type -> type.startsWith(ZenBpmStartListeners.JOB_TYPE_PREFIX)).isEmpty();
    }

    private static Set<String> reporting(
        final ZenBpmBpmnModel model,
        final Predicate<String> type
    ) {
        final var elements = ZenBpmInputMappings.elementsById(model.document());
        final var reporting = new LinkedHashSet<String>();
        for (final var startEvent : model.startEvents()) {
            if (ZenBpmModelReader
                    .executionListenersOf(elements.get(startEvent.elementId()))
                    .stream()
                    .anyMatch(listener -> isAStartReport(listener, type))) {
                reporting.add(startEvent.elementId());
            }
        }
        return reporting;
    }

    private static boolean isAStartReport(
        final Element listener,
        final Predicate<String> type
    ) {
        return ZenBpmStartListeners.EVENT_TYPE.equals(listener.getAttribute("eventType")) && type.test(listener
                .getAttribute("type"));
    }

}
