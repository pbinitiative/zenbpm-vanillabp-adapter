/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter;

import java.lang.reflect.Proxy;
import java.util.Set;

import io.vanillabp.integration.adapter.spi.AdapterCollaborators;
import io.vanillabp.integration.adapter.spi.NameClashAvoidanceSupport;
import io.vanillabp.integration.adapter.spi.PreCommitRegistrar;
import io.vanillabp.integration.adapter.spi.WorkflowAggregateSync;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedInvoker;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartInvoker;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskInvoker;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring;

/**
 * What the platform hands to an adapter id, for a test which builds a service of this adapter by
 * hand. Every collaborator fails the test where it is called, so a service which starts to use one
 * says so.
 */
public final class TestCollaborators {

    private TestCollaborators() {
    }

    /**
     * A complete set of collaborators, none of which may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @return The collaborators
     */
    public static AdapterCollaborators of(final String adapterId) {
        return of(adapterId, unused(NameClashAvoidanceSupport.class));
    }

    /**
     * A complete set of collaborators, of which only the scoping may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping
    ) {
        return of(adapterId, scoping, unused(WorkflowTaskWiring.class));
    }

    /**
     * A complete set of collaborators, of which only the wiring may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final WorkflowTaskWiring workflowTaskWiring
    ) {
        return of(adapterId, unused(NameClashAvoidanceSupport.class), workflowTaskWiring);
    }

    /**
     * A complete set of collaborators, of which only the scoping and the wiring may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(unused(WorkflowEndedInvoker.class))
                .bpmsInitiatedStartInvoker(unused(BpmsInitiatedStartInvoker.class))
                .build();
    }

    /**
     * A complete set of collaborators, of which only the scoping and the sync of aggregates may be
     * called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowAggregateSync The platform's sync of aggregates, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowAggregateSync workflowAggregateSync
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(unused(WorkflowTaskWiring.class))
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(workflowAggregateSync)
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(unused(WorkflowEndedInvoker.class))
                .bpmsInitiatedStartInvoker(unused(BpmsInitiatedStartInvoker.class))
                .build();
    }

    /**
     * A complete set of collaborators, of which only the scoping, the wiring and the sync of
     * aggregates may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @param workflowAggregateSync The platform's sync of aggregates, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring,
        final WorkflowAggregateSync workflowAggregateSync
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(workflowAggregateSync)
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(unused(WorkflowEndedInvoker.class))
                .bpmsInitiatedStartInvoker(unused(BpmsInitiatedStartInvoker.class))
                .build();
    }

    /**
     * A complete set of collaborators, of which the scoping, the wiring and the two invokers of the
     * lifecycle of a workflow may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @param starts The invokers of starts and ends, as the test wants them to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring,
        final TestStarts starts
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(starts.endedInvoker())
                .bpmsInitiatedStartInvoker(starts.startInvoker())
                .build();
    }

    /**
     * A complete set of collaborators which hands an invoker of ends and none of starts, of which
     * the scoping, the wiring and the invoker of ends may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @param starts The invokers whose invoker of ends is handed
     * @return The collaborators
     */
    public static AdapterCollaborators hearingEndsOnly(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring,
        final TestStarts starts
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(starts.endedInvoker())
                .build();
    }

    /**
     * A complete set of collaborators which hands an invoker of starts and none of ends, of which
     * the scoping, the wiring and the invoker of starts may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @param starts The invokers whose invoker of starts is handed
     * @return The collaborators
     */
    public static AdapterCollaborators hearingStartsOnly(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring,
        final TestStarts starts
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .bpmsInitiatedStartInvoker(starts.startInvoker())
                .build();
    }

    /**
     * A set of collaborators without the two optional invokers of the lifecycle of a workflow, as a
     * platform builds it for an application which asks for neither, of which the scoping and the
     * wiring may be called.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators withoutLifecycleInvokers(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(servingUserTasks())
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .build();
    }

    /**
     * A complete set of collaborators, of which the scoping, the wiring, the two invokers of the
     * lifecycle of a workflow and the question whether a method serves a user task may be called:
     * what the wiring of a process with user tasks meets.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskWiring The platform's wiring, as the test wants it to answer
     * @param starts The invokers of starts and ends, as the test wants them to answer
     * @param workflowTaskInvoker The platform's core, as the test wants it to answer
     * @return The collaborators
     */
    public static AdapterCollaborators of(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskWiring workflowTaskWiring,
        final TestStarts starts,
        final WorkflowTaskInvoker workflowTaskInvoker
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(workflowTaskWiring)
                .workflowTaskInvoker(workflowTaskInvoker)
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(starts.endedInvoker())
                .bpmsInitiatedStartInvoker(starts.startInvoker())
                .build();
    }

