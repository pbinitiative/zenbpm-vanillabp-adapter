/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.deployment;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.pbinitiative.zenbpmadapter.client.ZenBpmClientFactory;
import org.pbinitiative.zenbpmadapter.model.ZenBpmBpmnModel;
import org.pbinitiative.zenbpmadapter.model.ZenBpmMarkerTasks;
import org.pbinitiative.zenbpmadapter.model.ZenBpmModelReader;

/**
 * Refuses a tagged model whose tag an older version of its process carries, where that version
 * was deployed by an adapter build which wrote start markers.
 * <p>
 * The engine refuses a model of other content under a version tag an earlier version of the
 * process carries (GAPS 32), and asks the application to correct the model. Where the difference is
 * the adapter's own rewrite, the application cannot: an earlier build wrote a start marker task
 * into the model, this one writes an execution listener on the start event instead. So before the
 * engine sees the file, a tag the engine holds on a version with start markers, while the model to
 * deploy has none, ends the deployment with a message which says so and asks for a new tag. A
 * model the application supplies with its markers already in it keeps them and passes, see
 * decision 72 in the repository's DECISIONS.md.
 */
final class ZenBpmMarkerTags {

    private ZenBpmMarkerTags() {
    }

    /**
     * Ends the deployment of a tagged model whose tag a version with start markers carries.
     *
     * @param factory The factory of the adapter id
     * @param workflowModuleId The workflow module of the file
     * @param file The file in words, e.g. <code>BPMN file 'a.bpmn' of workflow module 'm' (process 'p')</code>
     * @param scopedProcessId The id under which the engine holds the process
     * @param model The model as it is deployed
     * @throws IllegalStateException Naming the file, the tag, the version and the fix
     */
    static void refuseATagAMarkerVersionCarries(
        final ZenBpmClientFactory factory,
        final String workflowModuleId,
        final String file,
        final String scopedProcessId,
        final ZenBpmBpmnModel model
    ) {
        final var tag = ZenBpmModelReader.versionTagOf(model);
        if (tag.isEmpty() || carriesStartMarkers(model)) {
            return;
        }
        final var tagged = factory
                .rest()
                .processDefinitions(scopedProcessId, false)
                .stream()
                .filter(version -> tag
                        .get()
                        .equals(version.versionTag()))
                .findFirst();
        if (tagged.isEmpty()) {
            return;
        }
        final var held = ZenBpmModelReader
                .read(workflowModuleId, "version %d of process '%s'".formatted(tagged
                        .get()
                        .version(), scopedProcessId),
                        new ByteArrayInputStream(factory
                                .heldBpmnOf(tagged
                                        .get()
                                        .key())
                                .getBytes(StandardCharsets.UTF_8)));
        if (held
                .stream()
                .noneMatch(ZenBpmMarkerTags::carriesStartMarkers)) {
            return;
        }
        throw new IllegalStateException("""
                ZenBPM adapter '%s' does not deploy %s: the engine holds version %d of the process under the \
                version tag '%s', and that version was deployed by an earlier build of this adapter, which \
                wrote a start marker task into the model. This build writes an execution listener on the \
                start event instead, so the model differs from version %d, and the engine takes no second \
                version under one tag. Give the model a new versionTag; the workflows of version %d keep \
                running and are still served."""
                .formatted(factory.getAdapterId(), file, tagged
                        .get()
                        .version(), tag.get(),
                        tagged
                                .get()
                                .version(),
                        tagged
                                .get()
                                .version()));
    }

    private static boolean carriesStartMarkers(final ZenBpmBpmnModel model) {
        return model
                .tasks()
                .stream()
                .anyMatch(task -> task
                        .activityId()
                        .startsWith(ZenBpmMarkerTasks.STARTED));
    }

}
