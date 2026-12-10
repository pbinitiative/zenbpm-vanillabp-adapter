/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.client;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.KEY_NOBODY_HOLDS;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.KEY_OF_A_PARTITION_OF_A_LARGER_CLUSTER;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.KEY_OF_NO_PARTITION;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.eventually;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.fixture;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.start;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.uniqueBusinessKey;
import static org.pbinitiative.zenbpmadapter.client.ContractFixtures.waitingJobOf;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pbinitiative.zenbpmadapter.client.api.CreateInstanceRequest;
import org.pbinitiative.zenbpmadapter.client.api.JobRef;
import org.pbinitiative.zenbpmadapter.client.api.ProcessInstanceRef;
import org.pbinitiative.zenbpmadapter.test.EngineUnderTest;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The statuses of the README's table "Which phase-two failures are repeated" which the pinned
 * engine can be made to answer, each read by {@link ZenBpmErrors} as the table says. What the
 * table says about a failure built by hand is {@link ZenBpmErrorsTest}.
 */
@ExtendWith(SuppressOutputExtension.class)
@Testcontainers(disabledWithoutDocker = true)
class ZenBpmErrorsIT {

    private static final String ADAPTER_ID = "errors";

    /**
     * One byte more than the engine takes in a request by default (<code>MaxRequestBodyBytes</code>,
     * 10 MiB).
     */
    private static final int MORE_THAN_THE_ENGINE_TAKES = (10 * 1024 * 1024) + 1;

    /**
     * More than the gRPC between the engine's nodes passes on by default (4 MiB), and less than the
     * engine takes in a request.
     */
    private static final int MORE_THAN_THE_NODES_PASS = 5 * 1024 * 1024;

    @Container
    private static final EngineUnderTest ENGINE = new EngineUnderTest();

    private static ZenBpmRestClient client;

    @BeforeAll
    static void deployTheFixture() {
        final var configuration = new ZenBpmAdapterConfiguration();
        configuration.setRestAddress(ENGINE.restAddress());
        client = new ZenBpmRestClient(ADAPTER_ID, configuration);
        client.deployBpmn(fixture("contract-task.bpmn"));
    }

    @AfterAll
    static void closeTheClient() {
        client.close();
    }

    @Test
    @DisplayName("A job the engine does not hold is gone, for a completion, a failure and a lock extension")
    void aJobTheEngineDoesNotHoldIsGone() {
        final var completion = assertThrows(ZenBpmApiException.class, () -> client.completeJob(KEY_NOBODY_HOLDS,
                null));
        final var failure = assertThrows(ZenBpmApiException.class, () -> client.failJob(KEY_NOBODY_HOLDS, null,
                null));
        final var extension = assertThrows(ZenBpmApiException.class, () -> client.extendJobLock(KEY_NOBODY_HOLDS,
                "errors-node-1", Duration.ofMinutes(1)));

        assertAll(
                () -> assertEquals(404, completion.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(completion)),
                () -> assertEquals(404, failure.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(failure)),
                () -> assertEquals(404, extension.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(extension)),
                () -> assertFalse(ZenBpmErrors.lockLost(extension)));
    }

    @Test
    @DisplayName("A job which failed with an incident is gone for a completion and for a failure")
    void aJobWhichFailedWithAnIncidentIsGone() {
        final var job = waitingJobOf(client, start(client, uniqueBusinessKey()));
        client.failJob(job.key(), "errors-nobody-catches", null);
        eventually(() -> client
                .job(job.key())
                .filter(failed -> failed.state() == JobRef.State.FAILED));

        final var completion = assertThrows(ZenBpmApiException.class, () -> client.completeJob(job.key(), null));
        final var failure = assertThrows(ZenBpmApiException.class, () -> client.failJob(job.key(), null, null));

        assertAll(
                () -> assertEquals(409, completion.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(completion)),
                () -> assertEquals(409, failure.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(failure)));
    }

    @Test
    @DisplayName("The lock of a job nobody received over the job stream is lost, and the job is not gone")
    void theLockOfAJobNeverDeliveredIsLost() {
        final var job = waitingJobOf(client, start(client, uniqueBusinessKey()));

        final var extension = assertThrows(ZenBpmApiException.class, () -> client.extendJobLock(job.key(),
                "errors-node-1", Duration.ofMinutes(1)));

        assertAll(
                () -> assertEquals(409, extension.getStatus()),
                () -> assertTrue(ZenBpmErrors.lockLost(extension)),
                () -> assertFalse(ZenBpmErrors.isGoneJob(extension)),
                () -> assertTrue(ZenBpmErrors.isRepeatable(extension)));
    }

