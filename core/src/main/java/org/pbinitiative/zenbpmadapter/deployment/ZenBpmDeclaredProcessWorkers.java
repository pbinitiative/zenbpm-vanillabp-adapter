/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.deployment;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.pbinitiative.zenbpmadapter.client.ZenBpmClientFactory;
import org.pbinitiative.zenbpmadapter.client.ZenBpmErrors;
import org.pbinitiative.zenbpmadapter.client.ZenBpmFindings;
import org.pbinitiative.zenbpmadapter.model.ZenBpmMarkerTasks;
import org.pbinitiative.zenbpmadapter.model.ZenBpmModelReader;
import org.pbinitiative.zenbpmadapter.model.ZenBpmStartListeners;
import org.pbinitiative.zenbpmadapter.model.ZenBpmStartReports;

import io.vanillabp.integration.adapter.spi.AdapterCollaborators;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.spi.startup.StartupTopic;
import io.vanillabp.spi.service.BpmsStartTrigger;
import lombok.extern.slf4j.Slf4j;

/**
 * Composes the job types which reach the workflows of a BPMN process a workflow module declares
 * without bringing a model for it, such as the old id of a renamed process: its workflows still run
 * in the engine, on the models an earlier version of the application deployed under that id. Under
 * <code>use-prefix</code> a job type carries the process it was deployed with, so the job types of
 * the deployed processes reach none of those workflows, and nobody notices, because a job nobody
 * takes has not failed.
 * <p>
 * What a job type is composed from is what the platform says the methods serving the id name, the
 * task definition of each, scoped by the id as the deployment of the id scoped it. The engine holds
 * a user task as a job as well, of a type scoped the same way, so a type composed from a task
 * definition may as well be a user task's, which the job stream must never take: a handler would run
 * and complete it as if it were a service task. So the models the engine holds under the id are
 * read, every version, and a composed type is served only where one of them gives it to a task which
 * creates a job for a worker and none gives it to a user task, see decision 41 in the repository's
 * DECISIONS.md. A type one of them gives to a user task is handed to the user-task poller instead,
 * which tells a user task's job by its element type, see decision 12 in the repository's
 * DECISIONS.md. Both are named in the line the start writes. A type none of them gives to any
 * element, and every reason why the workflows of the id may stand still, a method wired by element
 * id, which names no task definition, and models which cannot be read, are findings of the start,
 * scoped to the declared process. The platform starts the workflow processing after the block at
 * the end of a Spring Boot start, so there they reach the log on their own, see decision 60 in the
 * repository's DECISIONS.md.
 * <p>
 * Its tasks are served with what their jobs carry: the variables of their scope, and inside a
 * multi-instance body only what the model held maps into it, which the version of the application
 * that deployed it wrote for the names its methods read then.
 * <p>
 * Where a model held under the id carries start listeners, which an earlier version of the
 * application wrote, their jobs are served as well, with the start events of every held model which
 * carries them, see decision 46 in the repository's DECISIONS.md: a workflow started right before
 * the rename may still wait at its start event. So are its end markers, with the end events which
 * carry them, where the platform wants to hear about the end of the id's workflows, see decision 52
 * in the repository's DECISIONS.md: those workflows reach them far more often. A start listener and
 * an end marker need no task definition, so the held models are read for them also where no method
 * serving the id names one, and not where the platform hears neither a start nor an end of a workflow of the
 * id.
 */
@Slf4j
final class ZenBpmDeclaredProcessWorkers {

    private final String adapterId;

    private final ZenBpmClientFactory factory;

    private final AdapterCollaborators collaborators;

    private final ZenBpmFindings findings;

    /**
     * The composer of one adapter id.
     *
     * @param adapterId The adapter id
     * @param factory The factory of the adapter id, whose engine holds the models
     * @param collaborators What the platform hands to the adapter id
     * @param findings Where the start is told of a declared process whose workflows may stand still
     */
    ZenBpmDeclaredProcessWorkers(
        final String adapterId,
        final ZenBpmClientFactory factory,
        final AdapterCollaborators collaborators,
        final ZenBpmFindings findings
    ) {
        this.adapterId = adapterId;
        this.factory = factory;
        this.collaborators = collaborators;
        this.findings = findings;
    }

