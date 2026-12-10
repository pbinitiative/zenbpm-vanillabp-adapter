/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: MIT
 */
package org.pbinitiative.zenbpmadapter.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Refuses a BPMN file which uses what ZenBPM cannot run, before anything is sent to the engine.
 * <p>
 * Four kinds of element are refused, each for its own reason:
 * <ul>
 * <li>what the engine refuses to deploy: signal, conditional, escalation, compensation and cancel
 * events on intermediate and boundary events; script and plain tasks and complex gateways;
 * any other element with sequence flows the engine does not know, an ad-hoc sub-process or a
 * transaction for example; a sub-process with more than one start event; a non-interrupting error
 * start event; an event-based gateway with a condition or leading to anything but an intermediate
 * catch event; a multi-instance element with a completion condition; a task listener anywhere in
 * the file; an execution listener on an element which runs none, one of an event type its element
 * does not run, two of one element with the same event type and type, one anywhere but in the
 * <code>executionListeners</code> of its element's own <code>extensionElements</code>, one on an
 * element outside the flow of the process, without an id, with an id another flow node has too
 * or without an <code>outgoing</code> reference, one without a literal type, and one whose retries
 * or backoff is an expression or a literal the engine cannot read; a timer written as an empty
 * expression or with more than one <code>=</code>, and on a start event of the process one whose
 * duration is an expression; a boolean attribute it cannot
 * read. What else the engine refuses in an expression of a timer takes a FEEL parser, so it is left
 * to the engine, which names one element. The engine runs listeners of the event
 * types <code>start</code> and <code>end</code> on a service, send or user task, on a business
 * rule task with a task definition and on an intermediate event which throws a message, none of
 * them multi-instance. It runs listeners of the event type <code>end</code> on a start event
 * directly under the process. The engine would refuse the file with a
 * <code>400</code>; refused here, the message names every element at once.</li>
 * <li>what the engine deploys and then runs differently from the model. It drops the event
 * definition of a signal or conditional start event, of a signal, escalation, compensation or cancel
 * end event, and of an error end event whose definition has no id. It evaluates a condition only on
 * a flow leaving an exclusive or inclusive gateway and only where it starts with <code>=</code>, and
 * it never takes a flow without a condition of such a gateway with more than one flow, unless it is
 * the default. It runs an element with a standard loop once, and never reads a loop cardinality. It takes literally what Camunda 8 evaluates when it starts with
 * <code>=</code>: message names, called processes, job types, decision ids and candidate groups. It
 * never starts a workflow from an event-based gateway, nor from a receive task inside a
 * sub-process. It never waits for a timer on the start event of an embedded sub-process. And it
 * fails on a multi-instance element whose collection is not an expression, on a business key not
 * written as one, on an intermediate throw event without a definition or with a timer, on a called decision
 * bound otherwise than by <code>latest</code> or <code>versionTag</code>, and on a decision id with
 * more than one <code>.</code> where it reads one as <code>&lt;DMN definitions id&gt;.&lt;decision
 * id&gt;</code>.</li>
 * <li>what would start a workflow nobody built a workflow aggregate for: a receive task of the
 * process itself with <code>instantiate="true"</code>.</li>
 * <li>an execution listener the model brings itself where the engine runs it. Nothing of the
 * application serves a listener of the model, so the workflow would wait at it for good, and
 * marking it <code>implemented-externally</code> does not let it pass (see decision 70 in the
 * repository's DECISIONS.md). Only the listener this adapter writes on a start event of the
 * process itself passes. Through it the adapter hears that the workflow started, and a model wired
 * before is taken again.</li>
 * </ul>
 * The first two kinds are refused in every process of the file, also in one no workflow service
 * claims, because the adapter deploys the whole file and whoever serves that process would get
 * something other than its model. The last two are refused only in a claimed process: a process
 * nobody claims belongs to somebody else, who starts it as they please and serves its listeners.
 * An execution listener on the process element itself is left to the engine, which deploys it and
 * never runs it, in a claimed process too; a task listener there is refused as everywhere.
 * <p>
 * Boolean attributes are read as the engine reads them, see {@link ZenBpmBooleans}.
 */
public final class ZenBpmUnsupportedConstructs {

    private static final Set<String> EVENT_DEFINITIONS_THE_ENGINE_REFUSES = Set.of("signalEventDefinition",
            "conditionalEventDefinition", "escalationEventDefinition", "compensateEventDefinition",
            "cancelEventDefinition");

    private static final Set<String> ELEMENTS_THE_ENGINE_REFUSES = Set.of("scriptTask", "task", "complexGateway");

    // what the engine reads into a process or a sub-process; any other element with a sequence
    // flow it refuses
    private static final Set<String> ELEMENTS_THE_ENGINE_KNOWS = Set.of("startEvent", "endEvent", "sequenceFlow",
            "serviceTask", "userTask", "businessRuleTask", "sendTask", "receiveTask", "manualTask", "parallelGateway",
            "exclusiveGateway", "eventBasedGateway", "inclusiveGateway", "intermediateCatchEvent",
            "intermediateThrowEvent", "callActivity", "boundaryEvent", "subProcess");

    // the flow nodes of the engine: what it reads into a process or a sub-process, but the
    // sequence flows. Only an element of these kinds may carry an execution listener
    private static final Set<String> FLOW_NODES = ELEMENTS_THE_ENGINE_KNOWS
            .stream()
            .filter(kind -> !"sequenceFlow".equals(kind))
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> ACTIVITIES = Set.of("serviceTask", "userTask", "businessRuleTask", "sendTask",
            "receiveTask", "manualTask", "callActivity", "subProcess");

    private static final String NOT_RUN_THERE = """
            execution listener, which the engine runs only on a service, send or user task, a \
            businessRuleTask with a taskDefinition and an intermediateThrowEvent with a message, none of \
            them multi-instance, and on a start event directly under the process""";

    // a retries literal as the engine reads it: an integer, which it then refuses where it is
    // negative or larger than an int
    private static final Pattern RETRIES = Pattern.compile("[+-]?\\d+");

    // an ISO 8601 duration as the engine reads one entry of a retryBackoff, its parts in their order
    private static final Pattern BACKOFF = Pattern.compile(
            "P(?:(\\d+(?:[.,]\\d+)?)Y)?(?:(\\d+(?:[.,]\\d+)?)M)?(?:\\d+(?:[.,]\\d+)?W)?(?:\\d+(?:[.,]\\d+)?D)?"
                    + "(?:T(?:\\d+(?:[.,]\\d+)?H)?(?:\\d+(?:[.,]\\d+)?M)?(?:\\d+(?:[.,]\\d+)?S)?)?");

    private static final Set<String> EVENTS_WHICH_CARRY_DEFINITIONS_THE_ENGINE_REFUSES = Set.of(
            "intermediateCatchEvent", "intermediateThrowEvent", "boundaryEvent");

    private static final Set<String> GATEWAYS_WHICH_READ_CONDITIONS = Set.of("exclusiveGateway",
            "inclusiveGateway");

    // the extension attributes Camunda 8 evaluates as FEEL where they start with '=', and which
    // ZenBPM takes literally, by the extension element holding them
    private static final Map<String, String> TAKEN_LITERALLY = Map.of("calledElement", "processId",
            "taskDefinition", "type", "calledDecision", "decisionId", "assignmentDefinition", "candidateGroups");

    // the bindings of a called decision the engine resolves, and those of them under which it reads
    // a decision id as '<id of the DMN definitions>.<id of the decision>'
    private static final Set<String> DECISION_BINDINGS = Set.of("", "latest", "versionTag");

    private static final Set<String> DECISION_BINDINGS_SPLITTING_THE_ID = Set.of("", "latest");

    private ZenBpmUnsupportedConstructs() {
    }

    /**
     * Ends the deployment of a file which uses what ZenBPM cannot run.
     *
     * @param workflowModuleId The workflow module the file belongs to
     * @param model The model of the file, as it was read
     * @param claimed Whether a workflow service of the application claims the process of the file
     * @param startReportType The job type of the listener through which this adapter hears that a
     *            workflow of the process started, see
     *            {@link ZenBpmStartListeners#jobTypeOf(String)}
     * @throws IllegalStateException Naming the file, and every element with its process and why
     *             it cannot run
     */
    public static void check(
        final String workflowModuleId,
        final ZenBpmBpmnModel model,
        final boolean claimed,
        final String startReportType
    ) {
        final var findings = new Findings(model.bpmnProcessId(), startReportType);
        findings.read(model
                .document()
                .getDocumentElement(), processOf(model), claimed);
        if (findings.isEmpty()) {
            return;
        }
        throw new IllegalStateException("BPMN file '%s' of workflow module '%s' uses what ZenBPM cannot run:\n%s"
                .formatted(model.filename(), workflowModuleId, findings.describe()));
    }

    // the reader read a file only where it holds this one process and no other
    private static Element processOf(final ZenBpmBpmnModel model) {
        return (Element) model
                .document()
                .getElementsByTagNameNS(ZenBpmModelReader.BPMN, "process")
                .item(0);
    }

    private static boolean isBpmn(final Node node) {
        return node instanceof Element && ZenBpmModelReader.BPMN.equals(node.getNamespaceURI());
    }

    private static List<Element> bpmnChildren(final Element parent) {
        final var children = new ArrayList<Element>();
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (isBpmn(child) && !"extensionElements".equals(child.getLocalName())) {
                children.add((Element) child);
            }
        }
        return children;
    }

    private static List<Element> bpmnChildren(
        final Element parent,
        final String localName
    ) {
        return bpmnChildren(parent)
                .stream()
                .filter(child -> localName.equals(child.getLocalName()))
                .toList();
    }

    // an element kind with its article: 'an exclusiveGateway', 'a serviceTask'
    private static String withArticle(final String kind) {
        return "%s %s".formatted("aeiou".indexOf(kind.charAt(0)) >= 0 ? "an" : "a", kind);
    }

    private static boolean writtenAsAnExpression(final String value) {
        return value
                .trim()
                .startsWith("=");
    }

    /**
     * What one walk over a process found, in the order of the file, by the reason it cannot run.
     */
    private static final class Findings {

        private final String processId;

        private final List<String> refusedByTheEngine = new ArrayList<>();

        private final List<String> runDifferently = new ArrayList<>();

        private final List<String> startWithoutAnAggregate = new ArrayList<>();

        private final List<String> listenersNobodyServes = new ArrayList<>();

        private final String startReportType;

        // every element of the process, by its id, to tell what a flow leaves and where it leads
        private final Map<String, Element> elements = new HashMap<>();

        // the sequence flows leaving each element, by the element's id
        private final Map<String, List<Element>> flowsLeaving = new HashMap<>();

        // how many flow nodes of the process, boundary events included, have each id
        private final Map<String, Integer> flowNodeIds = new HashMap<>();

        private Element process;

        private Findings(
            final String processId,
            final String startReportType
        ) {
            this.processId = processId;
            this.startReportType = startReportType;
        }

        private void read(
            final Element definitions,
            final Element process,
            final boolean claimed
        ) {
            this.process = process;
            collect(process);
            countFlowNodeIds(process);
            for (final var message : bpmnChildren(definitions, "message")) {
                if (writtenAsAnExpression(message.getAttribute("name"))) {
                    runDifferently.add(line(message,
                            "message name written as an expression, which the engine takes literally"));
                }
            }
            if (ZenBpmBooleans.isUnreadable(process, "isClosed")) {
                refusedByTheEngine.add("%s (isClosed=\"%s\" on the process, which is no boolean)".formatted(
                        processId, process.getAttribute("isClosed")));
            }
            walk(process, claimed);
            checkListenerPositions(definitions.getOwnerDocument());
        }

        private void countFlowNodeIds(final Element container) {
            for (final var element : bpmnChildren(container)) {
                if (FLOW_NODES.contains(element.getLocalName())) {
                    flowNodeIds.merge(element.getAttribute("id"), 1, Integer::sum);
                }
                if ("subProcess".equals(element.getLocalName())) {
                    countFlowNodeIds(element);
                }
            }
        }

        private boolean isEmpty() {
            return refusedByTheEngine.isEmpty() && runDifferently.isEmpty() && startWithoutAnAggregate
                    .isEmpty() && listenersNobodyServes.isEmpty();
        }

        private String describe() {
            final var description = new StringBuilder();
            section(description, "ZenBPM refuses to deploy a file with these:", refusedByTheEngine);
            section(description, "ZenBPM deploys these, but runs something other than the model shows:",
                    runDifferently);
            section(description, """
                    These would start a workflow for which nobody built a workflow aggregate, because \
                    the engine starts it on its own:""", startWithoutAnAggregate);
            section(description, """
                    VanillaBP serves no execution listener of the model, unlike allow-listeners of the \
                    Camunda 8 adapter, so a workflow would wait at these for good. It serves only its own \
                    listener on the start events, through which it hears that the workflow started. Take \
                    these out of the model; marking them implemented-externally does not let them pass:""",
                    listenersNobodyServes);
            description.append("""
                    Model them with what ZenBPM runs, or take them out of the file.""");
            return description.toString();
        }

        private void collect(final Element container) {
            for (final var element : bpmnChildren(container)) {
                elements.put(element.getAttribute("id"), element);
                if ("sequenceFlow".equals(element.getLocalName())) {
                    flowsLeaving
                            .computeIfAbsent(element.getAttribute("sourceRef"), sourceRef -> new ArrayList<>())
                            .add(element);
                }
                collect(element);
            }
        }

        // the kind of the element with the given id, null where the process has none
        private String kindOf(final String id) {
            final var element = elements.get(id);
            return element == null ? null : element.getLocalName();
        }

        private void walk(
            final Element container,
            final boolean claimed
        ) {
            for (final var element : bpmnChildren(container)) {
                check(element, container, claimed);
                if ("subProcess".equals(element.getLocalName())) {
                    walk(element, claimed);
                }
            }
        }

        private void check(
            final Element element,
            final Element container,
            final boolean claimed
        ) {
            final var kind = element.getLocalName();
            final var unknownFlowNode = !ELEMENTS_THE_ENGINE_KNOWS.contains(kind) && hasSequenceFlows(element);
            if (ELEMENTS_THE_ENGINE_REFUSES.contains(kind) || unknownFlowNode) {
                refusedByTheEngine.add(line(element, kind));
            }
            checkBooleans(element, kind);
            for (final var child : bpmnChildren(element)) {
                checkChild(element, kind, child, container);
            }
            checkExtensions(element, kind);
            checkListeners(element, kind, container, claimed);
            switch (kind) {
                case "intermediateThrowEvent" -> checkThrowEvent(element);
                case "sequenceFlow" -> checkCondition(element);
                case "subProcess" -> checkSubProcess(element);
                case "eventBasedGateway" -> checkEventBasedGateway(element);
                case "receiveTask" -> checkReceiveTask(element, container, claimed);
                default -> {
                    // nothing beyond what every element is asked above
                }
            }
        }

        // the engine refuses the whole file over a boolean attribute it cannot read
        private void checkBooleans(
            final Element element,
            final String kind
        ) {
            final var attributes = new ArrayList<String>();
            if (ACTIVITIES.contains(kind)) {
                attributes.add("isForCompensation");
            }
            switch (kind) {
                case "receiveTask", "eventBasedGateway" -> attributes.add("instantiate");
                case "subProcess" -> attributes.add("triggeredByEvent");
                case "startEvent" -> attributes.addAll(List.of("isInterrupting", "parallelMultiple"));
                case "boundaryEvent" -> attributes.add("cancelActivity");
                default -> {
                    // no other boolean attribute is read by the engine
                }
            }
            for (final var attribute : attributes) {
                if (ZenBpmBooleans.isUnreadable(element, attribute)) {
                    refusedByTheEngine.add(line(element, "%s=\"%s\", which is no boolean".formatted(attribute,
                            element.getAttribute(attribute))));
                }
            }
        }

        private void checkChild(
            final Element element,
            final String kind,
            final Element child,
            final Element container
        ) {
            final var childKind = child.getLocalName();
            if (EVENT_DEFINITIONS_THE_ENGINE_REFUSES.contains(childKind)) {
                checkEventDefinition(element, kind, childKind, container);
                return;
            }
            switch (childKind) {
                case "errorEventDefinition" -> {
                    if ("endEvent".equals(kind) && !child.hasAttribute("id")) {
                        runDifferently.add(line(element,
                                "errorEventDefinition without an id on endEvent, which the engine drops and runs a plain endEvent"));
                    }
                }
                case "standardLoopCharacteristics" -> runDifferently.add(line(element,
                        "standardLoopCharacteristics, which the engine ignores and runs the element once"));
                case "multiInstanceLoopCharacteristics" -> checkMultiInstance(element, child);
                case "timerEventDefinition" -> checkTimer(element, kind, child, container);
                default -> {
                    // no other child changes how the engine runs the element
                }
            }
        }

        private void checkTimer(
            final Element element,
            final String kind,
            final Element timer,
            final Element container
        ) {
            final var startOfASubProcess = "startEvent".equals(kind) && "subProcess".equals(container.getLocalName());
            if (startOfASubProcess && !ZenBpmBooleans.valueOf(container, "triggeredByEvent", false)) {
                runDifferently.add(line(element,
                        "timerEventDefinition on startEvent of an embedded sub-process, which the engine starts without waiting for it"));
                return;
            }
            for (final var time : bpmnChildren(timer)) {
                final var value = time
                        .getTextContent()
                        .trim();
                if (!writtenAsAnExpression(value)) {
                    continue;
                }
                final var expression = value
                        .substring(1)
                        .trim();
                if (expression.isEmpty()) {
                    refusedByTheEngine.add(line(element, "%s with an empty expression".formatted(time
                            .getLocalName())));
                } else if (writtenAsAnExpression(expression)) {
                    refusedByTheEngine.add(line(element, "%s=\"%s\", where one '=' marks an expression".formatted(time
                            .getLocalName(), value)));
                } else if ("startEvent".equals(kind) && !startOfASubProcess && "timeDuration".equals(time
                        .getLocalName())) {
                            refusedByTheEngine.add(line(element,
                                    "timeDuration written as an expression on startEvent of a process, which takes a timeDate or a timeCycle"));
                        }
            }
        }

        // an event definition the engine cannot run: refused where the engine refuses it, dropped
        // from a start or end event
        private void checkEventDefinition(
            final Element element,
            final String kind,
            final String definition,
            final Element container
        ) {
            if (EVENTS_WHICH_CARRY_DEFINITIONS_THE_ENGINE_REFUSES.contains(kind)) {
                refusedByTheEngine.add(line(element, "%s on %s".formatted(definition, kind)));
                return;
            }
            if (!"startEvent".equals(kind) && !"endEvent".equals(kind)) {
                return;
            }
            if ("startEvent".equals(kind) && ZenBpmBooleans.valueOf(container, "triggeredByEvent", false)) {
                runDifferently.add(
                        line(element, "%s on startEvent, which the engine drops, so the event sub-process never starts"
                                .formatted(definition)));
                return;
            }
            runDifferently.add(line(element, "%s on %s, which the engine drops and runs a plain %s".formatted(
                    definition, kind, kind)));
        }

        private void checkMultiInstance(
            final Element element,
            final Element multiInstance
        ) {
            if (ZenBpmBooleans.isUnreadable(multiInstance, "isSequential")) {
                refusedByTheEngine.add(line(element, "isSequential=\"%s\", which is no boolean".formatted(
                        multiInstance.getAttribute("isSequential"))));
            }
            final var inputCollection = ZenBpmModelReader
                    .extension(multiInstance, "loopCharacteristics")
                    .map(loop -> loop.getAttribute("inputCollection"))
                    .orElse("");
            if (!writtenAsAnExpression(inputCollection)) {
                runDifferently.add(line(element,
                        "multiInstanceLoopCharacteristics without an inputCollection written as an expression, which the engine fails on when a workflow reaches it"));
            }
            for (final var characteristic : bpmnChildren(multiInstance)) {
                final var characteristicKind = characteristic.getLocalName();
                if ("completionCondition".equals(characteristicKind) && !characteristic
                        .getTextContent()
                        .isBlank()) {
                    refusedByTheEngine.add(line(element,
                            "completionCondition, which the engine refuses: every iteration of a multi-instance element runs to its end"));
                } else if ("loopCardinality".equals(characteristicKind)) {
                    runDifferently.add(line(element, "loopCardinality, which the engine never reads"));
                }
            }
        }

        // values Camunda 8 evaluates and ZenBPM takes literally, and a business key the engine
        // fails on unless it is an expression
        private void checkExtensions(
            final Element element,
            final String kind
        ) {
            for (final var literal : TAKEN_LITERALLY.entrySet()) {
                for (final var extension : ZenBpmModelReader.extensions(element, literal.getKey())) {
                    if (writtenAsAnExpression(extension.getAttribute(literal.getValue()))) {
                        runDifferently
                                .add(line(element, "%s of %s written as an expression, which the engine takes literally"
                                        .formatted(literal.getValue(), literal.getKey())));
                    }
                }
            }
            for (final var calledDecision : ZenBpmModelReader.extensions(element, "calledDecision")) {
                checkCalledDecision(element, calledDecision);
            }
            if ("callActivity".equals(kind) || "subProcess".equals(kind)) {
                for (final var in : ZenBpmModelReader.extensions(element, "in")) {
                    final var businessKey = in
                            .getAttribute("businessKey")
                            .trim();
                    if (!businessKey.isEmpty() && !businessKey.startsWith("=")) {
                        runDifferently.add(line(element,
                                "businessKey not written as an expression, which the engine fails on when a workflow reaches it"));
                    }
                }
            }
        }

        // the listeners of a flow node the engine reads, in the order its CheckListeners asks:
        // first the element, then each listener. A listener the engine runs gets a job, and nothing
        // of the application serves a listener of the model, so a claimed process passes only the
        // listener this adapter writes on its start events. Where a listener sits is checked over
        // the whole file, see checkListenerPositions
        private void checkListeners(
            final Element element,
            final String kind,
            final Element container,
            final boolean claimed
        ) {
            final var listeners = ZenBpmModelReader.executionListenersOf(element);
            if (listeners.isEmpty() || !FLOW_NODES.contains(kind)) {
                return;
            }
            final var id = element.getAttribute("id");
            if (id.isEmpty()) {
                refuse(line(element, "execution listener on an element without an id, which the engine refuses"));
                return;
            }
            if (flowNodeIds.getOrDefault(id, 0) > 1) {
                refuse(line(element, """
                        execution listener on an element whose id another flow node of the process has too, which \
                        the engine refuses"""));
                return;
            }
            final var eventTypes = listenerEventTypesOf(element, kind, container);
            if (eventTypes.isEmpty()) {
                refuse(line(element, NOT_RUN_THERE));
                return;
            }
            final var seen = new HashSet<String>();
            final var misplaced = listeners
                    .stream()
                    .map(listener -> misplacementOf(listener, kind, eventTypes, seen))
                    .flatMap(Optional::stream)
                    .toList();
            if (!misplaced.isEmpty()) {
                misplaced.forEach(refusal -> refuse(line(element, refusal)));
                return;
            }
            if (bpmnChildren(element, "outgoing").isEmpty()) {
                refuse(line(element, """
                        execution listener on a %s without an outgoing sequence flow, which the engine refuses: \
                        it follows the element's <outgoing> references""".formatted(kind)));
                return;
            }
            for (final var listener : listeners) {
                final var refusal = unreadableLiteralOf(listener);
                if (refusal.isPresent()) {
                    refuse(line(element, refusal.get()));
                    continue;
                }
                final var type = typeOf(listener);
                final var theAdaptersOwn = "startEvent".equals(kind) && startReportType.equals(type);
                if (claimed && !theAdaptersOwn) {
                    listenersNobodyServes.add(line(element, "execution listener of eventType=\"%s\" and type '%s'"
                            .formatted(listener.getAttribute("eventType"), type)));
                }
            }
        }

        // a listener of an event type the element does not run, and the second of two with the
        // same event type and type, whose jobs the engine could not tell apart
        private static Optional<String> misplacementOf(
            final Element listener,
            final String kind,
            final List<String> eventTypes,
            final Set<String> seen
        ) {
            final var eventType = listener.getAttribute("eventType");
            if (!eventTypes.contains(eventType)) {
                return Optional.of(
                        "execution listener of eventType=\"%s\", where the engine runs only eventType=\"%s\" on this %s"
                                .formatted(eventType, String.join("\" or \"", eventTypes), kind));
            }
            if (!seen.add(eventType + ' ' + typeOf(listener))) {
                return Optional.of("two execution listeners of eventType=\"%s\" and type '%s', which the engine refuses"
                        .formatted(eventType, typeOf(listener)));
            }
            return Optional.empty();
        }

        // a type, retries or retryBackoff the engine cannot read as a literal when it deploys the
        // file, so that creating the listener's job never fails on one
        private static Optional<String> unreadableLiteralOf(final Element listener) {
            final var type = typeOf(listener);
            if (type.isEmpty() || writtenAsAnExpression(type)) {
                return Optional.of("execution listener without a literal type, which the engine refuses");
            }
            final var retries = listener
                    .getAttribute("retries")
                    .trim();
            final var retryBackoff = listener
                    .getAttribute("retryBackoff")
                    .trim();
            if (writtenAsAnExpression(retries) || writtenAsAnExpression(retryBackoff)) {
                return Optional.of(
                        "execution listener whose retries or retryBackoff is an expression, which the engine refuses");
            }
            if (!retries.isEmpty() && !isARetriesLiteral(retries)) {
                return Optional.of(
                        "execution listener with retries=\"%s\", which the engine refuses: it takes an integer from 0 to %d"
                                .formatted(retries, Integer.MAX_VALUE));
            }
            if (!retryBackoff.isEmpty() && !isARetryBackoffLiteral(retryBackoff)) {
                return Optional.of("""
                        execution listener with retryBackoff="%s", which the engine refuses: it takes ISO 8601 \
                        durations such as PT10S, separated by commas, without years or months"""
                        .formatted(retryBackoff));
            }
            return Optional.empty();
        }

        // the engine drops the whitespace around a listener's type
        private static String typeOf(final Element listener) {
            return listener
                    .getAttribute("type")
                    .trim();
        }

        private static boolean isARetriesLiteral(final String retries) {
            if (!RETRIES
                    .matcher(retries)
                    .matches()) {
                return false;
            }
            try {
                final var value = Long.parseLong(retries);
                return value >= 0 && value <= Integer.MAX_VALUE;
            } catch (final NumberFormatException e) {
                return false;
            }
        }

        // every entry a duration, none of them only 'P' or ending in 'T', none with years or months
        private static boolean isARetryBackoffLiteral(final String retryBackoff) {
            for (final var entry : retryBackoff.split(",", -1)) {
                final var duration = entry.trim();
                final var matcher = BACKOFF.matcher(duration);
                if (!matcher.matches() || "P".equals(duration) || duration.endsWith("T")) {
                    return false;
                }
                if (isAnythingButZero(matcher.group(1)) || isAnythingButZero(matcher.group(2))) {
                    return false;
                }
            }
            return true;
        }

        private static boolean isAnythingButZero(final String number) {
            return number != null && !number
                    .replace(',', '.')
                    .matches("0*(?:\\.0*)?");
        }

        // where the engine reads a listener, it scans the whole file for, as its
        // ValidateListenerPositions does: a task listener anywhere, and an execution listener which
        // is not on a flow node, not in the executionListeners of its own extensionElements, or on
        // an element outside the flow of the process. One on the process element itself is left
        // to the engine, which deploys it and never runs it
        private void checkListenerPositions(final Document document) {
            for (final var listener : elementsNamed(document, "taskListener")) {
                refuse(line(ownerOf(listener), "task listener, which the engine refuses on every element"));
            }
            for (final var listener : elementsNamed(document, "executionListener")) {
                final var owner = ownerOf(listener);
                if ("process".equals(owner.getLocalName())) {
                    continue;
                }
                if (!FLOW_NODES.contains(owner.getLocalName())) {
                    refuse(line(owner, NOT_RUN_THERE));
                } else if (!sitsInItsPlace(listener, owner)) {
                    refuse(line(owner, "execution listener outside executionListeners, which the engine refuses"));
                } else if (!sitsInTheProcessFlow(owner)) {
                    refuse(line(owner,
                            "execution listener on an element outside the flow of the process, which the engine refuses"));
                }
            }
        }

        private static List<Element> elementsNamed(
            final Document document,
            final String localName
        ) {
            final var nodes = document.getElementsByTagNameNS("*", localName);
            final var elements = new ArrayList<Element>();
            for (var i = 0; i < nodes.getLength(); ++i) {
                elements.add((Element) nodes.item(i));
            }
            return elements;
        }

        // the element a listener belongs to, as the engine's ownerOfListener finds it: the first
        // flow node above it, or else the element of the first extensionElements on the way; a
        // listener outside both belongs to the element which holds it, past the listener containers
        private static Element ownerOf(final Element listener) {
            for (var node = listener.getParentNode(); node instanceof Element element; node = node.getParentNode()) {
                if (FLOW_NODES.contains(element.getLocalName())) {
                    return element;
                }
                if ("extensionElements".equals(element.getLocalName())) {
                    return (Element) element.getParentNode();
                }
            }
            var holder = (Element) listener.getParentNode();
            while (Set
                    .of("executionListeners", "taskListeners")
                    .contains(holder.getLocalName())) {
                holder = (Element) holder.getParentNode();
            }
            return holder;
        }

        // a listener is never the root of the file, so it and its container have parents
        private static boolean sitsInItsPlace(
            final Element listener,
            final Element owner
        ) {
            final var listeners = listener.getParentNode();
            final var extensionElements = listeners.getParentNode();
            return "executionListeners".equals(listeners.getLocalName()) && "extensionElements".equals(
                    extensionElements.getLocalName()) && extensionElements.getParentNode() == owner;
        }

        // directly in a process of the definitions, or in sub-processes nested directly in one
        private static boolean sitsInTheProcessFlow(final Element owner) {
            var node = owner.getParentNode();
            while ("subProcess".equals(node.getLocalName())) {
                node = node.getParentNode();
            }
            return "process".equals(node.getLocalName()) && node.getParentNode() == owner
                    .getOwnerDocument()
                    .getDocumentElement();
        }

        // the engine names an element once for each reason, whatever number of listeners gave it
        private void refuse(final String line) {
            if (!refusedByTheEngine.contains(line)) {
                refusedByTheEngine.add(line);
            }
        }

        // the event types of the listeners the engine runs on the element, as its
        // ListenerEventTypesRunOn answers them; none where it runs no listener
        private List<String> listenerEventTypesOf(
            final Element element,
            final String kind,
            final Element container
        ) {
            if ("startEvent".equals(kind)) {
                return container == process ? List.of("end") : List.of();
            }
            if (!bpmnChildren(element, "multiInstanceLoopCharacteristics").isEmpty()) {
                return List.of();
            }
            final var workIsOneJob = switch (kind) {
                case "serviceTask", "sendTask", "userTask" -> true;
                case "businessRuleTask" -> !callsADecision(element) && ZenBpmModelReader
                        .extensions(element, "taskDefinition")
                        .stream()
                        .anyMatch(definition -> !definition
                                .getAttribute("type")
                                .isEmpty());
                case "intermediateThrowEvent" -> !bpmnChildren(element, "messageEventDefinition").isEmpty();
                default -> false;
            };
            return workIsOneJob ? List.of("start", "end") : List.of();
        }

        // the engine evaluates the decision itself where the task names one, whatever else it says
        private static boolean callsADecision(final Element businessRuleTask) {
            return ZenBpmModelReader
                    .extensions(businessRuleTask, "calledDecision")
                    .stream()
                    .anyMatch(calledDecision -> !calledDecision
                            .getAttribute("decisionId")
                            .isEmpty());
        }

        // a binding the engine does not resolve, and a decision id it cannot split into the id of
        // the DMN definitions and the id of the decision
        private void checkCalledDecision(
            final Element element,
            final Element calledDecision
        ) {
            final var bindingType = calledDecision.getAttribute("bindingType");
            if (!DECISION_BINDINGS.contains(bindingType)) {
                runDifferently.add(line(element,
                        "bindingType=\"%s\" of calledDecision, which the engine fails on when a workflow reaches it"
                                .formatted(bindingType)));
                return;
            }
            final var decisionId = calledDecision.getAttribute("decisionId");
            if (DECISION_BINDINGS_SPLITTING_THE_ID.contains(bindingType) && decisionId.indexOf('.') != decisionId
                    .lastIndexOf('.')) {
                runDifferently.add(line(element,
                        "decisionId of calledDecision with more than one '.', which the engine fails on when a workflow reaches it: it reads '<decision id>' or '<DMN definitions id>.<decision id>'"));
            }
        }

        private void checkThrowEvent(final Element element) {
            final var definitions = bpmnChildren(element)
                    .stream()
                    .map(Element::getLocalName)
                    .filter(childKind -> childKind.endsWith("EventDefinition"))
                    .toList();
            if (definitions.isEmpty()) {
                runDifferently.add(line(element,
                        "intermediateThrowEvent without an event definition, which fails when a workflow reaches it"));
            } else if (definitions.contains("timerEventDefinition")) {
                runDifferently.add(line(element,
                        "timerEventDefinition on intermediateThrowEvent, which fails when a workflow reaches it"));
            }
        }

        // the engine evaluates a condition only where an exclusive or inclusive gateway chooses its
        // way, and only where it is an expression; it refuses one leaving an event-based gateway, and
        // anywhere else it ignores it. A flow without a condition of such a gateway is taken only
        // where it is the gateway's one flow or its default
        private void checkCondition(final Element flow) {
            final var source = kindOf(flow.getAttribute("sourceRef"));
            final var conditions = bpmnChildren(flow, "conditionExpression")
                    .stream()
                    .filter(condition -> !condition
                            .getTextContent()
                            .isBlank())
                    .toList();
            if (conditions.isEmpty()) {
                checkFlowWithoutCondition(flow, source);
                return;
            }
            final var condition = conditions.getFirst();
            if (source == null) {
                runDifferently.add(line(flow,
                        "condition on a sequenceFlow leaving no element of the process, which the engine never reads"));
                return;
            }
            if ("eventBasedGateway".equals(source)) {
                refusedByTheEngine.add(line(flow, "condition on a sequenceFlow leaving an eventBasedGateway"));
                return;
            }
            if (!GATEWAYS_WHICH_READ_CONDITIONS.contains(source)) {
                runDifferently.add(line(flow,
                        "condition on a sequenceFlow leaving %s, which the engine ignores: it reads conditions only on the flows leaving an exclusive or inclusive gateway"
                                .formatted(withArticle(source))));
                return;
            }
            final var text = ZenBpmModelReader.plainTextOf(condition);
            if (text.isEmpty()) {
                runDifferently.add(line(flow,
                        "condition written with CDATA or a comment, which the engine reads as text and never evaluates"));
                return;
            }
            if (!writtenAsAnExpression(text.get())) {
                runDifferently.add(line(flow,
                        "condition without a leading '=', which the engine never evaluates: an exclusive gateway fails on it, an inclusive one never takes the flow"));
            }
        }

        private void checkFlowWithoutCondition(
            final Element flow,
            final String source
        ) {
            final var sourceRef = flow.getAttribute("sourceRef");
            if (!GATEWAYS_WHICH_READ_CONDITIONS.contains(source) || flowsLeaving
                    .get(sourceRef)
                    .size() < 2) {
                return;
            }
            if (!flow
                    .getAttribute("id")
                    .equals(elements
                            .get(sourceRef)
                            .getAttribute("default"))) {
                runDifferently.add(line(flow,
                        "sequenceFlow without a condition leaving %s with more flows, which the engine never takes: give it a condition or make it the default flow"
                                .formatted(withArticle(source))));
            }
        }

        private void checkSubProcess(final Element subProcess) {
            final var startEvents = bpmnChildren(subProcess, "startEvent");
            if (startEvents.size() > 1) {
                refusedByTheEngine.add(line(subProcess, "subProcess with %d start events".formatted(startEvents
                        .size())));
            }
            for (final var startEvent : startEvents) {
                if (!ZenBpmBooleans.valueOf(startEvent, "isInterrupting", true) && !bpmnChildren(startEvent,
                        "errorEventDefinition").isEmpty()) {
                    refusedByTheEngine.add(line(startEvent, "non-interrupting error startEvent"));
                }
            }
        }

        private void checkEventBasedGateway(final Element gateway) {
            if (ZenBpmBooleans.valueOf(gateway, "instantiate", false)) {
                runDifferently.add(line(gateway,
                        "eventBasedGateway with instantiate=\"true\", which the engine never uses to start a workflow"));
            }
            for (final var flow : flowsLeaving.getOrDefault(gateway.getAttribute("id"), List.of())) {
                final var target = flow.getAttribute("targetRef");
                if (!"intermediateCatchEvent".equals(kindOf(target))) {
                    refusedByTheEngine
                            .add(line(gateway, "eventBasedGateway leading to '%s', which is no intermediateCatchEvent"
                                    .formatted(target)));
                }
            }
        }

        // the engine starts a workflow only from a receive task of the process itself; one
        // inside a sub-process it never uses to start one
        private void checkReceiveTask(
            final Element receiveTask,
            final Element container,
            final boolean claimed
        ) {
            if (!ZenBpmBooleans.valueOf(receiveTask, "instantiate", false)) {
                return;
            }
            if (container != process) {
                runDifferently.add(line(receiveTask,
                        "receiveTask with instantiate=\"true\" inside a subProcess, which the engine never uses to start a workflow"));
            } else if (claimed) {
                startWithoutAnAggregate.add(line(receiveTask, "receiveTask with instantiate=\"true\""));
            }
        }

        private static boolean hasSequenceFlows(final Element element) {
            return bpmnChildren(element)
                    .stream()
                    .anyMatch(child -> "incoming".equals(child.getLocalName()) || "outgoing".equals(child
                            .getLocalName()));
        }

        private String line(
            final Element element,
            final String construct
        ) {
            return "%s/%s (%s)".formatted(processId, element.getAttribute("id"), construct);
        }

        private static void section(
            final StringBuilder description,
            final String heading,
            final List<String> lines
        ) {
            if (lines.isEmpty()) {
                return;
            }
            description
                    .append("  ")
                    .append(heading)
                    .append('\n');
            lines.forEach(line -> description
                    .append("    - ")
                    .append(line)
                    .append('\n'));
        }

    }

}