    @Test
    @DisplayName("A message nothing waits for is read as nobody waits, and is repeatable")
    void aMessageNothingWaitsForIsReadAsNobodyWaits() {
        final var publication = assertThrows(ZenBpmApiException.class, () -> client.publishMessage("contract-paid",
                uniqueBusinessKey(), null));

        assertAll(
                () -> assertEquals(404, publication.getStatus()),
                () -> assertTrue(ZenBpmErrors.nobodyWaits(publication)),
                () -> assertFalse(ZenBpmErrors.isGoneJob(publication)),
                () -> assertTrue(ZenBpmErrors.isRepeatable(publication)));
    }

    @Test
    @DisplayName("A start the engine refuses as a request is permanent")
    void aRefusedStartIsPermanent() {
        final var start = assertThrows(ZenBpmApiException.class, () -> client.createInstance(CreateInstanceRequest
                .latestVersionOf("contract-task")
                .withHistoryTimeToLive("not a time to live")));

        assertAll(
                () -> assertEquals(400, start.getStatus()),
                () -> assertTrue(ZenBpmErrors.permanentFailure(start)),
                () -> assertFalse(ZenBpmErrors.isRepeatable(start)));
    }

    @Test
    @DisplayName("A start of a process the engine does not hold is a 404, and permanent")
    void aStartOfAProcessTheEngineDoesNotHoldIsPermanent() {
        final var start = assertThrows(ZenBpmApiException.class, () -> client.createInstance(CreateInstanceRequest
                .latestVersionOf("errors-never-deployed")));

        assertAll(
                () -> assertEquals(404, start.getStatus()),
                () -> assertTrue(ZenBpmErrors.permanentFailure(start)),
                () -> assertFalse(ZenBpmErrors.isRepeatable(start)));
    }

    @Test
    @DisplayName("A start of a process an operator archived is a 409, and permanent; its model sent again is refused as archived, and a changed one is a new version which starts again")
    void aStartOfAnArchivedProcessIsPermanent() throws IOException, InterruptedException {
        final var bpmn = new String(fixture("contract-task.bpmn"), StandardCharsets.UTF_8)
                .replace("contract-task", "errors-archived")
                .getBytes(StandardCharsets.UTF_8);
        final var key = client
                .deployBpmn(bpmn)
                .key();
        final var process = client
                .processDefinition(key)
                .bpmnProcessId();
        archive(key);

        final var start = assertThrows(ZenBpmApiException.class, () -> client.createInstance(CreateInstanceRequest
                .latestVersionOf(process)));
        final var deployment = assertThrows(ZenBpmApiException.class, () -> client.deployBpmn(bpmn));
        final var changed = client.deployBpmn(new String(bpmn, StandardCharsets.UTF_8)
                .replace("</bpmn:process>", "<bpmn:documentation>changed</bpmn:documentation></bpmn:process>")
                .getBytes(StandardCharsets.UTF_8));
        final var startedAgain = client.createInstance(CreateInstanceRequest.latestVersionOf(process));

        assertAll(
                () -> assertEquals(409, start.getStatus()),
                () -> assertTrue(ZenBpmErrors.permanentFailure(start)),
                () -> assertFalse(ZenBpmErrors.refusedAsArchived(start)),
                () -> assertTrue(ZenBpmErrors.refusedAsArchived(deployment)),
                () -> assertTrue(client
                        .processDefinition(key)
                        .archived()),
                () -> assertTrue(changed.created()),
                () -> assertFalse(client
                        .processDefinition(changed.key())
                        .archived()),
                () -> assertEquals(2, startedAgain.version()));
    }

    @Test
    @DisplayName("The archival of a process cancels a workflow started on its own, and leaves one a call activity of another process started, which runs to its end")
    void theArchivalLeavesAWorkflowAnotherProcessCalled() throws IOException, InterruptedException {
        final var called = client
                .deployBpmn(processAround("errors-called",
                        """
                                <bpmn:userTask id="Between"><bpmn:incoming>ToBetween</bpmn:incoming><bpmn:outgoing>ToEnd</bpmn:outgoing></bpmn:userTask>"""))
                .key();
        client.deployBpmn(processAround("errors-calling", """
                <bpmn:callActivity id="Between">
                  <bpmn:extensionElements><zenbpm:calledElement processId="errors-called" /></bpmn:extensionElements>
                  <bpmn:incoming>ToBetween</bpmn:incoming><bpmn:outgoing>ToEnd</bpmn:outgoing>
                </bpmn:callActivity>"""));
        final var onItsOwn = client
                .createInstance(CreateInstanceRequest.latestVersionOf("errors-called"))
                .key();
        final var calling = client
                .createInstance(CreateInstanceRequest.latestVersionOf("errors-calling"))
                .key();
        final var child = eventually(() -> client
                .children(calling)
                .stream()
                .findFirst()).key();
        final var task = eventually(() -> client
                .jobsOf(child)
                .stream()
                .findFirst()).key();

        archive(called);
        final var cancelled = stateOnceEnded(onItsOwn);
        final var stateOfTheChild = client
                .instance(child)
                .orElseThrow()
                .state();
        client.completeJob(task, null);

        assertAll(
                () -> assertEquals(ProcessInstanceRef.State.TERMINATED, cancelled),
                () -> assertEquals(ProcessInstanceRef.State.ACTIVE, stateOfTheChild),
                () -> assertEquals(ProcessInstanceRef.State.COMPLETED, stateOnceEnded(child)),
                () -> assertEquals(ProcessInstanceRef.State.COMPLETED, stateOnceEnded(calling)));
    }

