/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Adapted for zenbpm-vanillabp-adapter from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpmadapter.client;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.pbinitiative.zenbpmadapter.ZenBpmDeployedProcesses;
import org.pbinitiative.zenbpmadapter.ZenBpmHeldModels;
import org.pbinitiative.zenbpmadapter.ZenBpmInstanceCache;
import org.pbinitiative.zenbpmadapter.client.api.EngineStatus;

import lombok.extern.slf4j.Slf4j;

/**
 * Everything one adapter id needs to talk to its engine: the REST client, the job stream and the
 * executor the handlers run on. The platform builds one factory per configured adapter id while
 * the application starts, and closes it when the application stops.
 * <p>
 * A factory of a complete configuration builds its clients at once, so a client which cannot be
 * built fails the start and not the first call. Building them contacts nothing: the REST client
 * connects with its first call, and the job stream with its first subscription. A factory of an
 * adapter id which is not configured, or which boots degraded, builds nothing and keeps the
 * message of the validation: every client it is asked for throws that message, so the adapter
 * refuses its work with the words which say what to configure.
 * <p>
 * The workflow modules register a hook while their job types are subscribed. On every path of the
 * platforms the module stops itself before the factory is closed. Where that did not happen,
 * {@link #close()} runs the hooks first and logs a WARN. The reason: a stream closed under open
 * subscriptions hands their jobs to another client at once, while the module's handlers may still
 * run them. The hooks run without a lock of the factory held, so a hook may wait for the module's
 * own stop, which removes its hook meanwhile. A module which starts once {@link #close()} began is
 * refused, because nothing would stop it.
 * <p>
 * Each field has an accessor of its own and no Lombok getter on the class, see decision 13 in the
 * repository's DECISIONS.md.
 */
@Slf4j
@SuppressWarnings("LombokGetterMayBeUsed")
public class ZenBpmClientFactory implements AutoCloseable {

    private final String adapterId;

    private final ZenBpmAdapterConfiguration configuration;

    /**
     * Why this factory has no clients; <code>null</code> where it has them.
     */
    private final String unconfiguredMessage;

    private final String clientId;

    private final ZenBpmRestClient rest;

    private final ZenBpmJobStream stream;

    private final ZenBpmExecutor executor;

    private final ZenBpmInstanceCache instances;

    /**
     * The engine's address as the clients were built with it; <code>null</code> where the
     * factory has no clients. The configuration is mutable, so closing does not read it again.
     */
    private final URI engineAddress;

    /**
     * The workflow modules whose job types are subscribed right now, and per module the
     * registrations of the hooks which stop them, in the order they were registered. Guarded by
     * <code>this</code>.
     */
    private final Map<String, List<Registration>> openWorkflowModules = new LinkedHashMap<>();

    /**
     * What the engine wait of this adapter id found. A lock of its own, not <code>this</code>, so a
     * wait does not hold up {@link #close()}.
     */
    private final ZenBpmEngineWait.Memory engineWait = new ZenBpmEngineWait.Memory();

    /**
     * Whether the engine's version and commit were logged, or are being logged.
     */
    private final AtomicBoolean environmentLogged = new AtomicBoolean();

    /**
     * What the deployments of this start brought to the engine.
     */
    private final ZenBpmDeployedProcesses deployedProcesses = new ZenBpmDeployedProcesses();

    /**
     * The models of the definitions the engine holds, as this application read them.
     */
    private final ZenBpmHeldModels heldModels = new ZenBpmHeldModels();

    /**
     * What the engine reported about itself when it was asked at startup.
     */
    private volatile EngineStatus engineStatusAtStart;

    private volatile RuntimeException engineStatusFailureAtStart;

    /**
     * Whether {@link #close()} began. Guarded by <code>this</code>.
     */
    private boolean closed;