    /**
     * The platform's core as the wiring of a process meets it: it answers whether a method serves a
     * user task, by its task definition or its element id, and nothing else may be called.
     *
     * @param served The task definitions and element ids a method serves
     * @return The core
     */
    public static WorkflowTaskInvoker servingUserTasks(final String... served) {
        final var servedOnes = Set.of(served);
        return (WorkflowTaskInvoker) Proxy.newProxyInstance(TestCollaborators.class.getClassLoader(), new Class<?>[]{
                WorkflowTaskInvoker.class
        }, (
            proxy,
            method,
            arguments) -> {
            if ("workflowTaskHandlerExists".equals(method.getName())) {
                return servedOnes.contains((String) arguments[2]);
            }
            throw new AssertionError("WorkflowTaskInvoker.%s is not expected to be called".formatted(method
                    .getName()));
        });
    }

    /**
     * A complete set of collaborators, of which only the scoping and the invoker of tasks may be
     * called: what the handler of a job meets.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskInvoker The platform's core as a job handler calls it
     * @return The collaborators
     */
    public static AdapterCollaborators withInvoker(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskInvoker workflowTaskInvoker
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(unused(WorkflowTaskWiring.class))
                .workflowTaskInvoker(workflowTaskInvoker)
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(unused(WorkflowEndedInvoker.class))
                .bpmsInitiatedStartInvoker(unused(BpmsInitiatedStartInvoker.class))
                .build();
    }

    /**
     * A complete set of collaborators, of which only the scoping, the invoker of tasks and the
     * invoker of starts may be called: what the handlers of a workflow module's jobs meet.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskInvoker The platform's core as a job handler calls it
     * @param bpmsInitiatedStartInvoker The platform's core as the handler of a start listener calls it
     * @return The collaborators
     */
    public static AdapterCollaborators withInvokers(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskInvoker workflowTaskInvoker,
        final BpmsInitiatedStartInvoker bpmsInitiatedStartInvoker
    ) {
        return withInvokers(adapterId, scoping, workflowTaskInvoker, bpmsInitiatedStartInvoker, unused(
                WorkflowEndedInvoker.class));
    }

    /**
     * A complete set of collaborators, of which only the scoping and the three invokers may be
     * called: what the handlers of a workflow module's jobs meet, the handler of an end marker
     * included.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowTaskInvoker The platform's core as a job handler calls it
     * @param bpmsInitiatedStartInvoker The platform's core as the handler of a start listener calls it
     * @param workflowEndedInvoker The platform's core as the handler of an end marker calls it
     * @return The collaborators
     */
    public static AdapterCollaborators withInvokers(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowTaskInvoker workflowTaskInvoker,
        final BpmsInitiatedStartInvoker bpmsInitiatedStartInvoker,
        final WorkflowEndedInvoker workflowEndedInvoker
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(unused(WorkflowTaskWiring.class))
                .workflowTaskInvoker(workflowTaskInvoker)
                .scoping(scoping)
                .workflowAggregateSync(unused(WorkflowAggregateSync.class))
                .preCommitRegistrar(unused(PreCommitRegistrar.class))
                .workflowEndedInvoker(workflowEndedInvoker)
                .bpmsInitiatedStartInvoker(bpmsInitiatedStartInvoker)
                .build();
    }

    /**
     * A complete set of collaborators, of which the scoping, the sync of aggregates and the hook
     * before a commit may be called: what the handlers of a task meet.
     *
     * @param adapterId The adapter id they are handed to
     * @param scoping The platform's name-clash scoping, as the test wants it to answer
     * @param workflowAggregateSync The platform's sync of aggregates, as the test wants it to answer
     * @param preCommitRegistrar Where a check before the commit is handed, as the test wants it
     * @return The collaborators
     */
    public static AdapterCollaborators withPreCommitRegistrar(
        final String adapterId,
        final NameClashAvoidanceSupport scoping,
        final WorkflowAggregateSync workflowAggregateSync,
        final PreCommitRegistrar preCommitRegistrar
    ) {
        return AdapterCollaborators
                .forAdapter(adapterId)
                .workflowTaskWiring(unused(WorkflowTaskWiring.class))
                .workflowTaskInvoker(unused(WorkflowTaskInvoker.class))
                .scoping(scoping)
                .workflowAggregateSync(workflowAggregateSync)
                .preCommitRegistrar(preCommitRegistrar)
                .workflowEndedInvoker(unused(WorkflowEndedInvoker.class))
                .bpmsInitiatedStartInvoker(unused(BpmsInitiatedStartInvoker.class))
                .build();
    }

    private static <T> T unused(final Class<T> type) {
        return type.cast(Proxy.newProxyInstance(TestCollaborators.class.getClassLoader(), new Class<?>[]{
                type
        }, (
            proxy,
            method,
            arguments) -> {
            throw new AssertionError("%s.%s is not expected to be called".formatted(type.getSimpleName(), method
                    .getName()));
        }));
    }

}