    /**
     * What serves the workflows of the process ids a workflow module declares without a model.
     * Asks the engine only for an id whose methods name a task definition, or whose start or end the
     * platform hears.
     *
     * @param workflowModuleId The workflow module, which finished deploying
     * @param declared What the platform says the methods serving each such id name
     * @param subscribedBefore The job types the module's deployed processes subscribe
     * @return Per declared id, what serves its workflows
     */
    List<DeclaredProcess> compose(
        final String workflowModuleId,
        final Map<String, Collection<String>> declared,
        final Set<String> subscribedBefore
    ) {
        final var composed = new ArrayList<DeclaredProcess>();
        declared.forEach((
            bpmnProcessId,
            taskDefinitions) -> composed.add(compose(workflowModuleId, bpmnProcessId, taskDefinitions,
                    subscribedBefore)));
        return composed;
    }

    private DeclaredProcess compose(
        final String workflowModuleId,
        final String bpmnProcessId,
        final Collection<String> taskDefinitions,
        final Set<String> subscribedBefore
    ) {
        final var scoping = collaborators.scoping();
        final var scopedProcessId = scoping.scopedProcessId(workflowModuleId, bpmnProcessId, adapterId);
        final var startsAreHeard = collaborators
                .bpmsInitiatedStartInvoker()
                .map(invoker -> invoker.startsAWorkflowOfItsOwn(workflowModuleId, bpmnProcessId))
                .orElse(false);
        // the end markers of a held model are served wherever the platform can be told an end, also
        // where nobody listens to the end any more, see decision 52 in the repository's DECISIONS.md
        final var endsMayBeReported = collaborators
                .workflowEndedInvoker()
                .isPresent();
        final var scope = ZenBpmFindings.ofProcess(adapterId, workflowModuleId, bpmnProcessId);
        if (taskDefinitions.isEmpty()) {
            findings.warn(StartupTopic.DEPLOYED_VERSIONS, scope, """
                    This BPMN process is declared without a model deployed under it, and no @WorkflowTask method \
                    serving it names a task definition: every one of them is wired to a BPMN element id instead. A \
                    job type is composed from a task definition, which the model of that process would name, and \
                    this application does not bring it any more. The workflows still running under that id \
                    therefore stand still at their next task, without an incident, because a job nobody takes has \
                    not failed. Either wire those methods by task definition ('@WorkflowTask(taskDefinition = \
                    ...)', which is what the model's 'zenbpm:taskDefinition' carries), or keep deploying the old \
                    model under its old id until those workflows have ended.%s""".formatted(markersServedAllTheSame(
                    startsAreHeard, endsMayBeReported)));
            final var held = startsAreHeard || endsMayBeReported ? markersHeld(workflowModuleId, scope, scopedProcessId,
                    startsAreHeard, endsMayBeReported) : new HeldTypes(Set.of(), Set.of(), Map.of(), Map.of());
            return new DeclaredProcess(bpmnProcessId, scopedProcessId, Map.of(), held.startReports(), held
                    .endMarkers(), Map.of());
        }
        final HeldTypes types;
        try {
            types = heldTypes(workflowModuleId, scopedProcessId, startsAreHeard, endsMayBeReported);
        } catch (final RuntimeException e) {
            log.debug("ZenBPM[{}]: the models the engine holds as '{}' could not be read", adapterId, scopedProcessId,
                    e);
            findings.warn(StartupTopic.INFRASTRUCTURE, scope, """
                    This BPMN process is declared without a model deployed under it, and the models the engine holds \
                    as '%s' could not be read (%s), so nothing serves the workflows still running under that id: a \
                    task definition alone cannot tell the job of a task from a user task, which the engine hands out \
                    alike. Where the engine did not answer, check that it does; the next start of the application \
                    reads them again.""".formatted(scopedProcessId, ZenBpmErrors.withoutAdapterId(adapterId, e)));
            return new DeclaredProcess(bpmnProcessId, scopedProcessId, Map.of(), Map.of(), Map.of(), Map.of());
        }
        final var served = new LinkedHashMap<String, String>();
        final var userTasks = new LinkedHashMap<String, String>();
        final var heldNowhere = new TreeSet<String>();
        final var sharedWithATask = new TreeSet<String>();
        for (final var taskDefinition : new TreeSet<>(taskDefinitions)) {
            final var jobType = scoping.scopedTaskDefinition(workflowModuleId, bpmnProcessId, taskDefinition,
                    adapterId);
            // a type a user task carries in any version is never taken from the job stream, where
            // its job cannot be told from a task's, even where a task of another version carries it;
            // it is polled, and the poller tells a user task's job by its element type
            final var userTaskTypes = userTaskTypesOf(taskDefinition, jobType, types);
            if (!userTaskTypes.isEmpty()) {
                userTaskTypes.forEach(userTaskType -> userTasks.put(userTaskType, taskDefinition));
                // a task of another version which carries the type is served by nobody: the job
                // stream does not take the type, and the poller passes a task's job over
                if (userTaskTypes
                        .stream()
                        .anyMatch(types.taskTypes()::contains)) {
                    sharedWithATask.add(taskDefinition);
                }
                continue;
            }
            if (types
                    .taskTypes()
                    .contains(jobType)) {
                served.put(taskDefinition, jobType);
                continue;
            }
            heldNowhere.add(taskDefinition);
        }
        report(workflowModuleId, bpmnProcessId, scopedProcessId, served, types, subscribedBefore, userTasks);
        warnAboutWhatIsNotServed(scope, scopedProcessId, heldNowhere, sharedWithATask);
        return new DeclaredProcess(bpmnProcessId, scopedProcessId, served, types.startReports(), types
                .endMarkers(), userTasks);
    }