    /**
     * The factory of an adapter id whose configuration is complete. Builds the REST client, the
     * job stream and the executor, and contacts nothing.
     *
     * @param adapterId The adapter id
     * @param configuration A configuration which {@link ZenBpmAdapterConfiguration#validate} found
     *            complete
     * @param applicationName The application's name as the platform knows it, the first part of
     *            a derived client id
     * @throws IllegalStateException Where the application's protobuf runtime cannot run the job
     *             stream, see {@link ProtobufRuntimeCheck}
     */
    public ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final Supplier<String> applicationName
    ) {
        this(adapterId, configuration, configuration.clientIdInUse(adapterId, applicationName));
    }

    private ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String clientId
    ) {
        this(adapterId, configuration, clientId, ZenBpmExecutor.of(adapterId, ZenBpmExecutionModel
                .resolve(adapterId, configuration)));
    }

    // the stream before the REST client: the stream is what refuses an unfit protobuf runtime, and
    // the HTTP client starts a thread of its own as soon as it is built
    private ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String clientId,
        final ZenBpmExecutor executor
    ) {
        this(adapterId, configuration, clientId, executor, new ZenBpmJobStream(adapterId, configuration, clientId, executor
                .timing()));
    }

    private ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String clientId,
        final ZenBpmExecutor executor,
        final ZenBpmJobStream stream
    ) {
        this(adapterId, configuration, clientId, new ZenBpmRestClient(adapterId, configuration), stream, executor);
    }

    /**
     * A factory of clients which were built elsewhere, so a test can watch what the factory does
     * with them.
     */
    ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String clientId,
        final ZenBpmRestClient rest,
        final ZenBpmJobStream stream,
        final ZenBpmExecutor executor
    ) {
        this(adapterId, configuration, null, clientId, rest, stream, executor);
    }

    private ZenBpmClientFactory(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String unconfiguredMessage,
        final String clientId,
        final ZenBpmRestClient rest,
        final ZenBpmJobStream stream,
        final ZenBpmExecutor executor
    ) {
        this.adapterId = adapterId;
        this.configuration = configuration;
        this.unconfiguredMessage = unconfiguredMessage;
        this.clientId = clientId;
        this.rest = rest;
        this.stream = stream;
        this.executor = executor;
        this.instances = rest == null ? null : new ZenBpmInstanceCache(rest, configuration
                .getInstanceCacheMaxEntries());
        this.engineAddress = rest == null ? null : configuration.engineAddress();
    }

    /**
     * The factory of an adapter id which is not configured, or whose configuration lets the
     * application boot degraded. It builds no client, and every client it is asked for throws the
     * message.
     *
     * @param adapterId The adapter id
     * @param configuration The configuration as the platform read it, never <code>null</code>:
     *            an adapter id which sets nothing but its type has one with every key unset
     * @param message The message of the validation, which names the keys to set or correct
     * @return The factory
     */
    public static ZenBpmClientFactory unconfigured(
        final String adapterId,
        final ZenBpmAdapterConfiguration configuration,
        final String message
    ) {
        return new ZenBpmClientFactory(adapterId, Objects.requireNonNull(configuration, "configuration"), Objects
                .requireNonNull(message, "message"), null, null, null, null);
    }

    /**
     * The adapter id this factory belongs to.
     *
     * @return The adapter id
     */
    public String getAdapterId() {
        return adapterId;
    }

    /**
     * The configuration of the adapter id at the adapter level.
     *
     * @return The configuration
     */
    public ZenBpmAdapterConfiguration configuration() {
        return configuration;
    }

    /**
     * Whether this factory has clients. Where it has none, {@link #unconfiguredMessage()} says
     * why.
     *
     * @return <code>false</code> for an adapter id which is not configured or boots degraded
     */
    public boolean isConfigured() {
        return unconfiguredMessage == null;
    }

    /**
     * Why this factory has no clients.
     *
     * @return The message of the validation, empty where the factory has clients
     */
    public Optional<String> unconfiguredMessage() {
        return Optional.ofNullable(unconfiguredMessage);
    }

    /**
     * The client id the engine knows this adapter id's job stream by.
     *
     * @return The client id
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     */
    public String clientId() {
        requireConfigured();
        return clientId;
    }

    /**
     * The REST client of this adapter id.
     *
     * @return The client
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     */
    public ZenBpmRestClient rest() {
        requireConfigured();
        return rest;
    }

    /**
     * The job stream of this adapter id.
     *
     * @return The stream
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     */
    public ZenBpmJobStream stream() {
        requireConfigured();
        return stream;
    }

    /**
     * The threads of this adapter id: the handler slots and the timing threads the job stream
     * runs on.
     *
     * @return The executor
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     */
    public ZenBpmExecutor executor() {
        requireConfigured();
        return executor;
    }

    /**
     * What the engine said about the process instances of this adapter id, which every service of
     * the adapter id reads through this factory, bounded by <code>instance-cache-max-entries</code>.
     *
     * @return The cache
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     */
    public ZenBpmInstanceCache instances() {
        requireConfigured();
        return instances;
    }

    /**
     * What the deployments of this start brought to the engine of this adapter id, and which
     * workflow module serves which process, which every service of the adapter id reads through
     * this factory. It needs no client, so an adapter id without clients has one as well, which
     * learns the processes the workflow modules serve and no deployment.
     *
     * @return The deployed processes
     */
    public ZenBpmDeployedProcesses deployedProcesses() {
        return deployedProcesses;
    }

    /**
     * The BPMN of a definition the engine holds, as the engine holds it: the one a deployment of
     * this start got back, or the one read before for another question, or else read from the
     * engine (<code>GET /v1/process-definitions/{key}</code>) and kept, see {@link ZenBpmHeldModels}.
     *
     * @param key The definition key
     * @return The BPMN
     * @throws IllegalStateException With the message of the validation where the factory has no
     *             clients
     * @throws RuntimeException Where the engine could not be asked, with status 404 where it holds
     *             no such definition
     */
    public String heldBpmnOf(final long key) {
        final var deployed = deployedProcesses.xmlOf(key);
        if (deployed.isPresent()) {
            return deployed.get();
        }
        return heldModels.bpmnOf(key, definitionKey -> rest()
                .processDefinition(definitionKey)
                .bpmnData());
    }

    /**
     * The models of the definitions the engine holds, which this application read.
     *
     * @return The models
     */
    public ZenBpmHeldModels heldModels() {
        return heldModels;
    }

    /**
     * What the engine reported about itself when {@link ZenBpmEnvironmentInfo} asked it at
     * startup. It is not asked again: the health check reports these values beside its own
     * answer, which may be younger.
     *
     * @return Version, commit and nodes; empty before the engine was asked or where it did not
     *         answer
     */
    public Optional<EngineStatus> engineStatusAtStart() {
        return Optional.ofNullable(engineStatusAtStart);
    }

    /**
     * Why the engine did not say what it runs when {@link ZenBpmEnvironmentInfo} asked it at
     * startup.
     *
     * @return The failure of the read; empty before the engine was asked or where it answered
     */
    public Optional<RuntimeException> engineStatusFailureAtStart() {
        return Optional.ofNullable(engineStatusFailureAtStart);
    }

    /**
     * Registers the hook which stops a workflow module whose job types are subscribed now. The
     * module registers it before it subscribes, so a refusal leaves nothing subscribed.
     *
     * @param workflowModuleId The workflow module
     * @param shutdown How to stop it where the factory is closed before it stopped itself
     * @return What removes this hook again once the module stopped: one registration per call,
     *         also where one hook object is registered twice
     * @throws IllegalStateException Where {@link #close()} began: nothing would run the hook
     */
    public synchronized WorkflowModuleShutdownRegistration workflowModuleStarted(
        final String workflowModuleId,
        final WorkflowModuleShutdown shutdown
    ) {
        Objects.requireNonNull(workflowModuleId, "workflowModuleId");
        Objects.requireNonNull(shutdown, "shutdown");
        if (closed) {
            throw new IllegalStateException(
                    "ZenBPM adapter '%s': workflow module '%s' cannot start, because the clients of the adapter id are closed or being closed while the application stops."
                            .formatted(adapterId, workflowModuleId));
        }
        final var registration = new Registration(workflowModuleId, shutdown);
        openWorkflowModules
                .computeIfAbsent(workflowModuleId, module -> new ArrayList<>())
                .add(registration);
        return registration;
    }

    /**
     * The workflow modules of this adapter id which registered a hook and did not remove it.
     *
     * @return The workflow module ids
     */
    public synchronized Set<String> getOpenWorkflowModules() {
        return Set.copyOf(openWorkflowModules.keySet());
    }

    /**
     * Stops what the factory built, in this order: the workflow modules which did not stop
     * themselves (logged at WARN), the job stream, the executor and the REST client. The executor
     * takes no new handler and does not wait for the running ones: the platform's drain waited
     * <code>shutdown-grace</code> for them already. Where one of them fails, an {@link Error}
     * included, the others are closed all the same, and the first failure is thrown with the
     * later ones suppressed. Closing twice does nothing the second time, and a second
     * <code>close()</code> on another thread does not wait for the first one to finish.
     */
    @Override
    public void close() {
        final Map<String, List<Registration>> notStopped;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            notStopped = new LinkedHashMap<>(openWorkflowModules);
            openWorkflowModules.clear();
        }
        if (!isConfigured()) {
            closeEach(() -> stopWorkflowModulesWhichDidNotStop(notStopped));
            return;
        }
        closeEach(() -> stopWorkflowModulesWhichDidNotStop(notStopped), stream::close, executor::shutdown, () -> {
            log.info("ZenBPM[{}]: closing the REST client of the engine at {}", adapterId, engineAddress);
            rest.close();
        });
    }

    /**
     * Whether {@link #close()} began.
     *
     * @return <code>true</code> from the start of the first {@link #close()} on
     */
    synchronized boolean isClosed() {
        return closed;
    }

    /**
     * What the engine wait of this adapter id found, kept for its later workflow modules.
     *
     * @return The memory of {@link ZenBpmEngineWait}
     */
    ZenBpmEngineWait.Memory engineWait() {
        return engineWait;
    }

    /**
     * Runs the logging of the engine's version and commit once per adapter id.
     *
     * @param logging Answers what the engine reported, or <code>null</code> where it did not
     *            answer
     */
    void logTheEnvironmentOnce(final Supplier<EngineStatus> logging) {
        if (environmentLogged.compareAndSet(false, true)) {
            engineStatusAtStart = logging.get();
        }
    }

    /**
     * Keeps why the engine did not say what it runs, for the deployment which asks for its
     * features, see {@link ZenBpmEngineFeatures}.
     *
     * @param failure The failure of the read of <code>GET /system/status</code>
     */
    void statusUnreadableAtStart(final RuntimeException failure) {
        engineStatusFailureAtStart = failure;
    }

    private void requireConfigured() {
        if (unconfiguredMessage != null) {
            throw new IllegalStateException(unconfiguredMessage);
        }
    }

    // by identity: a registration removes itself and no other, also where another one holds the
    // same hook object
    private synchronized void removeShutdownHook(final Registration registration) {
        final var registrations = openWorkflowModules.get(registration.workflowModuleId);
        if (registrations == null) {
            return;
        }
        registrations.removeIf(registered -> registered == registration);
        if (registrations.isEmpty()) {
            openWorkflowModules.remove(registration.workflowModuleId);
        }
    }

    // the backstop: a module the platform did not stop is stopped here, while the stream and the
    // REST client are still open, so its handlers can still complete what they run
    private void stopWorkflowModulesWhichDidNotStop(final Map<String, List<Registration>> pending) {
        if (pending.isEmpty()) {
            return;
        }
        log.warn(
                "ZenBPM[{}]: the clients are being closed while the workflow module(s) '{}' still subscribe their job types, so the shutdown of the application did not stop their workflow processing. They are stopped now, before the job stream: a stream closed under them hands their jobs to other clients while their handlers may still run them. Report this as a defect of the platform wiring: on both platforms the lifecycle stops the modules first.",
                adapterId, String.join("', '", pending.keySet()));
        pending.forEach((
            module,
            registered) -> {
            // what was registered last stops first, so an extension's subscriptions end before
            // the adapter's own
            final var hooks = new ArrayList<>(registered);
            Collections.reverse(hooks);
            hooks.forEach(hook -> {
                try {
                    hook.shutdown.stopWorkflowProcessing();
                } catch (final Exception e) {
                    log.warn(
                            "ZenBPM[{}]: stopping workflow module '{}' failed while the clients were being closed; they are closed anyway",
                            adapterId, module, e);
                }
            });
        });
    }

    // each step runs whether or not the one before it failed, so a hook or a stream which fails
    // does not keep the executor and the HTTP client open. An Error included: a class loader closed
    // under the drain throws NoClassDefFoundError while the application stops
    private static void closeEach(final Runnable... steps) {
        Throwable first = null;
        for (final var step : steps) {
            try {
                step.run();
            } catch (final RuntimeException | Error e) {
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first instanceof RuntimeException failure) {
            throw failure;
        }
        if (first != null) {
            throw (Error) first;
        }
    }

    /**
     * How the factory stops a workflow module on a path which did not reach
     * <code>stopWorkflowProcessing</code>. The deployment service implements it, because it owns
     * the module's subscriptions and its drain.
     */
    @FunctionalInterface
    public interface WorkflowModuleShutdown {

        /**
         * Stops the module's workflow processing and waits for it, as the ordinary shutdown does.
         * It has to be idempotent, because the module may stop itself a moment later.
         */
        void stopWorkflowProcessing();

    }

    /**
     * What removes a registered hook. Closing it removes that registration and no other, so
     * several hooks can share one workflow module, and one hook object can be registered twice.
     */
    @FunctionalInterface
    public interface WorkflowModuleShutdownRegistration extends AutoCloseable {

        /**
         * Removes the hook this registration was handed out for. Idempotent.
         */
        @Override
        void close();

    }


    /**
     * One call of {@link #workflowModuleStarted}: its own object, so it is removed by identity.
     */
    private final class Registration implements WorkflowModuleShutdownRegistration {

        private final String workflowModuleId;

        private final WorkflowModuleShutdown shutdown;

        private Registration(
            final String workflowModuleId,
            final WorkflowModuleShutdown shutdown
        ) {
            this.workflowModuleId = workflowModuleId;
            this.shutdown = shutdown;
        }

        @Override
        public void close() {
            removeShutdownHook(this);
        }

    }

}