    /**
     * The engine takes a request of up to 10 MiB, but hands a start on to a partition over a gRPC
     * call which keeps gRPC's default limit of 4 MiB, and answers what that call refused with
     * <code>500</code>. So such a start reads as repeatable and is refused the same way every time.
     * When the engine answers it with <code>413</code> or takes it, this test fails, and the
     * adapter's reading of it can change.
     */
    @Test
    @DisplayName("A start whose variables are larger than the engine passes between its nodes is a 500, and repeatable")
    void aStartLargerThanTheEnginePassesOnIsRepeatable() {
        final var start = assertThrows(ZenBpmApiException.class, () -> client.createInstance(CreateInstanceRequest
                .latestVersionOf("contract-task")
                .withBusinessKey(uniqueBusinessKey())
                .withVariables(
                        Map.of("orderId", uniqueBusinessKey(), "payload", "x".repeat(MORE_THAN_THE_NODES_PASS)))));

        assertAll(
                () -> assertEquals(500, start.getStatus()),
                () -> assertTrue(ZenBpmErrors.isRepeatable(start)));
    }

    @Test
    @DisplayName("A request larger than the engine takes is permanent")
    void aRequestLargerThanTheEngineTakesIsPermanent() {
        final var deployment = assertThrows(ZenBpmApiException.class, () -> client.deployBpmn(
                new byte[MORE_THAN_THE_ENGINE_TAKES]));

        assertAll(
                () -> assertEquals(413, deployment.getStatus()),
                () -> assertTrue(ZenBpmErrors.permanentFailure(deployment)));
    }

    @ParameterizedTest(name = "key {0}")
    @ValueSource(longs = {
            KEY_OF_NO_PARTITION, KEY_OF_A_PARTITION_OF_A_LARGER_CLUSTER
    })
    @DisplayName("A job of a partition the engine does not have is gone, for a completion, a failure and a lock extension: partition 0, which holds what every partition shares, and a partition of a larger cluster")
    void aJobOfAPartitionTheEngineDoesNotHaveIsGone(final long key) {
        final var completion = assertThrows(ZenBpmApiException.class, () -> client.completeJob(key, null));
        final var failure = assertThrows(ZenBpmApiException.class, () -> client.failJob(key, null, null));
        final var extension = assertThrows(ZenBpmApiException.class, () -> client.extendJobLock(key, "errors-node-1",
                Duration.ofMinutes(1)));

        assertAll(
                () -> assertEquals(404, completion.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(completion)),
                () -> assertFalse(ZenBpmErrors.isUnavailable(completion)),
                () -> assertEquals(404, failure.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(failure)),
                () -> assertEquals(404, extension.getStatus()),
                () -> assertTrue(ZenBpmErrors.isGoneJob(extension)),
                () -> assertFalse(ZenBpmErrors.lockLost(extension)));
    }

    // as an operator does; the adapter never archives a process
    private static void archive(final long processDefinitionKey) throws IOException, InterruptedException {
        try (var operator = HttpClient.newHttpClient()) {
            final var answer = operator.send(HttpRequest
                    .newBuilder(URI.create("%s/v1/process-definitions/%d/archive".formatted(ENGINE.restAddress(),
                            processDefinitionKey)))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, answer.statusCode(), answer::body);
        }
    }

    private static ProcessInstanceRef.State stateOnceEnded(final long instanceKey) {
        return eventually(() -> client
                .instance(instanceKey)
                .filter(instance -> instance.state() != ProcessInstanceRef.State.ACTIVE)).state();
    }

    // a process whose one element between its start and its end is the given one, with the id 'Between'
    private static byte[] processAround(
        final String processId,
        final String element
    ) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                    xmlns:zenbpm="http://zenbpm.pbinitiative.org/1.0" id="Definitions_%1$s">
                  <bpmn:process id="%1$s" isExecutable="true">
                    <bpmn:startEvent id="Start"><bpmn:outgoing>ToBetween</bpmn:outgoing></bpmn:startEvent>
                    %2$s
                    <bpmn:endEvent id="End"><bpmn:incoming>ToEnd</bpmn:incoming></bpmn:endEvent>
                    <bpmn:sequenceFlow id="ToBetween" sourceRef="Start" targetRef="Between" />
                    <bpmn:sequenceFlow id="ToEnd" sourceRef="Between" targetRef="End" />
                  </bpmn:process>
                </bpmn:definitions>
                """
                .formatted(processId, element)
                .getBytes(StandardCharsets.UTF_8);
    }

}