    // a marker needs no task definition, so the held models are read for the markers of an id whose
    // methods name none, see decisions 46 and 52 in the repository's DECISIONS.md
    private HeldTypes markersHeld(
        final String workflowModuleId,
        final String scope,
        final String scopedProcessId,
        final boolean startsAreHeard,
        final boolean endsMayBeReported
    ) {
        try {
            return heldTypes(workflowModuleId, scopedProcessId, startsAreHeard, endsMayBeReported);
        } catch (final RuntimeException e) {
            log.debug("ZenBPM[{}]: the models the engine holds as '{}' could not be read", adapterId, scopedProcessId,
                    e);
            findings.warn(StartupTopic.INFRASTRUCTURE, scope, """
                    The models the engine holds as '%s' could not be read (%s), so the %s they may carry are not \
                    served. Where the engine did not answer, check that it does; the next start of the application \
                    reads them again.""".formatted(scopedProcessId, ZenBpmErrors.withoutAdapterId(adapterId, e),
                    markersOf(startsAreHeard, endsMayBeReported)));
            return new HeldTypes(Set.of(), Set.of(), Map.of(), Map.of());
        }
    }

    private static String markersServedAllTheSame(
        final boolean startsAreHeard,
        final boolean endsMayBeReported
    ) {
        if (!startsAreHeard && !endsMayBeReported) {
            return "";
        }
        return """
                 The %s of the models the engine holds under that id are served all the same, because they need no \
                task definition.""".formatted(markersOf(startsAreHeard, endsMayBeReported));
    }

    private static String markersOf(
        final boolean startsAreHeard,
        final boolean endsMayBeReported
    ) {
        if (startsAreHeard && endsMayBeReported) {
            return "start listeners and end markers";
        }
        return startsAreHeard ? "start listeners" : "end markers";
    }

    // the types the held models give to a user task of the task definition: its scoped type, and
    // the engine's default type where the task definition is that default, because a user task
    // without a task definition keeps it unscoped while one which names it is scoped
    private static List<String> userTaskTypesOf(
        final String taskDefinition,
        final String jobType,
        final HeldTypes types
    ) {
        return Stream
                .of(jobType, ZenBpmModelReader.DEFAULT_USER_TASK_TYPE)
                .distinct()
                .filter(userTaskType -> userTaskType.equals(jobType) || userTaskType.equals(taskDefinition))
                .filter(types.userTaskTypes()::contains)
                .toList();
    }

    // every version, because the workflows still running under the id run on old ones as well; a
    // task which names no task definition is served elsewhere and gives no type
    private HeldTypes heldTypes(
        final String workflowModuleId,
        final String scopedProcessId,
        final boolean startsAreHeard,
        final boolean endsMayBeReported
    ) {
        final var taskTypes = new TreeSet<String>();
        final var userTaskTypes = new TreeSet<String>();
        final var startReports = new LinkedHashMap<String, BpmsStartTrigger.Kind>();
        final var endMarkers = new LinkedHashMap<String, ZenBpmMarkerTasks.Ending>();
        final var startReportJobType = ZenBpmStartListeners.jobTypeOf(scopedProcessId);
        final var endMarkerJobType = ZenBpmMarkerTasks.endMarkerJobType(scopedProcessId);
        final var rest = factory.rest();
        for (final var version : rest.processDefinitions(scopedProcessId, false)) {
            final var bpmn = factory.heldBpmnOf(version.key());
            ZenBpmModelReader
                    .read(workflowModuleId, "version %d of process '%s'".formatted(version.version(),
                            scopedProcessId), new ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)))
                    .forEach(model -> {
                        typesOf(model.tasks(), taskTypes);
                        typesOf(model.userTasks(), userTaskTypes);
                        if (startsAreHeard) {
                            // the listeners on the start events, see decision 70 in the
                            // repository's DECISIONS.md
                            final var reporting = ZenBpmStartReports.of(model, startReportJobType);
                            model
                                    .startEvents()
                                    .stream()
                                    .filter(startEvent -> reporting.contains(startEvent.elementId()))
                                    .forEach(startEvent -> startReports.putIfAbsent(startEvent.elementId(), startEvent
                                            .kind()));
                        }
                        if (endsMayBeReported && model
                                .tasks()
                                .stream()
                                .anyMatch(task -> endMarkerJobType.equals(task.taskDefinition()))) {
                            ZenBpmMarkerTasks
                                    .endMarkersOf(model)
                                    .forEach(endMarkers::putIfAbsent);
                        }
                    });
        }
        return new HeldTypes(taskTypes, userTaskTypes, startReports, endMarkers);
    }

    private static void typesOf(
        final Collection<BpmnTaskSpec> tasks,
        final Set<String> types
    ) {
        tasks
                .stream()
                .map(BpmnTaskSpec::taskDefinition)
                .filter(Objects::nonNull)
                .forEach(types::add);
    }

    private void report(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String scopedProcessId,
        final Map<String, String> served,
        final HeldTypes types,
        final Set<String> subscribedBefore,
        final Map<String, String> userTasks
    ) {
        final var subscribed = new TreeSet<String>();
        final var sharing = new TreeSet<String>();
        served
                .values()
                .forEach(jobType -> (subscribedBefore.contains(jobType) ? sharing : subscribed).add(jobType));
        final var servedBy = new ArrayList<String>();
        if (!subscribed.isEmpty()) {
            servedBy.add("the job types %s subscribed for it".formatted(subscribed));
        }
        if (!sharing.isEmpty()) {
            servedBy.add("the job types %s which the deployed processes subscribe".formatted(sharing));
        }
        if (!types
                .startReports()
                .isEmpty()) {
            servedBy.add("the job type '%s' of the start listeners of %s".formatted(ZenBpmStartListeners
                    .jobTypeOf(scopedProcessId),
                    new TreeSet<>(types
                            .startReports()
                            .keySet())));
        }
        if (!types
                .endMarkers()
                .isEmpty()) {
            servedBy.add("the job type '%s' of the end markers of %s".formatted(ZenBpmMarkerTasks.endMarkerJobType(
                    scopedProcessId),
                    new TreeSet<>(types
                            .endMarkers()
                            .keySet())));
        }
        if (!userTasks.isEmpty()) {
            servedBy.add("""
                    the user-task poller for the task definition(s) %s, which a user task of a model held under that \
                    id carries, and which the job stream never takes, because it cannot tell a user task's job from \
                    a task's""".formatted(new TreeSet<>(userTasks.values())));
        }
        if (servedBy.isEmpty()) {
            return;
        }
        log.info("""
                ZenBPM[{}]: workflow module '{}' declares BPMN process '{}' without deploying a model under it, and \
                the engine holds it as '{}': its workflows are served by {}. A job of those workflows carries the \
                variables of its scope, and inside a multi-instance body only what the model held maps into it.""",
                adapterId, workflowModuleId, bpmnProcessId, scopedProcessId, String.join(" and ", servedBy));
    }

    // what the methods serving a declared id name and which reaches none of its workflows
    private void warnAboutWhatIsNotServed(
        final String scope,
        final String scopedProcessId,
        final Set<String> heldNowhere,
        final Set<String> sharedWithATask
    ) {
        final var notServed = new ArrayList<String>();
        if (!heldNowhere.isEmpty()) {
            notServed.add("the task definition(s) %s, which no model held under that id names".formatted(
                    heldNowhere));
        }
        if (!sharedWithATask.isEmpty()) {
            notServed.add("""
                    the tasks of the task definition(s) %s in the versions which give its type to a task, because a \
                    user task of another version carries the type, which the job stream never takes, and the \
                    user-task poller passes a task's job over""".formatted(sharedWithATask));
        }
        if (notServed.isEmpty()) {
            return;
        }
        findings.warn(StartupTopic.DEPLOYED_VERSIONS, scope,
                """
                        This BPMN process is declared without a model deployed under it, and not everything the methods \
                        serving it name reaches its workflows, which run at the engine under the id '%s'. Not served: %s. A task whose job nobody \
                        takes waits without an incident, because such a job has not failed. Name in those methods the task \
                        definitions the models held under that id give to their tasks, or keep deploying the old model \
                        under its old id until those workflows have ended."""
                        .formatted(scopedProcessId, String.join("; ",
                                notServed)));
    }

    /**
     * What serves the workflows of one process id a workflow module declares without a model.
     *
     * @param bpmnProcessId The id as the application declares it
     * @param scopedBpmnProcessId The id under which the engine holds it
     * @param jobTypes The job type which serves each task definition the methods serving the id
     *            name, as the engine knows it, empty where nothing does
     * @param startReports The start events of the held models which report their start, through
     *            a start listener, each with what triggers it, empty where none does
     * @param endMarkers The end events of the held models which carry end markers, each with how
     *            much of the workflow it ends, empty where none does
     * @param userTaskTypes The job type of a user task of a held model for each task definition the
     *            methods serving the id name, as the engine knows it, each with that task definition;
     *            empty where no held model gives one to a user task
     */
    record DeclaredProcess(
        String bpmnProcessId,
        String scopedBpmnProcessId,
        Map<String, String> jobTypes,
        Map<String, BpmsStartTrigger.Kind> startReports,
        Map<String, ZenBpmMarkerTasks.Ending> endMarkers,
        Map<String, String> userTaskTypes
    ) {
    }

    /**
     * The types the models held under one process id give to their elements.
     *
     * @param taskTypes The types of the tasks which create a job for a worker
     * @param userTaskTypes The types of the user tasks
     * @param startReports The start events of the models which report their start
     * @param endMarkers The end events of the models which carry end markers
     */
    private record HeldTypes(
        Set<String> taskTypes,
        Set<String> userTaskTypes,
        Map<String, BpmsStartTrigger.Kind> startReports,
        Map<String, ZenBpmMarkerTasks.Ending> endMarkers
    ) {
    }

}
