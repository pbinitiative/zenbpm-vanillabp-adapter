# Decision log

Decisions this repository's code points at. A number is handed out once and never reused or
renumbered, so a citation stays resolvable; a decision which gets overturned keeps its entry,
marked as superseded and naming the entry which replaced it.

A citation in code reads `see decision 3 in the repository's DECISIONS.md`, and it names an entry
of THIS repository only.

The numbers were handed out by the implementation plan in [`docs/`](docs/README.md), so that every
story could cite its decision before the code existed. An entry is added here by the story which
first relies on it, under the number the plan gave it; that is why numbers are missing below. The
drafts of the missing ones are in
[`docs/architecture/02-design-decisions.md`](docs/architecture/02-design-decisions.md).

### 1. The adapter is native, and the Camunda 8 adapter is its template

ZenBPM is a remote, at-least-once, polling BPMS with a query API, which is the shape the Camunda 8
adapter was written for. It is NOT built on the Process-Engine-API adapter: no Process-Engine-API
implementation for ZenBPM exists, the adapter would have had to write one against its own private
command classes, and every capability the PEA cannot express (finding a workflow, listeners,
versions, pushing variables, typed failures) is one ZenBPM's REST API offers and the PEA layer would
have hidden. What is borrowed from the PEA adapter is the raw-XML handling, because a model type of
a Camunda artifact would tie this adapter to Camunda for no reason.

### 3. The REST client is the adapter's own, the gRPC stubs are generated

The adapter uses about twenty REST endpoints. The official Java client trails the engine by two
minors, changed its deploy contract with 1.8, and knows nothing about Quarkus; a generated REST
client would bring a generator into every build and its own reflection into every native image. So
the REST side is a thin `java.net.http` + Jackson client written against the copy of
`openapi/api.yaml` this repository pins, with one method per endpoint and one exception carrying the
status code. The job stream is generated from the pinned `zenbpm.proto`, because that is what
protobuf is for. The pinned copies name the engine commit they came from, and a test diffs them
against the image the integration tests run.

*The last sentence is superseded by decision 18: the engine does not serve its OpenAPI document, so
the copies are checked against the engine's files of the pinned commit instead.*

### 4. The deployed model is rewritten once per file, and never over what the modeller wrote

Entered by the implementation pipeline in place of the maintainers, from the plan's draft, as the
code works.

Like Camunda 8, ZenBPM answers only what its protocol carries, so what VanillaBP expects of a BPMS
beyond it is written into the model before it reaches the engine:

- under `use-prefix`, the identifiers scoped by the workflow module (decision 24);
- a `zenbpm:subscription` whose correlation key reads the aggregate id, on every message a claimed
  workflow waits for and which carries no subscription of the modeller's;
- input mappings of the aggregate id, and of the names the methods serving a job read, on every
  multi-instance element around such a job, because the engine starts the body of a multi-instance
  element with its item alone;
- on a call activity which starts a process of the module on an aggregate of its own, an empty
  business key and id variable (decision 45), and the aggregate id carried into a multi-instance
  body around a call on the same aggregate;
- an output of the id variable on a message start event which maps its outputs (decision 48);
- the start and end markers (decisions 26, 44 and 52).

What the modeller wrote stays: a subscription of their own, an `in` of their own and a mapping of
the id variable are left as they are (`ZenBpmCorrelationKeysTest#aBodyAroundAModelledKeyGetsNoMapping`,
`ZenBpmCallActivitiesTest#theModellersMappingOfTheIdStays`,
`ZenBpmMessageStartsTest#aMappedMessageStartKeepsTheId`). The deployment applies each step once per
file; the markers are idempotent (`ZenBpmMarkerTasksTest#aSecondInsertionWritesNothing`), the scoping
is not, which is why nothing applies it twice. A file which needs none of it reaches the engine as
the bytes it was read from, and a rewritten file is written out the same way at every start; the
engine tells an unchanged deployment from a new version by its content, so a start with unchanged
files and methods deploys no new version (`ZenBpmDeploymentServiceIT#anUnchangedFileKeepsItsVersion`).
A message which starts a workflow of the module and which a claimed workflow waits for is refused
rather than rewritten, see GAPS 4.

The plan's draft also wrote an input mapping for every `@TaskParam` name of every job and a
`zenbpm:in businessKey` on every call activity of the same aggregate. The engine hands a job the
variables of its scope and a called instance the business key of its caller by itself, so both are
written only into a multi-instance body, where neither arrives.

### 7. Shared values are written before the job is completed, because job outputs only travel through mappings

Entered by the implementation pipeline in place of the maintainers, from the plan's draft, as the
code works.

`POST /v1/jobs/{key}/complete` hands its variables to the output mappings of the task, and a task
without mappings sets nothing in its instance (GAPS 7), so a gateway right behind a `@WorkflowTask`
would decide on the values of the last start. The adapter therefore writes the values the aggregate
shares with `PATCH /v1/process-instances/{key}/variables`, into the job's instance and every instance
above it up to the workflow's root (decision 35), repeating an update which finds no instance yet
(decision 34), and only then completes the job with the same values. A BPMN error, and a task or a
user task the application completes or cancels later, write the values the same way before their
command. Both commands may be repeated: a repeated update writes the same state, and the engine
answers a repeated completion of a completed job as it answered the first, which is what an
at-least-once delivery needs.

An output mapping per shared attribute, written into the model, was rejected: which attributes are
shared depends on the aggregate's class and its annotations, not on the model, and a mapping would
make a model deployed for one version of the class wrong for the next.

### 9. Job delivery takes the stream, with a lock the adapter sizes and renews

Only the gRPC stream hands a job to one client at a time; the REST list of jobs is a plain query
which two nodes would answer alike. Every job type is subscribed with a lock duration and a cap of
active jobs, `lock_duration_ms` = the resolved `job-timeout` and `max_active_jobs` = the handler
slots, which the engine keeps once per client id and job type. A job which waits in front of busy
slots is no risk, because the handler extends its lock when it starts and at half the timeout while
it runs, so a handler always works under a full lock. Every command back to the engine goes over
REST, the lock extensions included with the stream's client id, so that the one classification of
decision 10 reads a status code for each of them, and a completion does not depend on the stream
being up.

So the stream sends nothing but subscriptions and unsubscriptions, and an error frame which names
no job answers one of them. The engine takes either without an answer and refuses one with an error
which names its job type only in prose, so the stream cannot tell which one was refused. It logs the
error and opens its call again, which subscribes every job type it still holds again. What the lock cannot cover is a change
of the partition leader, which forgets every lock; the second delivery which follows is the
at-least-once residual.

*"`max_active_jobs` = the handler slots" is superseded in part by decision 37: the cap of a job type
is raised by the number of its jobs parked for their asynchronous completion.*

### 10. What the engine did is read from status codes, not from message text

The engine writes its reasons as prose, and any version of it may reword them. So what a failed call
means is decided by the status of the answer, the method and the path of the call, in one place,
`ZenBpmErrors`, and nothing reads the engine's `message`. A `404` on a job means that the job is
gone, and so does a `409` on its completion or failure, because the engine answers it there for a
command the job no longer takes, and repeating the command cannot change that. A `404` on a message
means that nothing waits for it yet, and a `409` on a lock extension means that the lock is lost.
`400`, `413`, `415` and a key which is not a number are permanent: every attempt is refused the same
way, so an outbox entry is blocked after the first. Everything else may be repeated, `500` and `502`
included, because repeating is the safe answer to a failure which may not come again. The table,
with the reason of each row, is the README's section "Which phase-two failures are repeated".

The first exception of the REST client in a chain of causes answers alone, whatever is wrapped
around it or lies beneath it. Where the engine answered with a status the call does not expect,
that status decides, even when the HTTP client then timed out on the body.

*Superseded by decision 30, which keeps this rule and adds the `404` of a start to the permanent
answers.*

### 11. Ownership is decided by the scoped process id of the call, never by a key

Entered by the implementation pipeline in place of the maintainers, from the plan's draft, as the
code works.

The keys of instances and jobs are unique per engine and carry no scope. Two adapter ids may address
one engine in different name-clash-avoidance modes, and two workflow modules of one adapter id may
use the same aggregate id. So every probe compares the process of the instance with the scoped
process ids of the `WorkflowScope` it was asked about before it answers anything but
`UNKNOWN_TO_BPMS`: the probe of a workflow searches the aggregate's business key in each process of
the scope and holds an instance the start row's key leads to against the scope as well, and the
probes of a task and of a user task read the job and compare the process of its instance
(`ZenBpmWorkflowProbesTest#aWorkflowOfAnotherModuleIsUnknown`,
`ZenBpmTaskProbesTest#aJobOutsideTheScopeIsUnknown`,
`ZenBpmSharedEngineElectionIT#aTaskProbeOfTheWrongIdAnswersUnknown`). A job the stream delivers is
routed the same way, to the workflow module which serves the scoped process id of its instance
(`ZenBpmJobDispatcherTest#aJobGoesToTheModuleWhichServesItsProcess`). The process of an instance
never changes while it runs, so it is read once per key and kept in the instance cache, which makes
the comparison affordable on every delivery.

### 12. User-task notifications are polled, not streamed

A ZenBPM user task is a job, typed by its `zenbpm:taskDefinition` or, where it names none, by the
engine's default `user-task-type`, which the scoping leaves as it is, so every application on the
engine shares it. Subscribing that type on the job stream would lock the job for the whole life of
the user task, renewed by the adapter for days, and it would still not say when a user task is
taken away, because the stream never hands out a job the engine terminated. At the pinned commit
`bdd795a3` a cancelled instance and an interrupting boundary event set the job `terminated`
(`handleProcessInstanceInnerCancel` in `pkg/bpmn/engine.go`, `pkg/bpmn/events.go`), and so does a
failure of the job with an error code which a boundary error event or an error event sub-process
catches (`processBoundaryErrorEvent` in `pkg/bpmn/jobs_api.go`,
`pkg/bpmn/engine_error_event_subprocess.go`); nothing is pushed. So the stream never subscribes a
user task's type, and one `ZenBpmUserTaskPoller` per adapter id lists the jobs instead.

The parts below the plan left open were decided by the implementation pipeline in place of the
maintainers, as their policy for the autonomous run asks.

- **What is looked for.** Wiring asks the platform whether a method serves each user task of a
  claimed process, by its task definition and by its element id, and remembers the job type of
  each one served as the deployed model gives it. A user task no method serves, one marked
  `implemented-externally`, is never looked for. The user tasks of a process id a module declares
  without a model are those of the task definitions the held models give to a user task, read
  where decision 41 reads them. Each distinct type is looked for once per adapter id.
- **A look.** Every `user-task-poll-interval` (`PT5S` by default) the poller lists the `active` and
  the `terminated` jobs of each type, page by page to the last. The engine filters jobs by neither
  time nor key, and a key cursor would miss a job created long ago and terminated late, so a look
  costs more the more terminated user tasks the engine keeps: their jobs are deleted only with
  their instance's history (`DeleteProcessInstancesJobs` in
  `internal/cluster/partition/partition_persistence.go`), which an engine without
  `PERSISTENCE_INSTANCE_HISTORY_TTL` keeps forever, unless `history-time-to-live` is set. A job of
  another element type which shares the type, a task of an older version, is left to the stream.
  `PT0S` switches the looks off, and the start warns about it and about an interval below a second.
- **Whose user task.** A job names no process, so the instance cache reads its instance, and the
  job goes to the module which claims the instance's process and looks for the type in it. A job of
  a process no running module claims is never handed to the core, and is not handed over again
  until a module of the adapter id starts, because the platform starts the modules one after the
  other, and the module which claims it may start later than the first look.
- **Once per node.** A job and its event, once the core took the notification or there is nobody to
  notify, go into a set of deliveries. The set forgets a delivery once two looks in a row which
  listed every job listed it no more: its job left the state, or was deleted with its instance's
  history, and is never listed so again. Two looks, because a listing by pages may pass over a job
  while jobs before it leave the state. The plan asked for a set of 100,000 keys which forgets the
  one used longest ago; a look lists the jobs in the same order every time, so once the engine
  listed one more than the bound, such a set would forget each delivery before the next look reached
  it again and hand every listed job over at every look. The set holds what the engine lists
  instead, which a look reads anyway. A job seen `active` is still told as `CANCELED` once it is
  `terminated`; a `terminated` job never seen `active`, after a restart or where the user task came
  and went between two looks, is told as `CANCELED` only, because a creation told for a task already
  gone would set a person to work on it. The core runs a method which takes `CANCELED` for such a
  task as well, and records it. For the same reason a job told as `CANCELED` is never told as
  `CREATED` afterwards, where a node which lags behind (GAPS 20) lists it active again: the core
  checks no closed record before it runs a creation.
- **Once per application.** The delivery id is the job key and the event, `<key>-created` and
  `<key>-canceled`, which no delivery of a job of the stream, a key alone, can be. The core answers a
  notification it recorded from its record, so a restarted node tells nothing twice, as long as the
  record lives. A record the core no longer holds, after `vanillabp.delivery.retention` or once the
  end of its workflow released it, is told again after a restart where the engine still lists the
  job: keep `history-time-to-live` below the retention to rule that out.
- **Threads.** The looks are timed by the timing threads of the adapter id and run on a virtual
  thread of their own; the next look is timed when one ends. Each notification is handed to a
  handler slot with `tryExecute`, which never waits: where no slot is free the look ends, and the
  rest waits for the next one. A job whose notification still runs is not handed over twice.
- **Start and stop.** A module is registered with the poller once its job types are subscribed, and
  a module with user tasks and no job type starts its processing for them alone. Its notifications
  run inside its drain, so the shutdown waits for them (decision 39), and its stop unregisters it
  before the handler hears of the stop; the looks end with the last module.
- **Failures.** A look the engine does not answer is never read as an empty one: nothing is
  remembered, a WARN says it once per outage, and the next look asks again. A failed read of one
  job's instance skips that job only. A notification handed over and not told, because its method
  threw, its instance could not be read or its module stops, is handed over again: by the next
  look first, and after each further failure by a look which waits twice as many looks, at most 64.
  Every look starts at the first page, so a notification which failed at every look would take a
  handler slot at every look before the ones behind it, and enough of them would keep every
  notification behind them from ever running. The failure of a method is said at WARN with its
  stack trace, and a failure right after another one of the method at DEBUG.
- **Limits.** A cancellation is told only while the engine lists the terminated job: a
  `history-time-to-live` shorter than the time from the cancellation to the next look which
  reaches it, a node's downtime included, deletes the job first, and the cancellation is never
  told. A creation and a cancellation reach the application one interval and the time of a look
  after the look before, and later where every handler slot is taken or the engine does not
  answer. Two nodes of the application know nothing of each other's set: where a user task came
  and went between two looks, one node may tell the cancellation and another, reading a lagging
  node of the engine, the creation after it.
- **A wake-up.** Once the core took a notification, it is handed the module's open-task probe of the
  process, as after every delivery of a job and as the Camunda 8 adapter does after a user-task
  listener. The probe answers `CANNOT_SAY` for a user task, so the poller is the only source of a
  user task's `CANCELED`, and the platform's contract allows no second one.

A notification cannot raise a BPMN error into the workflow; a method which raises one is warned
about and the user task waits on.

*"Each notification is handed to a handler slot with `tryExecute`, which never waits: where no slot is
free the look ends, and the rest waits for the next one" is superseded by decision 74: the look waits
for a slot, and one which waited for an interval is followed by the next look at once.*

*The delivery id `<key>-canceled`, "the poller is the only source of a user task's `CANCELED`" and
"a record the core no longer holds, after `vanillabp.delivery.retention` or once the end of its
workflow released it, is told again after a restart" are superseded in part by decision 53: a
cancellation carries the job key alone, under which the core reports a user task the end of its
workflow took away, so the core answers the poller's notification of it from its record; where the
end released the records, the poller tells it again at its next look, not only after a restart.*

### 13. A class opens its fields one by one, not as a whole

The deployment service, the process service and the engine client of this adapter hold many
fields, most of them collaborators nobody outside the class needs. Which of them a caller may read
belongs to the surface of the class, so an accessor is declared per field, and Lombok's `@Getter`
on the class is refused even where an IDE offers it: it would publish the current field list and
then keep publishing whatever field a later change adds.
`@SuppressWarnings("LombokGetterMayBeUsed")` on such a class keeps that offer from coming back.

### 14. A start asks the engine for numbers, and asks as many on the last day as on the first

While an application boots, the adapter answers questions which read what the engine has stored,
and that grows for as long as the application is in production: how many workflows still run on an
old version, how many tasks are open for a process. A start of ten seconds must not become one of
two minutes because the application did its job for two years. The platform states this rule for
every adapter in its own DECISIONS.md, as decision 19 "A start asks for numbers, and asks as many
questions on the last day as on the first". The Camunda 8 adapter states it as its decision 13, "A
start asks the cluster for numbers, and asks as many of them on the last day as on the first".

For ZenBPM a quantity is read from what the engine counts: the `totalCount` of a search which asked
for a small page, or a statistics endpoint. The items of the page which came back are never counted.
Counting them would grow with the data and would be capped by the page size. On ZenBPM it would also
be wrong. A search over the engine's partitions applies the page size to every partition, so one
page holds up to that many items per partition. `Page.totalCount()` of the REST client is where such
a number comes from.

What does grow is the number of versions of a process the engine holds, one per deployment which
changed a model, and the questions about older versions grow with it. That is on purpose: those
questions are what the check is for.

### 15. One pinned engine version, no release lines

The adapter needs at least the engine's job lock per subscription with its extension (engine commit
`071460cc`: lock per subscription, lock extension, `lock_until`), because the adapter's task
delivery is built on it, and no release carried it when the adapter was started. So during
development the pin is a commit of the engine's `main` and the digest of the image built from it;
before the adapter's first release it becomes an engine release tag. At startup the adapter logs the
engine's version and commit from `GET /system/status` and warns where the commit is not the tested
one. It does not compare versions: the version an engine on `main` reports is the last release's,
the same for every build since. Beyond that the adapter compiles against no engine artifact, so no
pin decides anything else; the REST contract is the copy of `api.yaml` this repository ships, and
the integration tests run against the pinned image. Supported means tested: the pinned image and
nothing newer. Release lines are what Camunda 8 needs because its client is the minimum cluster;
here they would be branches for a contract which has no stability promise yet. If an engine minor
breaks the surface the adapter uses, the answer is a new adapter release against the new pin, and
this entry is revisited.

### 16. The adapter follows VanillaBP's adapter conventions although another organisation owns it

`zenbpm-vanillabp-adapter` belongs to the ZenBPM maintainers at pbinitiative, implements VanillaBP's
adapter SPI and is read by people who know the Camunda and Process-Engine-API adapters. It therefore
keeps their shape: the `core` / `spring-boot` / `quarkus` split with platform modules which only
construct and register, Spotless with the platform's formatting conventions, coverage measured per
platform with the same gate and rule, `test-utils` in every test, a `DECISIONS.md` as the only thing
code cites, a user-facing wiki and a contributor-facing README, and configuration under
`vanillabp.adapters.<id>.*` validated at startup with guiding messages. What differs is what
ownership decides: the licence, the coordinates (groupId `org.pbinitiative.zenbpm`, packages
`org.pbinitiative.zenbpmadapter`), the CI and where releases are published. The Go conventions of
the engine repository do not reach into this one.

*"Spotless with the platform's formatting conventions" is superseded in part by decisions 20, 22
and 23: the formatter is the platform's, but it indents by four spaces instead of two, a wrapped
parameter list closes on a line of its own, one parameter stays on the declaration's line, and a
method body has no blank line at its start or end.*

### 17. Code adapted from the Apache-2.0 adapters keeps its licence and its notice

The repository is MIT-licensed, and a good part of its first version is copied and adapted from
`camunda8-adapter` and `process-engine-api-adapter`, both Apache 2.0. Apache 2.0 allows that inside
an MIT project as long as the licence text and the attributions travel with the code, so every
adapted file keeps any header it had, `LICENSE-APACHE-2.0` holds the licence text, and `NOTICE`
names the two origins. The VanillaBP adapters write no header into their Java files, so an adapted
Java file gets one naming its origin, that it was adapted, and
`SPDX-License-Identifier: Apache-2.0`. A file written from scratch carries the MIT header with
`SPDX-License-Identifier: MIT`. Which is which is decided when the file is created and never
changed afterwards, because the origin of a file is a fact and not a preference.

*Added on 2026-12-11, before the first release: the published POMs name the MIT License as their one
`<license>`, and its `<comments>` say that the adapted files keep the Apache License 2.0. Maven reads
several entries as licences a user may choose between, which would be wrong for an adapted file. A
tool which reads only the names sees MIT alone; every published jar carries both licence texts and
the `NOTICE`.*

### 18. The pinned copies are checked against the engine's files of the pinned commit

Supersedes the last sentence of decision 3. The copies of `api.yaml` and `zenbpm.proto` name the
engine commit and image they came from. `bin/check-engine-copies.sh`, run by the pull-request check,
compares them with the engine's files at that commit; the proto may differ by its header and its
`java_package` line only. `EngineUnderTestIT` proves that the pinned image reports that commit, so
the copies are the contract of the image the tests run. A diff against the running engine needs the
engine to serve its OpenAPI document, which it does not; the generated `GetSpec()` only feeds its
request validator. Once it serves the document, that diff replaces the check against the commit.

### 19. Tests come first, helpers last, private methods after the others

A reader opens a test class to learn what is tested, and any other class to learn what it offers.
So in a test class the lifecycle methods (`@BeforeEach` and the like) come before the first test,
and every other method follows the last test: argument sources of parameterized tests, assertion
helpers and private methods alike. In every class, main or test, the private methods follow the
non-private ones. Constructors are not methods for this rule; they stay next to the fields. The rule
covers the members of a top-level class. `MethodOrderTest` of the coverage gate checks it on every
build, because a rule that is only written down drifts. Nested classes are reviewed by eye.

### 20. Java is indented by four spaces

Supersedes in part decision 16, which kept the formatting conventions of the VanillaBP platform. The
owners of this repository chose four spaces per indentation level for every Java file, main and
test, because that is how most Java is written outside the VanillaBP repositories, and so how most
of this repository's readers read it. `formatting_conventions.xml` stays the platform's file with
`indentation.size` and `tabulation.size` raised from 2 to 4. A wrapped line still continues two
levels deeper than its start, now 8 spaces, so it stays apart from the body of a block. Spotless
applies and checks it on every build, like the rest of the file. Everything else of decision 16
stands.

### 21. Test classes and their test methods are package-private

JUnit 5 runs test classes and test and lifecycle methods which are not `public`, so `public` on them
says nothing, and IDEs and static analysis flag it as redundant. Test classes and their `@Test`,
`@ParameterizedTest`, `@BeforeEach`, `@AfterAll` and similar methods are therefore declared without
a visibility modifier. Classes in test sources which hold no test, such as shared helpers, keep the
visibility their callers need. `TestVisibilityTest` of the coverage gate checks it on every build.

### 22. A wrapped parameter list closes on a line of its own

Supersedes in part decision 16, like decision 20. Where the parameters of a method, a constructor
or a record are wrapped, each stands on a line of its own one level (four spaces) deeper than the
declaration, and the closing parenthesis returns to the declaration's indentation, followed by the
`throws` clause and the opening brace:

```java
private ProductionModules.Report report(
    final String platform,
    final String... aggregated
) throws IOException {
```

The parameters then read as a list of their own, the line with `) {` separates them from the body,
and adding a parameter changes one line instead of two. `formatting_conventions.xml` says so with
"indent by one" on the three parameter alignments and `separate_lines_if_wrapped` for the
parentheses of method and record declarations; Spotless applies and checks it on every build. A
declaration short enough for one line stays on one line.

*Superseded in part by decision 23. The last sentence never held: the formatter wraps every list of
parameters, however short. Since decision 23, a list of one parameter stays on the declaration's
line, and a list of two or more is wrapped as shown here.*

### 23. One parameter stays on the declaration's line, a body has no blank line at its ends

Supersedes in part decision 22 and, like it, decision 16. The owners of this repository chose this
layout for every Java file, main and test. A method, constructor or record with one parameter keeps
it on the line of the declaration. With two or more, each parameter stands on a line of its own as
decision 22 shows, however short the list. The body of a method or constructor starts right after
`{` and ends right before `}`, without a blank line at either end:

```java
private static ProcessInstanceRef start(final String businessKey) {
    return client.createInstance(CreateInstanceRequest.latestVersionOf("contract-task"));
}

private FakeEngine(
    final HttpServer server,
    final ExecutorService handlers
) {
    this.server = server;
    this.handlers = handlers;
}
```

One parameter on a line of its own costs two lines and gives no list to read, and a blank line at
the edge of a body separates nothing. Spotless applies and checks both on every build.
`formatting_conventions.xml` removes the blank lines: it sets both
`number_of_blank_lines_at_beginning_of_method_body` and
`number_of_blank_lines_at_end_of_method_body` to -1. The Eclipse formatter cannot wrap by the
number of parameters, so it still wraps every list. A `replaceRegex` step of Spotless in the root
POM then joins a list of one parameter back onto its declaration, even where that line grows longer
than the 120 columns the formatter aims at.

### 24. `by-adapter` stays the default and is refused while deploying

VanillaBP's contract for adapters says what a BPMS without an isolation of its own does about the
default mode of name-clash avoidance: it keeps `by-adapter` and refuses it while deploying, with
`scoping.validateNativeIsolationSupported(...)`, whose message names `use-prefix` and `none` as the
two ways out. ZenBPM has no tenant and no namespace, so that is its case, and the
Process-Engine-API adapter does the same. Making `use-prefix` the default instead would let an
application which moves to ZenBPM from another adapter end up with prefixed identifiers without
anybody choosing them. The price is one line per adapter id, for example
`vanillabp.adapters.zenbpm.name-clash-avoidance: use-prefix`, which may also be set per workflow
module or workflow. The message which ends the start names that line, and the user documentation
says so on the first page an application reads, once it is written.

A mode set for one workflow is refused as well where it is `by-adapter`, because the platform's
check reads the mode of the workflow module, and the workflow would otherwise be deployed with
plain identifiers which nothing isolates.

The plan drafted this decision the other way round, as decision 2 with `use-prefix` as the default.
That draft was superseded by this entry before any code relied on it, so it never entered this log.

### 25. The aggregate id is the business key and a variable, and a workflow the engine started is found through its key

The engine finds an instance by its `businessKey` and never by a variable. So every start the
application makes carries the aggregate's id twice: as the business key, and as a variable named
after the aggregate's id attribute, after the values the aggregate shares, which the correlation
keys the adapter injects read (`ZenBpmSharedValues`). The plan's draft of decision 6, which derived
the aggregate of a workflow the engine started from its instance key, never entered this log: the
platform derives no id from a key any more.

A workflow the engine starts itself, by a message or a timer, has no business key, so no search
finds it. It is found through the key of its instance, which the core hands to
`awarenessOfWorkflow` as its fourth argument: from the row written when the workflow started, from
the record of a task's delivery, or from the election cache. The id of a workflow is never its
instance key, so the key is a hint, and it may only make a YES shorter. The probe answers `ACTIVE`
where the instance runs, belongs to a process of the scope and names the aggregate by its business
key or its id variable, and leaves everything else to the business-key search: another state,
because an aggregate may carry a second workflow once its first ended and the key may name the
first; another process or another aggregate, because the core hands the same key to every adapter
of its list; a `404`, which cannot tell a workflow the engine removed after it ended from one it
never held; a `502`, which the engine answers for a key of a partition it does not have; and every
failure. So the key never turns an answer into `UNKNOWN_TO_BPMS`, as the platform's contract for
adapters asks, and the Camunda 8 adapter does the same.

*Planned:* the marker job of the start event (decision 26 of the plan's drafts) builds the context
of such a workflow and hands it to `startWorkflowByBpms`. The application's method names the
aggregate, and the adapter writes `result.variables()` into the instance with `PATCH
/v1/process-instances/{key}/variables` before it completes the marker job, so a second delivery
finds the id and answers `created() == false`. A crash between the commit of the aggregate and that
`PATCH` lets the second delivery build a second aggregate, unless the application's id is
deterministic; Camunda 8 has the same window. Until then, a workflow the engine starts gets no
aggregate.

*The planned paragraph is built: the handler of the start marker is decision 26 and decision 46,
and it writes the variables only where the instance does not carry the id yet.*

### 26. Lifecycle notifications are marker service tasks after every start event and before every end event

The engine has no execution listeners and no event stream (GAPS 8), so the adapter learns about the
start and the end of a workflow from service tasks of its own which it writes into the model. Their
jobs are ordinary jobs, delivered at least once, and completing them is what lets the workflow go on
or end. VanillaBP expects to hear about EVERY start of a workflow, plain and message starts
included, because a workflow somebody started past VanillaBP needs an aggregate as much as one a
timer started. So a start marker follows every start event (none, message, timer) of the top-level
process, wherever `startsAWorkflowOfItsOwn` says the process starts a workflow of its own.
Sub-processes and event sub-processes get none, because the engine runs them as instances of their
own, and a called process gets neither marker. An end marker goes in front of every end event of the
top-level process wherever `workflowEndedHandlerExists` answers yes, which it also does when
`vanillabp.delivery.release-on-workflow-end` is on. Every start event is reported to
`validateBpmsInitiatedStarts`, those of called processes included, so the core can refuse a start
the engine fires by itself where no aggregate could be built. A workflow ends `COMPLETED` or
`CANCELED`; a cancelled instance passes no marker (GAPS 9). For the application's own start the
marker finds the name there already, and `created() == false` is the normal answer. The cost is one
job and one transaction per started workflow, the price VanillaBP names for Camunda 8.

What markers cannot report: a workflow of a version deployed before the markers existed passes
none, so it gets no `@WorkflowEnded` and writes no start row. Polling the states of the instances
was rejected, because it grows with the number of instances and cannot name the end event, and so
was reading the engine's database, a schema of another product.

The plan drafted decision 5 for markers at timer starts and ends only. This entry replaced it
before any code relied on it, so decision 5 never entered this log.

*Decided by the implementation pipeline in place of the maintainers:* the end marker is written in
the same change as the handler which serves its job. A marker nobody serves stops every workflow in
front of its end event, so until that change no end marker is written, and an application is told
nothing about the end of a workflow.

*"An end marker goes in front of every end event of the top-level process" is superseded in part by
decision 52: an error end event gets none, and an end event reports the end of the workflow only
where nothing else of it runs.*

*"Marker service tasks after every start event" is superseded in part by decision 70: the start of a
workflow is reported by an `end` execution listener on the start event. The end markers, the cost
per start and the rest of this entry stand.*

### 27. A failed handler is failed at the engine, with retries and backoff

Since the engine counts retries and waits a backoff (engine commit `bc3384b3`, contained in the
pinned `bdd795a3`), the adapter does what the Camunda 8 adapter does: a `@WorkflowTask` method which
threw, after the core rolled its transaction back, is reported with `POST /v1/jobs/{key}/fail`
without an error code. The plan's draft of decision 8, which left such a job to its lock and counted
the attempts in the adapter, never entered this log, and neither did its local retry or its key
`max-redeliveries`.

The failure carries no `retries`: the engine reads an absent value as one less than now, and with
retries left it keeps the job active and hands it out again after the backoff, to whichever node
has a slot; at the last one it raises an incident naming the attempts and the message. The message
names the task, the aggregate and the exception's type and message, because a
`NullPointerException` alone says nothing. The failure names its delivery (`deliveryToken`), so a
failure repeated after its answer was lost counts once and the engine answers it like the first,
and a failure of a delivery the engine handed out again is answered `409` and changes nothing: the
newer delivery decides. It names the job stream's client id as well. At the pinned commit a failure
which names its delivery releases that delivery's lock whoever reports it, and one which names none
releases it only where the client id is the lock's holder (`releaseLockOfFailedDelivery` in
`internal/cluster/jobmanager/server.go`); without both the lock stands until it lapses, whatever the
backoff says (measured: the job came back after its job-timeout of thirty seconds). `retryBackoff`
is sent where a level of the configuration sets `retry-backoff`, in whole seconds; decision 38 says
why there is no default.

The adapter keeps no state per job. A delivery for a workflow this application does not own
(`DeliveryOfAnUnknownWorkflowException`) is failed with `retries: 0` and the exception's message,
and logged as a WARN without a stack trace: an operator sees an incident naming the reason at once.
That is stricter than Camunda 8, which counts such a job down like any other failure, and it is
chosen on purpose, because no retry can make the workflow known.

### 28. The workflow id is the key of the root instance of the task's own process

The adapter names one workflow by one id wherever it names it: `reportStartedWorkflow` after a
start, and, once they are built, the delivery of a task (`TaskInvocationContext.getWorkflowId`), the
end of a workflow (`WorkflowEndedContext.getWorkflowId`) and the start marker's `nativeInstanceId`.
VanillaBP finds the open tasks of a workflow by that id and cancels them when the workflow ends, so
all of them must name the same value.

The engine runs an embedded sub-process, an event sub-process and every iteration of a
multi-instance element as a child instance of the same process (`processType` `subprocess` and
`multiInstance`), and a job names the child instance it waits in, not the root (`ZenBpmProbesIT`
against the pinned engine). So `ZenBpmInstanceCache.workflowIdOf` walks up
`parentProcessInstanceKey` while the instance is such a child, and stops at a root instance
(`default`) or at an instance a call activity started (`callActivity`). A task of a called process
names the called instance, because VanillaBP cancels the open tasks of exactly that instance when
it ends (platform decision 124). A start creates a root instance, so its key is the workflow id as
it is.

A job carries no key of its root instance (GAPS 22), so the walk reads the facts the cache keeps,
and only an instance on the way which the cache does not hold costs a request. An instance the
engine does not know ends the walk without an answer and is not kept, because a node which lags
behind may know it a moment later.

### 29. A BPMN file carries its diagram

The owners of this repository chose this for every BPMN file in it, test fixtures included. A BPMN
file is read by people as much as by the engine: a reviewer opens it in a modeler, a fixture shows
the shape of the case it tests, and a file without diagram interchange opens as an empty canvas. So
every `.bpmn` file carries a `bpmndi:BPMNDiagram`: a shape with bounds for every flow node, boundary
event and pool, an edge with at least two waypoints for every sequence flow, and nothing drawn which
the model does not hold. Save a file from a modeler, or give a file written by hand a generated
diagram with `bin/add-bpmn-diagram.py`; the engine ignores it either way.

Two things are left out. A file which is no model on purpose, such as one which is not well-formed
XML because its refusal is what a test checks, is named with its reason in the check. And BPMN
written inline in a Java test is a fragment of the one construct the test is about, which nobody
opens in a modeler. `BpmnDiagramTest` of the coverage gate checks every `.bpmn` file of the
repository on every build.

### 30. What the engine did is read from status codes, and a start of a process it does not hold is permanent

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks. It supersedes decision 10 and repeats all of it, so a reader needs this entry
only.

The engine writes its reasons as prose, and any version of it may reword them. So what a failed call
means is decided by the status of the answer, the method and the path of the call, in one place,
`ZenBpmErrors`, and nothing reads the engine's `message`. A `404` on a job means that the job is
gone, and so does a `409` on its completion or failure, because the engine answers it there for a
command the job no longer takes, and repeating the command cannot change that. A `404` on a message
means that nothing waits for it yet, and a `409` on a lock extension means that the lock is lost.
`400`, `413`, `415`, a key which is not a number, and a `404` of a start (`POST
/v1/process-instances`) are permanent: every attempt is refused the same way, so an outbox entry is
blocked after the first. Everything else may be repeated, `500` and `502` included, because
repeating is the safe answer to a failure which may not come again. The table, with the reason of
each row, is the README's section "Which phase-two failures are repeated".

The first exception of the REST client in a chain of causes answers alone, whatever is wrapped
around it or lies beneath it. Where the engine answered with a status the call does not expect,
that status decides, even when the HTTP client then timed out on the body.

What is new against decision 10 is the start. The engine answers a start with `404` where it holds
no process of the id: nothing deployed the workflow module to this engine, the deployment failed
and the application booted anyway because its `deployment-failure` policy is `warn`, or the engine
lost its data. Only a deployment changes that, and the next start of the application is what
deploys. So repeating the start until the outbox gives up would only delay the message an operator
needs. The start's handler rethrows the answer with a message naming the workflow module, the
process, the identifier the engine was asked for and the key `deployment-failure`, and the
engine's own answer stays its cause, so the classification still reads the status. The Camunda 8
adapter makes the same answer permanent (`Camunda8RefusedStart`), and the platform's contract for
adapters names "an identifier which does not exist" as a failure to report as not repeatable.

The engine starts an instance on the leader of a partition, and reads the process there with no
wait for replication (pinned commit `bdd795a3`: `ZenNode.CreateInstance` picks a partition leader,
`Server.GetRandomEngine` takes only engines of partitions the node leads, and
`FindLatestProcessDefinitionById` reads the local store). A deployment writes the process to every
partition through its leader and answers only after each one took it. So a `404` is not a node which
lags behind a deployment, which a repetition would cure. What remains is a change of the partition
leader in a cluster of several nodes between a deployment and a start moments later: the new leader
may not have applied the deployment yet. Such a start is blocked although the process is there, and
an operator starts the workflow again. The risk is accepted, because it needs a leader change in the
seconds after a deployment, while the permanent answer saves every application which starts against
the wrong engine from an outbox repeating a start for as long as it keeps the entry.

*"Everything else may be repeated" is superseded in part by decision 73: the `409` of a start is
permanent as well.*

### 31. `history-time-to-live` is sent in whole seconds, and `PT0S` is sent too

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine takes the time to live of a started workflow as its own text (`30d`, `1M5d8h`), reads it
into a duration of nanoseconds, and keeps it in whole seconds, cut off by
`int64(historyTTL.Seconds())` (pinned commit `bdd795a3`: `ParseTTL` in
`internal/cluster/types/ttl.go`, `resolveHistoryTTL` in `pkg/bpmn/engine.go`, the column
`history_ttl_sec`). So the adapter sends the resolved `history-time-to-live` as whole seconds,
`2592000s` for `P30D`, which the engine reads back exactly, and nothing where no level sets the key,
so the engine's own default applies.

A value the engine would change is refused while the application starts, naming the key: one with a
fraction of a second, because the engine would cut it without a word, `PT0.5S` to no time at all;
and one above `PT2562047H47M16S`, about 292 years, the most a duration of nanoseconds holds, because
the engine would refuse every start with `400`. Both are typos rather than intentions, and the
validation already refuses a negative value the same way.

`PT0S` is sent, as `0s`. The engine treats an explicit zero as a time to live of its own: it keeps
the ended workflow until its next clean-up, which runs every thirty seconds, while without the key
its default applies, which may keep the workflow forever. An application which wants nothing kept
says so with `PT0S`. `ZenBpmTimeToLiveIT` holds both against the pinned engine.

### 32. A task id of a partition the engine does not have is unknown to it

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The core asks every adapter of a workflow's list about a task with the same task id, where no
record of a delivery routes the question: `WorkflowLocator` walks the prioritized adapters and hands
each of them the id the call names (`MigrationProcessService#probe` of the platform). So the task
probes of this adapter are asked about ids which another adapter handed out: a job key of Camunda 8,
or a key of another ZenBPM engine, which may name a partition this engine does not have. A key
carries the partition which holds it in bits 12 to 21 (`zenflake.GetPartitionId` in
`pkg/zenflake/snowflake.go` at the pinned commit `bdd795a3`), and the engine answers a read of a
job or an instance of such a partition with `502 CLUSTER_ERROR`, the answer it also gives where a
partition it has cannot be reached (`ZenBpmRestClientContractIT`). Read as unavailable, as decision
30 reads every `502`, such a key would stop the walk for good: `BPMS_UNAVAILABLE` must not fall back
to the next adapter, so the adapter which holds the task would never be asked.

So after a `502` for a job, the task probes read the engine's partitions from `GET /system/status`.
A key whose partition the engine does not report is `UNKNOWN_TO_BPMS`: this engine handed it out to
nobody. A `502` for a partition the engine reports stays `BPMS_UNAVAILABLE`, and so does a status
which does not come or names no partition at all: an engine always has a partition, so a status
without one says nothing about the key. The extra request is made only after a `502`, so a task id of this engine costs
what it cost before. A partition the engine adds later is reported by the next status, which is read
fresh every time and never kept. Decision 30 is not changed: what a failed call means is still read
from its status, and this entry only answers what the task probes make of a `502` once they asked
the engine one more question. The workflow probe needs none of this, because a key there may only
make an `ACTIVE` answer shorter, and every `502` falls through to the search (decision 25).

*Superseded by decision 69: the engine answers such a key with `404`, so the task probes no longer
read the partitions.*

### 33. A job whose instance names no workflow aggregate is failed without retries

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The handler of a job names the workflow aggregate by the variable which carries the aggregate's id,
else by the business key, read in the job's own instance and, for an instance which is part of its
workflow, in the workflow's root instance. An instance which has neither was started past VanillaBP,
over the engine's REST API or by a tool, and nothing about the job will change that: every delivery
of it finds the same instance.

Leaving such a job to its lock would hand it out again after every `job-timeout`, for as long as the
instance lives, and nothing but a WARN in the log of one node would ever say so. So the handler fails
it at once, with `retries: 0`, so the engine raises an incident, and with a message which names the
instance, the missing business key and the name of the id variable, so the operator who reads the
incident can set the variable and resolve it, or cancel the instance. The failure names the
delivery's `deliveryToken`, so a failure repeated after a lost answer counts once, and the job
stream's `clientId`, so the stream's lock is released. The log line is a WARN without a stack
trace, because the message says all there is. The Camunda 8 adapter fails such a job as well.

A job the platform's core refuses because this application holds no aggregate of the id it names
(`DeliveryOfAnUnknownWorkflowException`) is failed the same way, with the core's message: the cause
is as permanent for the delivery, and the incident carries the core's explanation where an operator
reads it.

### 34. Before a completion, an update which finds no instance is repeated, one which finds it ended ends the delivery

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

Before a job is completed, the handler writes the values the aggregate shares into the engine
(`PATCH /v1/process-instances/{key}/variables`, decision 35). At the pinned commit `bdd795a3` the
engine reads the instance first, on a follower of its partition (`GetProcessInstance` with
`GetPartitionFollower` in `internal/cluster/node.go`), and answers `404` where that node does not
hold it and `409` where its state is neither active nor failed; only then does it update it on the
leader (`UpdateProcessInstanceVariables` in `internal/rest/server.go`). Measured against the pinned
image (`ZenBpmJobHandlingIT`): a completed and a cancelled workflow are answered `409`, and a key
nobody holds `404`.

The engine keeps an instance after it ended until its history is removed, so for an instance whose
job was just delivered a `404` means a node which has not caught up yet (GAPS 20), not an instance
which is gone. So the handler repeats the update within the job's lock, through the same bounded
repetition as every command of a delivery, and leaves the job to its lock where the node still has
not caught up. The same holds for the read of the job's instance before the invocation: a `404`
there is repeated and then left to the lock, not taken as a cancelled instance, which the engine
answers with its state.

A `409` is final: a node which lags behind knows an instance in an earlier state, never in a later
one. The workflow ended or was cancelled while the handler ran, which is what at-least-once delivery
leaves over, like a completion which finds the job gone. The handler logs it at WARN and does not
complete the job, which the engine would refuse anyway.

### 35. The shared values are written into every instance from the task's own up to its workflow's root

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

Measured against the pinned engine (`ZenBpmJobHandlingIT`): an instance of an embedded sub-process
holds a copy of the variables of the instance it is part of, taken when it started. A variable
written into the root afterwards does not reach the copy, and what is written into the sub-process,
by an update or with the completion of its job, is gone when it ended. A job of a task inside a
sub-process names the sub-process's instance (GAPS 22).

So writing the values a handler computed into the job's own instance alone would leave a gateway
behind the sub-process deciding on the values of the last start, and writing them into the root
alone would leave a gateway inside the sub-process on its copy. The handler therefore writes them
into every instance the walk to the workflow id passes (decision 28): the job's own instance first,
the workflow's root last, and only then completes the job. A call activity ends the walk as it ends
the workflow: what the called workflow computed reaches its caller through the output mappings of
the call, as the model says. A job of a task outside any sub-process costs one update, as before;
each level of nesting costs one more, and the walk itself reads only instances the cache does not
hold yet.

### 36. A job's lock is counted on the application's clock, and each extension names its delivery

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

A job the job stream delivers carries `lock_until`, the moment its lock lapses on the clock of the
partition's leader. The engine's own description of the field (`WaitingJob` in
`pkg/zenclient/proto/zenbpm.proto` at the pinned commit `bdd795a3`) says to count the lock duration
of the subscription from the moment of receipt where the clocks of engine and application cannot be
trusted to agree. The adapter does that in every case: the lock of a delivery lapses at its receipt
plus the `job-timeout` it was subscribed with, and an extension lasts from the moment it was sent
plus the `job-timeout`. The dispatcher, the lock renewal and the bounded repetition of a handler's
commands all go by that moment.

Taking the earlier of the engine's moment and the counted one would guard against one case only, a
`job-timeout` above the engine's `jobManager.maxLockDurationMs` (24 hours by default), which the
engine lowers every lock to. It would harm a far more ordinary one: an engine clock which runs behind
the application's makes every lock look shorter by as much, so the renewal extended more often the
more the clocks drifted apart, and without any pause once the drift reached the `job-timeout`, from
which on the dispatcher also dropped every job before its handler started. So the engine's moment is only compared:
where it is earlier than the counted one by more than a second, a WARN says so once per adapter id,
naming both causes and the key to lower.

Every extension of a lock names the delivery it belongs to (`deliveryToken` of
`POST /v1/jobs/{key}/extend-lock`). Where a delivery's lock lapsed and the engine handed the job to
the same client again, an extension for the earlier delivery is answered `409` instead of extending
the later delivery's lock (measured against the pinned image, `ZenBpmJobLockIT`), so the handler of
the earlier delivery learns that a second delivery may run beside it, and does not keep the later
one's lock for it.

### 37. The cap of active jobs of a type is raised by its jobs parked for their asynchronous completion

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks. It supersedes in part decision 9, whose cap of active jobs was the number of
handler slots.

A task the application completes later is parked: its handler returns, and the job's lock is
extended by `async-task-lock-renewal`, an hour by default. The engine counts every job whose lock
has not lapsed against the cap of active jobs of its client and job type, a parked one included,
although no handler runs for it (`capacityLocked` in `internal/cluster/jobmanager/server.go` at the
pinned commit `bdd795a3`). With a cap of the handler slots, as many tasks left open of one type as
there are slots would stop every further job of that type for as long as they stay open: after a
lock lapses, the engine hands out the oldest job first, which is the parked one again. Both reviews
of the story measured it against the pinned engine, the second job of a type never arrived while
the first was parked under one handler slot.

So the job stream keeps the jobs it parked, each with the moment its lock ends on the application's
clock (decision 36), and subscribes their type again with its cap raised by the number of them
whose lock has not lapsed. The engine replaces the settings of a client which subscribes a type it
already subscribed (`subscribeClient` at the same commit). A parked job stops counting when it
arrives again or its lock lapsed; one completed or taken away meanwhile counts until
its lock would have lapsed, which lets in at most one job too many per such task, and that job
waits for a free slot like any other. A reconnect sends the raised cap. The handler slots still
bound how many handlers run.

The engine lowers a cap above its `JOB_MANAGER_MAX_ACTIVE_JOBS_CAP` (1000 by default) to it, so past
that number of parked jobs of one type a new job waits again until a parked lock lapses. The stream
WARNs once where it asks for more, naming that setting and `async-task-lock-renewal`; the adapter
cannot read the engine's setting. GAPS 28 records the cause.

Subscribing every type with the engine's largest cap instead was rejected: it lets one node of the
application take every waiting job of a type, while the other nodes stay idle and the jobs wait in
front of its busy slots.

*"one completed or taken away meanwhile counts until its lock would have lapsed" is superseded in
part by decision 40: a parked job whose task the application completes or cancels on the node which
parked it stops counting as soon as the engine dropped its lock.*

### 38. The adapter writes no default of retries into a model and sends a backoff only where one is configured

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

How many attempts a job has is the model's (`zenbpm:taskDefinition retries`), else the engine
operator's (`JOBS_DEFAULT_RETRIES`, 1 by default at the pinned commit). The adapter neither writes a
default `retries` into a task definition while it rewrites the model nor sends a number with a
failure. The Camunda 8 adapter writes none either and leaves the count to the model and Zeebe;
decision 4 of the plan's drafts never writes over what the modeller wrote; and the engine has a
setting for exactly this. The price is the engine's default of one attempt: a model without
`retries` on an engine left at its default raises an incident at the first handler which throws.
The README says so, with the two ways out: `retries` in the model, or `JOBS_DEFAULT_RETRIES=3` at
the engine for Zeebe's default.

`retry-backoff` has no default either. Where no level of the configuration sets it, the failure
carries no `retryBackoff`, and the engine applies the `retryBackoff` of the task's definition, else
its `JOBS_DEFAULT_RETRY_BACKOFF`. The engine prefers a backoff the failure carries over the model's
(`backoffForAttempt` in `pkg/bpmn/job_retries.go`), so an adapter default would replace every
policy a modeller wrote, a list of growing waits included. The Camunda 8 adapter sends a default of
ten seconds, because Camunda 8 has no backoff in the model to fall back to. So `retry-backoff`, like
`history-time-to-live`, is a key set only by somebody who configures this adapter: written without
`rest-address`, it means a configuration which was started and has to be finished. The engine caps
any backoff at its `JOBS_MAX_RETRY_BACKOFF` (a day by default), so the adapter warns about no upper
bound, and it refuses a fraction of a second while the application starts, which the engine would
refuse with `400`.

### 39. A shutdown waits once for the handlers of every workflow module, and fails no job it cut off

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks; the Camunda 8 adapter decided the same (its decisions 6 and 51).

The platform stops the workflow modules one after another. Each stop unsubscribes the module's job
types and marks the module as stopping; the stop of the last running module of an adapter id then
waits for the handlers of every module which stopped, all together, at most `shutdown-grace`, and
names each handler which still runs after it with its job key, task and workflow aggregate. A wait
per module would spend the grace once per module, and only the whole shutdown has a budget the
application can compare the number with: the time the runtime grants the application to stop
before it kills it, Kubernetes' `terminationGracePeriodSeconds`, thirty seconds by default. Spring
Boot's `spring.lifecycle.timeout-per-shutdown-phase` is not such a budget here: the platform's
deployment service implements only the synchronous `SmartLifecycle#stop()`, which Spring runs to
its end before it starts to count that timeout (`DefaultLifecycleProcessor#doStop`, Spring
Framework 7.0.9). So `shutdown-grace` stays at the adapter level and is not resolved over the four
levels, and one above thirty seconds is warned about at startup. Every run of a handler is waited
for on its own: a delivery of a job whose lock lapsed may run beside the earlier one on the same
node, and the one which returns first does not end the wait for the other.

While a module stops, a job which reaches its handler is not started, an outcome a handler reached
is still reported, because its work is committed, and a handler which threw is not failed at the
engine: the failure would spend one of the job's retries (decision 27) for a cause which is the
shutdown, not the job. The module's state is read after the handler returned, so a handler which
started before the stop and threw during it costs no retry either. The client factory closes the job
stream after the wait, and the engine then drops every lock of the adapter's client
(`removeClient` in `internal/cluster/jobmanager/server.go` at the pinned commit `bdd795a3`): the
jobs a cut-off handler held and the ones which waited for a handler slot go to another node at once
(measured: within about a tenth of a second, against a job-timeout of a minute), with their retries
untouched. The delivery record of the platform decides whether the work runs again.

### 40. A task the application completes or cancels is ended without a delivery, and stops counting where it was parked

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks. It supersedes in part decision 37, whose parked job counted until its lock
would have lapsed once its task was completed.

The application completes or cancels a task it left open through the process service, on
whichever node of the application it runs, and it holds the task id only, not the delivery of the
job stream which parked it. At the pinned commit `bdd795a3` the engine completes a job whoever asks
and without any delivery, and drops its lock (`completeJob` and `releaseLock` in
`internal/cluster/jobmanager/server.go`: "a REST client which never held the lock may complete a
job"). It fails a job whoever asks as well, but a failure which names no delivery releases the lock
only where the client id it names holds it (`releaseLockOfFailedDelivery`), and a command it refuses
because the job ended drops the lock too (`releaseLockOfEndedJob`). A job which ended without a
command, taken away by an event of the model or by the end of its workflow, keeps its lock until the
lock lapses: nothing else removes it. `ZenBpmJobLockIT` measured the three cases against the pinned
image: a completion by a client which names no client id, and a failure which names the holder's
client id, let the holder's next job of the type in at once; a failure which names another client
id leaves the slot taken.

So phase two of a completion and of a cancellation sends no delivery token, and a cancellation, a
failure with the error code, names the job stream's client id of the node which sends it. Reading
the job's current token and sending it was rejected: where the engine hands the job out again
between the read and the failure, it answers the failure `409`, which reads as a job which ended,
and the cancellation would be lost.

Where the engine dropped the lock, after a completion, after a cancellation sent from the node which
parked the job, or after a command refused because the job ended, that node ends the job's count at
once, so the cap of its type does not let in a job more than it has slots. Where nothing was sent,
because the job had ended already, the count stays until the lock would have lapsed, as long as the
engine counts it. On any other node nothing is counted: there the holder's count of a completed job
lets in at most one job too many per such task until the lock would have lapsed, which waits for a
free slot like any other, as decision 37 allows; a cancellation sent from another node leaves the
engine's lock and the holder's count alike.

### 41. A process id the application declares without a model is served where a model the engine holds makes its task definitions tasks

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

A workflow module may declare a BPMN process id under which it deploys nothing, which is how a
renamed process keeps being served: the workflows started before the rename still run in the
engine, on the models an earlier version of the application deployed under the old id. Under
`use-prefix` a job type carries the process it was deployed with, so the jobs of those workflows
carry names no subscription of the deployed processes asks for, and nobody notices, because a job
nobody takes has not failed. The platform names, per such id, what the application's methods serve
(`taskWiringOfProcessesNobodyDeployed`): today the task definition of every method, and nothing for
a method wired by element id. The adapter composes a job type from each, scoped by the id as the
deployment of the id scoped it, which is the shape of the Camunda 8 adapter (its decision 19).

Composing alone is not enough on this engine. At the pinned commit `bdd795a3` the engine creates a
user task as a job like any other (`createUserTask` calls `createInternalTask` in
`pkg/bpmn/usertasks.go`), typed by its `zenbpm:taskDefinition`, which the deployment scoped like the
type of a task, and the job stream hands out every job of a subscribed type. So a type composed from
the task definition of a method serving a user task is that user task's type, and the job stream
would hand the user task to a handler, which would run it and complete it like a service task: a
task meant for a person done by nobody. Camunda 8 opens both kinds of subscription and lets the
wrong one stay idle, because there a user task is no job.

So the adapter reads the models the engine holds under the id, every version, because the
workflows still running may run on any of them: one request for the versions and one per version.
A composed type is subscribed only where one of those models gives it to an element which creates a
job for a worker and none of them gives it to a user task: where one version gives a type to a task
and another to a user task, a job of that type cannot be told apart by its type, so the type is not
subscribed and the workflows of the version with the task stand still at it. One they give to a
user task is named at startup and left to the handling of user tasks, which reads it from the same
models; one they give to no element is named as well and subscribes nothing, because no job of
those workflows carries it. A task served elsewhere names no task definition and gives no type. Where the models cannot be read,
nothing is subscribed for the id and a WARN says so, because a guess could serve a user task as a
service task; the next start of the application serves those workflows. The models are read while
the workflow module starts its processing, right after its deployment reached the engine.

A method wired by element id names no task definition, so no job type can be composed for it, and
its workflows stand still; the start says so and names both ways out, as Camunda 8 does: wire the
method by task definition, or keep deploying the old model under its old id until its workflows
ended. Where a composed type is one a deployed process subscribes already, under `none` or under
`use-prefix` without per-process task definitions, nothing is subscribed twice, but the declared id
is recorded with its types all the same, because a job goes to the workflow module which serves the
process of its instance. A job of those workflows carries the variables of its scope, and inside a
multi-instance body only what the model held maps into it, which the version of the application
that deployed it wrote for the names its methods read then.

### 42. Phase one of a correlation judges the message by every version the engine holds of the module's processes

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine keeps no message nothing waits for: it answers `404` and drops it (pinned commit
`bdd795a3`: `publishCorrelatedMessageByName` and `publishDefinitionMessageByName` of
`internal/cluster/node.go` find no subscription, and `POST /v1/messages` carries no time to live).
So a message name no model waits for, a typo or a renamed message, would make phase two repeat its
publication for as long as `vanillabp.outbox.wait-for-visibility-at-most` allows, about four hours
by default, before the entry is blocked. Phase one refuses such a name where the application called,
and a name the newest version of a process starts it with as well, naming `startWorkflowByMessage`,
also where an older version waits for it: the engine hands a message no workflow waits for under its
key to a start event of the same name, and only the newest version of a process holds start
subscriptions (`ImportProcessDefinition` of `pkg/bpmn/definition_import.go` removes those of the
version before), so a correlation which comes before its workflow waits would start a new workflow.
It never asks the engine whether something waits: a subscription may not exist yet.

Which models count decides whether a correct correlation is refused. A workflow still running may
run on an older version of its process and wait for a message the deployed version renamed or
dropped, so the models of this start alone would refuse a correlation its workflow waits for. So the
deployment reads, once it took every file, the messages of every version the engine holds of each
process it deployed: the deployed version from the answer the deployment got back, and every other
version with one request for the list and one per version; the engine counts versions from one, so a
first version asks nothing more. So every start of the application costs one request per version of
each deployed process, a number which grows with every deployment of a changed model. That is the
answer of the Camunda 8 adapter, which judges the name by the models its cluster holds (its decision
19), read here while deploying. Another node, of a newer version of the application, may deploy a
newer version later, which waits for a message the picture of this start does not know. So, as on
Camunda 8, a refusal rests only on models read when it is made: before phase one refuses a name, it
reads every version the engine holds of the module's processes again, which is the only request
phase one makes, and only on its way to a refusal. Where the picture is not complete the check says
nothing, because a check which cannot see every model that may carry the name must never refuse: the
workflow module deployed no process in this start, a version could not be read (a WARN names it, and
the next start reads it again), or the module serves a process it brought no model for, such as the
old id of a renamed process (decision 41), whose models this reading does not cover. A message the
models declare under the plain name is compared by the name the engine holds, the one phase two
publishes.

### 43. A `404` on publishing a message is handed back without counting, although the engine also answers it after a correlation

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

At the pinned engine a `404` from `POST /v1/messages` has two causes. Mostly nothing waits for the
message under its key yet, and nothing was published. But where the message reached the waiting
element and the workflow failed right behind it on something the engine does not find, a called
process which is not deployed for example, the engine answers the same `404` for a publication
which correlated (GAPS 29). Decision 30 reads a failure from status, method and path alone, and the
two answers differ only in the engine's prose, so the adapter cannot tell them apart.

The publication is handed back as a `PhaseTwoRetryLater` in both cases. A counted failure instead
would block the entry after a few attempts and so lose the message published before its workflow
waits for it, which is what the outbox stands in for while the engine keeps no message (GAPS 5).
It would not remove the second receipt either, because a counted failure is repeated too. What the
second cause costs instead: the entry is repeated, with a message which names an incident behind the
waiting element as the other reading, until `vanillabp.outbox.wait-for-visibility-at-most` passed,
and where the workflow, after the incident was resolved, waits for the same message under the same
key within that window, a repetition is received a second time. A contract test of the client holds
the engine's answer, so a version of the engine which answers otherwise is noticed when the pin
moves.

### 44. The start markers are written while wiring, under a job type which names the process

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The markers of decision 26 are written in `wireBpmn`, right after `validateTaskWiring` of the
process, and not while preparing, as the plan had it. The core answers `startsAWorkflowOfItsOwn`
by whether the wiring of the process was validated (`isACalledProcess` of the platform's
`WorkflowTaskRegistry`), so asked in `prepareBpmn` it answers yes for a called process as well, and
the called process would get a start marker which hands the core a name its aggregate does not
know. The Camunda 8 adapter writes its start listener at the same point. A process nobody claims is
not wired, so it gets no marker.

The job type of the start markers of a process is `vanillabp__started__` followed by the id under
which the engine holds the process, one type per process and the same in every mode of
name-clash avoidance. `scopedTaskDefinition` would give every process the plain type
`vanillabp__started` under `none`, so the markers of every application which deploys to the engine
under `none` would share one type, and the job of another application's marker would wait out its
lock at a node which cannot serve it. The listener types of the Camunda 8 adapter carry the process
id for the same reason.

What is written carries ids which start with `vanillabp__`: a marker is
`vanillabp__started__<start event id>`, the flow from the start event to it the marker's id
followed by `__flow`. Where an element of the marker's id exists, nothing is written, so a model
which carries its markers is left as it is. The marker takes over every flow which left the start
event, those named by the event's `outgoing`, which the engine follows, and those whose `sourceRef`
names it. It is drawn as a shape of 60 by 40 points, its left edge 80 points right of the start
event's left edge and its middle on the start event's middle, and the edge which left the start
event leaves the marker. Nothing else of the diagram is moved, so a marker may cover an element the
modeller put closer than that; the plan's architecture had the shape copied from its neighbour,
which would cover the neighbour whole. A model without a shape for the start event gets none for
its marker.

*Superseded by decision 70: no start marker is written. The start reports are still written while
wiring, under the job type which names the process.*

### 45. A process called on an aggregate of its own is started without the caller's name

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine starts a called instance with the caller's business key and a copy of the caller's
variables, whatever the called process is (pinned commit `bdd795a3`: `resolveChildBusinessKey` and
`createCallActivity` of `pkg/bpmn/sub_process.go`). A process which is a workflow of its own, on an
aggregate of its own, would so hand the core its caller's name at its start marker, and the core
refuses a name no aggregate of the called process's class carries; the marker's job would end in an
incident. So where a claimed process calls a process of the same workflow module which the
platform answers `startsAWorkflowOfItsOwn` for, and which does not share the caller's aggregate
(`workflowsShareTheWorkflowAggregate`), its call activity gets `zenbpm:in businessKey=""`, which
the engine takes as an empty key, and an input mapping `source="=null"` of the called process's
aggregate id variable, which hides the caller's variable of that name in the called instance. The
called process's `@WorkflowStartedByBpms` method then builds its aggregate, as on Camunda 7, whose
call activity hands on no business key. The engine copies back only the outputs a call activity
maps (`PropagateOnlyMappedOutputs`), so the caller keeps its own id. The models are changed in
`deployResources`, once every process of the workflow module is wired, because the core answers
`startsAWorkflowOfItsOwn` correctly only for a process whose wiring it validated.

A call activity is left as the modeller wrote it where the modeller wrote a `zenbpm:in` of their
own, where it names its process by an expression or not at all, and where the called process
belongs to another workflow module or application, which the boot cannot judge; a mapping of the
id variable the modeller wrote stays as well. Camunda 8 hands on the caller's variables too and does
nothing about it.

### 46. The start marker writes the name only where the instance does not carry it

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The plan wrote the variables of `startWorkflowByBpms`'s result into the instance where `created()`
is true. But the core answers `created() == false` also where the instance carries a business key
and no id variable, and where the application's method named the workflow after an aggregate which
exists; in both cases the instance would go on without the variable its tasks and correlation keys
read the aggregate by. So the handler writes `result.variables()` with `PATCH
/v1/process-instances/{key}/variables` wherever the instance does not carry the result's id under
its name, and completes the job without variables. The application's own start carries the id, so
it costs the job and one transaction and no update.

Whether the instance carries the id is read from the instance, not from the job. The engine stores
the variables of a job when it creates the job and hands those out on every delivery (pinned commit
`bdd795a3`: `InputVariables` in `pkg/bpmn/jobs.go`, sent as stored by
`internal/cluster/jobmanager/server.go`); an update of the instance does not change them. So the
context handed to the core carries the job's variables with the id variable the instance holds now,
which the instance cache reads again wherever it did not hold the id. A second delivery after the
update, after a completion which did not reach the engine or a lock which was lost, therefore finds
the id and builds nothing, and writes nothing. It builds a second aggregate only where a node which
lags behind (GAPS 20) answers that read before it has seen the update, unless the application's id
is deterministic; like the window between the aggregate's commit and the update, which decision 25
names, this is what at-least-once delivery leaves over.

The marker's job is otherwise served like the job of a task: inside the module's drain, under the
renewal of its lock, with its commands repeated within the lock. A refusal or a method which threw
fails the job as decision 27 says, with the `retry-backoff` resolved for the task name
`vanillabp__started`, and not while the module shuts down; the job type is subscribed with the
`job-timeout` resolved for that name. The marker's job runs in the workflow's root instance,
because a marker is written into the process itself, so that instance's key is the
`nativeInstanceId`. A start event the deployed model does not hold, of an older version of the
process, is reported as a plain one. A process the module declares without a model, such as the
old id of a renamed process, subscribes the type of its start markers where a model the engine
holds under the id carries one, with the start events of the held models which carry them: a
workflow started right before the rename may still wait at its marker. A start marker needs no task
definition, so the held models are read for it also where every method serving the id is wired by
element id. Where no held model carries one, or where the platform hands no invoker of starts and
nothing could answer the marker's job, nothing of the kind is subscribed.

### 47. A start by a message is published one at a time per name, and its `404` is an ordinary failure

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine starts a workflow by a message through the subscription of the start event (pinned
commit `bdd795a3`): `publishDefinitionMessageByName` of `internal/cluster/node.go` reads the
subscription the name points to under the empty key, and `handleStartEventInstanceCreation` of
`pkg/bpmn/start_event_instance_creation_handler.go` marks it consumed and creates a new one before
it creates the instance. Two start messages of one name which arrive at the same moment both read
the old subscription, and the second finds it consumed: under the lock of that subscription, where
the engine starts nothing and answers `201`, or when it looks the subscription up by its key, where
it answers `404`. Against the pinned image, 40 start messages of one name sent at once were
answered 26 times `201` and 14 times `404`, and started 5 workflows; sent one after the other, 40
started 40. The answer names no instance (GAPS 1), so a `201` which started nothing cannot be told
from one which did, and nothing can repeat it.

So each node of the application publishes the start messages of one name one after the other: one
lock per name as the engine holds it, shared by every adapter id, held for the publication only;
the aggregate is loaded before. The outbox dispatches the entries of different aggregates on
parallel lanes, so without the lock a single node loses starts. The nodes of an application still
publish at the same moment, which is what remains (GAPS 30).

The plan made a `404` of a start message permanent. At the pin three things answer it: no start
event takes the name (nothing deployed starts the process with it, or another node deployed a
version without it after phase one judged the name, decision 42); a start on another node which
took the subscription at the same moment; and a workflow the engine created and failed right
behind the start event on something it does not find, which `Server.PublishMessage` of
`internal/cluster/server/server.go` answers as for a correlation (GAPS 29). A repetition cures the
second, which a permanent answer would block; only a deployment cures the first, which a retry-later
without counting would wait out for hours, the answer decision 43 gives a correlation, whose `404`
mostly means "not yet". The third does not happen to a process this adapter wired: its start marker
stands right behind every start event (decision 26), so the engine stops at the marker's job before
anything behind it runs, and answers `201`. So a `404` of a start message is an ordinary failure:
the engine's answer stays the cause of an exception which names the deployment, the start on
another node and `vanillabp.outbox.block-after-attempts`; it is repeatable and counted, so the
outbox repeats it with its backoff and blocks the entry after its attempts. A repetition first
passes the core's question whether the start happened already, the start row and then
`awarenessOfWorkflowForRedispatch`, which under `message-start-lookup: scan` finds a running
workflow by its id variable. Where the platform hands no invoker of starts, so no marker is written,
the third case costs a second workflow at each repetition.

### 48. A message start event which maps its outputs passes the aggregate id on

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine applies the output mappings of a message start event to the variables of the message
before it creates the instance (pinned commit `bdd795a3`: `handleStartEventInstanceCreation` and
`mapStartEventTriggerVariables` of `pkg/bpmn/start_event_instance_creation_handler.go`, through
`PropagateMappedOutputsOrAll` of `pkg/bpmn/runtime/varholder.go`). Where the event maps no output,
the instance gets every variable of the message; where it maps any, it gets the mapped ones only.
A start by a message sends the aggregate id in its variables, because the engine takes no business
key with a message (GAPS 1), and the start marker behind the event (decision 26) is how the core
learns which aggregate the instance belongs to. An output mapping a modeller wrote for a business
variable would drop the id, and the marker would hand the core a start which names no aggregate:
the core takes it for a workflow started past VanillaBP, and without a method to build an
aggregate for such a start the marker's job ends in an incident, while the aggregate the
application saved never gets its start row.

So while wiring a claimed process whose start the platform hears, every message start event of
the process itself which maps outputs, but none to the aggregate's id variable, gets one more
output, `source="=<id variable>" target="<id variable>"`, behind the modeller's. An event without
outputs is left as it is, because it passes every variable on by itself, and so is an event whose
modeller maps the id variable, whose mapping is theirs. A message which does not carry the id
variable, sent past VanillaBP, still starts the instance: the engine maps the missing variable to
nothing, as it does for any source the message does not hold, and the marker reports the start as
one nobody named, as before.

### 49. A push of the workflow writes the root and every instance which runs below it

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The engine evaluates a gateway's condition on the variables of the instance its token runs in, and
an instance it starts below another one holds a copy of its own (decision 35). Measured against the
pinned engine (`ZenBpmAggregateChangedIT`, `ZenBpmRestClientContractIT`): a value written into the
root does not reach a gateway inside a running embedded sub-process, and an iteration of a
multi-instance sub-process holds its item and what the element maps in, and once it waited it
reads nothing else of its workflow (GAPS 31). A write into one parallel iteration is seen by that
iteration alone and is not lost. A write into the instance of a multi-instance body reaches an
iteration which starts later only through an input mapping of the element, which the engine
evaluates in that instance.

So a push without a task writes the workflow's root and then every instance below it which runs
(`active` or `failed`), at any depth: embedded and event sub-processes, multi-instance bodies and
their iterations, and called instances. Each instance is written before the instances below it are
read, so one started meanwhile copies the new values from its parent. An instance a call activity
started on another aggregate is not written and not entered: what runs there is not this
aggregate's business, as the Camunda 8 adapter stops at a called process which does not carry the
aggregate. The engine hands a called instance a copy of its caller's variables, the caller's id
variable included, and decision 45 empties only the business key and the called process's own id
variable, so neither the caller's id variable nor the business key can tell. Where a workflow
service claims the called process, the platform's wiring decides, as it does for the rewrite of
decision 45 while deploying: the called instance is entered only where the called process shares
the aggregate of the process of the instance which called it. A called process the platform does
not know is entered only where its business key or the aggregate's id variable names the
aggregate. An instance which ended between its reading and its writing (`409`) is passed over with
everything below it; a `404` is thrown, because a node which lags behind answers it for an
instance it does not know yet (decision 34), and the outbox repeats the push.

The root is the instance of the key VanillaBP wrote down for the workflow, where it runs, belongs to
the process and names the aggregate (decision 25), else the instance the business-key search finds
which the process was started with or a call activity started (a called process runs a workflow of
its own; the probes find it too), not an embedded sub-process or an iteration, else, under
`message-start-lookup: scan`, the running instance of a process a message starts whose id variable
names the aggregate, as the probes find a workflow. Where none runs, the push is a warned no-op,
because the core found the workflow when it dispatched the push. Where the engine did not answer for
the key and nothing else finds the workflow, that failure is thrown and the outbox repeats the push:
a workflow the engine started has no business key, so the key is the only way to it, and an engine
which did not answer says nothing about whether the workflow ended. The probes keep taking such a
failure as no answer of the key, because their search reports an engine it cannot ask.

The cost is one read of the children per instance which runs, a leaf included, and one write per
instance which runs. A push into the scope of a task stays a write of the instance the task's job
waits in and nothing else: the task's completion writes the values up to the root (decision 35).
It is not skipped while a handler holds the task, which the plan asked for: no field of the row the
core hands over (`PhaseTwoRequest#taskRecord()`) says that a handler holds it, and a missing row
says nothing either (no delivery log, a row removed by retention), so skipping would lose pushes; a
handler which runs sees the variables of its job's creation either way. A job the engine answers
`404` for is thrown and repeated by the outbox: the engine keeps a job until the history of its
instance is removed, so the answer comes from a node which lags behind (decision 34).

### 50. A user task the application cancelled is told as cancelled, as Camunda 7 tells it

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

`cancelUserTask` fails the user task's job with the BPMN error the application named, and the
engine sets a job `terminated` once a boundary error event or an error event sub-process catches
the code (`processBoundaryErrorEvent` in `pkg/bpmn/jobs_api.go`,
`pkg/bpmn/engine_error_event_subprocess.go` at the pin). So the user-task poller lists it as
terminated and tells the application `CANCELED` (delivery id `<key>-canceled`, decision 12), a
moment after the application cancelled the user task itself.

That notification is told. The Camunda 7 adapter does the same: `handleBpmnError` deletes the task,
and its `delete` listener delivers `CANCELED` (`Camunda7TaskProcessingIT#cancelUserTaskRoutesBoundary`
and its Quarkus twin assert it). The Camunda 8 adapter has no answer, because no cluster up to 8.9
can cancel a Camunda-managed user task by BPMN error. The platform takes the notification without
harm: it is a delivery of its own (the event is part of the delivery key), so it runs the method
with `CANCELED` once and records it, and it closes the records of the user task which phase two of
the cancellation closed already. A method which asks for `CANCELED` therefore hears of a
cancellation it caused itself, as on Camunda 7, and one which must tell the two apart keeps what it
did in its aggregate.

Suppressing it was rejected. A node could remember the keys it failed, but only for a while and only
on that node: the poller of another node of the application, or the same node after a restart,
would still tell it, so the application could not rely on the silence and would need the
aggregate's memory all the same. And a user task cancelled by an error the model does not catch
raises an incident instead and stays `failed`, so it is told nothing.

A completion is never told as a cancellation: the engine sets a completed job `completed`, which
the poller does not list.

### 51. The probes and the checks of a task and of a user task find no job of the other kind

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

A user task is a job of the engine, as a service task is, so one key could be handed to the
commands of either kind and the engine would take it. The platform keeps the two apart: an
application names a task id to `completeTask` or `cancelTask` and a user-task id to
`completeUserTask` or `cancelUserTask`, the platform asks `awarenessOfTask` for the first and
`awarenessOfUserTask` for the second, and on every other engine the two kinds of id live in
namespaces of their own, so the command of the other kind finds nothing. Where the platform's record
of deliveries says that the id belongs to the other kind, it does not answer the election from the
record but asks the adapters, and it says so in its `TaskNotFoundException` only where every
adapter answers that it does not know the task (`DeliveryRecords#locate`,
`MigrationProcessService#unknownToEveryBpms`). An adapter which answered both probes alike would let
`completeTask` complete a user task on ZenBPM, which fails on every other engine, and would cost the
application the platform's message which names the right method.

So both probes read the job and answer `UNKNOWN_TO_BPMS` where its element type says the other kind
(`USER_TASK` is a user task, every other type a task), without reading its instance, and the check
before the commit of each kind throws `TaskNotFoundException` for a job of the other kind, whatever
its state, naming the element and the methods which end it. The check says the same where phase one
runs without a probe, as it does where a record of the platform which names no kind answers the
election. The handlers of both kinds are one class,
built once per kind, whose messages say "task" or "user task".

### 52. The end marker reports an end only where nothing else of the workflow runs, and no error end event gets one

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The end markers of decision 26 are written in `wireBpmn`, right after `validateTaskWiring`, for the
reason decision 44 gives for the start markers: the core answers `workflowEndedHandlerExists` with
no for a called process only once the wiring of the process was validated. The job type is
`vanillabp__ended__` followed by the id under which the engine holds the process, a marker is
`vanillabp__ended__<end event id>`, the flow from it to the end event the marker's id followed by
`__flow`, and an element of the marker's id is never written twice. The marker takes over every
flow which led to the end event, the event keeps its definition, and the marker is drawn as a shape
of 60 by 40 points whose right edge is 80 points left of the end event's right edge, its middle on
the event's middle.

**Which end events.** A none, a message and a terminate end event of the process itself get one. An
error end event gets none. Where nothing catches its error, the pinned engine raises an incident
there (`unhandled error end event <id>: <code>`) and the instance stays active without a token,
which `ZenBpmMarkerTasksIT#anUncaughtErrorEndEventRaisesAnIncident` measures; Zeebe raises an
incident as well, and the Camunda 8 adapter, whose listener sits on the process, then reports
nothing. Where an error event sub-process of the process catches the error, the workflow goes on in
the sub-process. In neither case does the workflow end at the error end event.

**When the end is reported.** A terminate end event ends the workflow whatever else of it runs, so
its marker reports at once. Every other end event ends the branch which reaches it, and the engine
completes the instance only where no token, no job and no event sub-process of it is left
(`handlePlainEndEvent` in `pkg/bpmn/engine.go`). So before it reports, the handler reads where the
tokens of the instance stand (`activeElementInstances` of `GET /v1/process-instances/{key}`):

- A token stands at any element but an end marker or an end event (where the job of a message end
  event holds it): another branch goes on. The job is completed without a report, and the end the
  last branch reaches is reported.
- No token stands anywhere else, but a child instance of the instance is active: an event
  sub-process, which no token waits for, still runs, and the workflow ends once it ended. The job
  is left to its lock, so the engine hands it out again after its `job-timeout`, until the
  sub-process ended.
- Nothing else runs: the end is reported. A read which a lagging node answers without the
  instance leaves the job to its lock as well.

The context names the end as `COMPLETED`, the end event, the job's instance as the workflow (a
marker sits in the process itself, so that is the root of decision 28), the instance's business key
where it has a non-empty one, its version and the moment of the report as the end time. The core
reports every task it believes open in the workflow as cancelled before the `@WorkflowEnded` method
runs, and the job is completed only after the core committed, so the instance ends after the
report. A report which threw fails the job as decision 27 says, with a message naming the
`@WorkflowEnded` method and the `retry-backoff` resolved for the task name `vanillabp__ended`, and
not while the module shuts down; the type is subscribed with the `job-timeout` resolved for that
name. An aggregate the application deleted is skipped by the core, and an instance which names no
aggregate is not reported; in both cases the job is completed and the workflow ends.

**Which model says what an end event is.** Whether an end event is a terminate end event is read
from the model of the instance's own version (`GET /v1/process-definitions/{key}`), once per
version, and not from the model this application deploys: an instance of an older version runs on
the model it started with, and the same id may name a terminate end event in one version and an end
of a branch in another, or none at all. A model which cannot be read leaves the job to its lock.

**The markers of older versions.** The type of a claimed process's end markers is subscribed
whatever this application's model gives a marker, wherever the module subscribes a type anyway,
which it does wherever it writes start markers. An instance of a version deployed while somebody
listened to the end of its workflows still waits at its end marker after nobody does any more
(a release removed the last `@WorkflowEnded` method, or switched the release of the records off),
and a job nobody takes stops it there for good, without an incident. Such a marker's job is
completed without a report, as the application deploying the current version would want, also where
the platform hands no invoker of ends at all. A process
declared without a model subscribes the type where a model the engine holds under the id carries end
markers and the platform hands an invoker of ends, whoever listens, as decision 46 says for the
start markers. A module which subscribes no type at all, whose processes have neither a task, nor a
start marker, nor an end marker of their own, opens no job stream for them, so an adapter id without
one still starts; a workflow of an older version of such a module waits at its end marker until a
version of the application listens again.

**What this leaves over.** Two branches whose end markers wait at the same time may both report the
end, which the platform delivers at least once anyway: they were reached together, or the job of the
first one waits for a handler slot, a lapsed lock or its retry while the second branch reaches its
own. An end reached while an event sub-process runs is reported up to one `job-timeout` of
`vanillabp__ended` after the sub-process ended, with an INFO line at every delivery until then. A
message end event's own job runs after the report, because no marker can stand behind an end event.
A workflow which ends in an interrupting event sub-process, or in an error event sub-process which
caught an error end event, passes no end marker of the process itself and is not reported; Camunda 8
reports it, because its listener sits on the process. A read of the tokens which a lagging node
answers (GAPS 20) can show a branch where it stood a moment ago, so where two branches end at once,
both markers may see the other one still running and the end is not reported.

### 53. A user task's cancellation carries the id under which the core reports it at the end of its workflow

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The report of the end of a workflow (decision 52) makes the core report every task it believes open
in that workflow as cancelled, user tasks included: the notification of a user task's creation left
an open record which names the root instance as the workflow (decision 28). The core names that
cancellation after the task, its delivery id is the task id (`DerivedCancelations` of the
platform). The poller of decision 12 told the same cancellation again under `<key>-canceled`, which
the core ran as a delivery of its own, so the application heard it twice, without any restart.

So the poller tells the cancellation of a user task under the job key alone, which is the task id.
Where the core reported the cancellation at the end, it answers the poller's notification from its
record, and no method runs a second time
(`ZenBpmUserTaskRestartIT#aUserTaskTheEndTookAwayIsToldOnceAcrossARestart`, before and after a
restart). Where it did not, the poller's notification runs the method: the method threw at the end,
which leaves the record open (`#aCancellationTheEndCouldNotReportIsToldByALook`), or it takes no
`@TaskId`, so the creation left no open record to report. No cancellation is ever left out. A draft
of this decision, written before the merge, kept the poller from telling a cancellation of a
workflow which completed after its end marker; the reviews measured that it then lost both of those
cancellations, so it was dropped. The job stream never hands out a user task's job, so no delivery
of the stream carries that key, and a creation keeps `<key>-created`.

What this leaves over: where `vanillabp.delivery.release-on-workflow-end` releases the records of a
workflow when it ends, the record of the cancellation is gone by the time the poller sees the
terminated job, which the engine sets only once the end marker's job was completed. So the
application hears that cancellation twice
(`ZenBpmUserTaskRestartIT#aUserTaskTheEndTookAwayIsToldTwiceWhereTheEndReleasesTheRecords`). The
platform delivers every notification at least once, and a method which takes `CANCELED` has to bear
a second one there.

### 54. The iteration a task runs in is read from the multi-instance body, and only where a method asks for it

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

ZenBPM hands a job no index and no total of the iteration it runs in, and no `loopCounter` or
`nrOfInstances` variable either (GAPS 16). What it keeps, measured on the pinned engine
(`ZenBpmRestClientContractIT#theIterationsOfAMultiInstanceElementAreKeptInTheOrderOfTheirItems`), is
one body per activation of a multi-instance element: an instance of the process type
`multiInstance` under the instance the element stands in, which holds a copy of that instance's
variables. An iteration of a multi-instance sub-process or call activity is a child instance of the
body, which holds the item; an iteration of a multi-instance task is a job of the body, which carries
the item. The body creates one iteration after the other, each with the item at the number of
iterations created before it, and an iteration which ended stays listed until the body ended. The
collection the iterations take their items from is evaluated once, when the element is entered,
and kept in the history of the instance the element stands in, at the entry of the token which
waits there for the iterations, under the name of the input element (`""` where the element names
none); the engine reads it from there for every iteration, never from the body
(`ZenBpmRestClientContractIT#theCollectionOfAnActivationIsKeptInTheHistory`).

So `ZenBpmMultiInstance` answers `getMultiInstances()` by walking up from the job's instance: every
body met is the next multi-instance element around the job, from the inside out, as the model of the
instance's version tells it, read once per version. The index is the position of the job's
iteration among the iterations of its body, ordered by the moment the engine created them and then
by key; the element is the item of that iteration; the total is the size of the collection the
engine iterates over, read from that entry of the history, whatever expression the modeller wrote.
The body's copy of the variables is no source for it: a completion writes the aggregate's values
into every instance up to the workflow and a push into every instance below it (decision 49), so
the copy holds the aggregate's list as it is now, while the engine goes on with the list it
evaluated (`ZenBpmMultiInstanceIT#aCollectionChangedWhileTheIterationsRunKeepsItsTotal`). Where
the instance shows no token at the element, the history holds no list for it, or two activations of
the element wait at once over collections of different sizes, the total is `-1`, as Camunda 8
reports a total it cannot tell. The map is keyed by the ids of the multi-instance elements, the
outermost first. The iterations of a body and its total are kept, bounded by
`instance-cache-max-entries`; the iterations are read again where the iteration asked about is not
among them yet, as the next iteration of a sequential element, and a total of `-1` is read again at
the next ask, because a node which lagged behind may have caused it.

Where the walk meets an instance a call activity started, it goes on in the caller: the called
process runs in the caller's iterations, which the platform asks for as names the called model does
not know. The caller's call activity is the one of the caller's model which calls the process and
iterates exactly where the called instance hangs under a body; where the caller's model calls the
process from more than one such call activity, the one at which the instance the called one hangs
under waits. Where that leaves none or more than one, the walk stops there, the caller's iterations
are not told, and a WARN says once per version and called process how to have them told.

Camunda 8 writes input mappings at deployment instead, so that every job carries its index, total
and element without a read. ZenBPM has no `loopCounter` for an index mapping to read, and decision 26
keeps the rewriting of a model to what VanillaBP needs; a mapping of the total alone would still
leave a read for the index. The core asks `getMultiInstances()` only where a parameter of the method
binds an iteration, so the reads are made only then, on the handler thread inside the platform's
transaction, once per delivery for all parameters of the method; a job outside every multi-instance
element costs its walk up and no read of a model. A read which fails, through the delivery's
repetition bounded by the job's lock, fails the method's invocation as an exception of the method
would, so the job is failed with its `retry-backoff`. The notification of a user task reads its
iterations the same way. Once the engine hands out `loopCounter` and `nrOfInstances`, the walk
goes.

### 55. The version catalog reads the versions and their tags from the engine's list of definitions

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

A job carries the version of its definition, so `@WorkflowTask(version = "1")` and every other
specification made of numbers needs nothing from the engine. A specification which names a version
tag needs to know which version carries the tag, and only the engine knows that. At the pinned commit
`bdd795a3` the engine reads the tag of a model from the `versionTag` extension element of its
process, in any namespace (`extractProcessVersionTag` of `pkg/bpmn/xml_loader.go`), keeps it with the
definition, and hands it out in its list of definitions (`GET /v1/process-definitions`, `versionTag`
of each item) and with each definition. It gives a tag to one version of a process only (GAPS 32).

So every adapter id has one `ZenBpmProcessVersions`, a `CachingProcessVersionCatalog` of the
platform. It lists the definitions under the process's id as the engine knows it, scoped as the
deployment scopes it, with one request for every version and its tag (decision 14). The version a
deployment of this start ended up with, with its tag, is recorded from the deployment's answer,
without a request. `wireBpmn` registers the catalog for every process a workflow service claims, as
the Camunda 8 adapter does, after the platform validated the process's tasks; a process nobody
claims gets no wiring call at all. `processVersionCatalogOf` hands out the same
catalog for a process id a workflow module declares without bringing a model for it, such as the old
id of a renamed process, because the catalog asks by the id scoped as the deployment of that id
scoped it; an adapter id without clients has no engine to ask and answers `null`.

Registering the catalog switches on what the platform does with one, which this adapter, built
without it, did not have: a tag no version carries is reported once at startup, a task of the version
a start deployed which no method serves for that version ends the start (platform decision 126), and
the versions older than the deployed one are checked.

Because a tag names one version, a model deployed again with the tag and the content of an older
version, as a workflow module rolled back to an earlier release brings it, gets that older version
back (`200`, unchanged), while the engine starts every new workflow on its newest version. The
platform checks the methods against the version a start deployed and the versions older than it,
so the newest version, on which every new workflow runs, would be checked by nobody, and the
application would start workflows on a model it does not bring. So where the engine answers a
deployment as unchanged, the deployment compares the version it got with the newest version the
catalog lists (the same list request the platform's check reads afterwards), and where an older
version came back it ends the start, naming the file, both versions, the tag and the fix: a tag no
version of the process carries yet, or none, with which the engine deploys the model as its newest
version. A model the engine created is always its newest version and costs no list request here.

### 56. A start reads each model the engine holds once, and the questions about a held version read it from there

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

Four questions of a start read the models the engine holds of a process, every version of them: the
open tasks the platform asks for before anything is deployed (`openTaskCount`), the messages every
version waits for (decision 42), the job types a process declared without a model needs (decision
41), and the platform's check of the versions older than the one a start deployed, which asks the
version catalog of decision 55 for the tasks, the start events, the elements which put a second
token into a workflow and the identifiers of each such version. Each read costs a request
(`GET /v1/process-definitions/{key}`), and each of them read the same models on its own, so a start
read the model of an old version up to four times. A definition never changes once the engine
created it, so its key names its model for good.

So the client factory of every adapter id keeps the models it read, by definition key
(`ZenBpmHeldModels`), and every one of those questions reads a model through it
(`ZenBpmClientFactory#heldBpmnOf`); the model a deployment of this start got back is taken from
`ZenBpmDeployedProcesses` without any request. A start reads each model once; the deployment's own
`GET` of the definition it created stays, because it learns the version and the tag from it. The
cache keeps at most 8 Mi characters of BPMN and drops the model asked for longest ago first, so an
engine which holds a great many versions costs requests, not memory; it lives as long as the
application, because a key never names another model. That goes beyond what the platform's contract asks
(`ProcessVersionCatalog#identifiersOfVersion`: hold a model "while the version is being asked about,
and drop it afterwards"), because the questions which read the same model are asked at different
moments of a start, `openTaskCount` before anything is deployed and the check of the older versions
after the deployment, and the bound caps what keeping them costs.

The catalog keeps the definition key of every version from its list request, so a question about a
held version costs no search for the key; a version neither listed nor deployed by this start costs
one more list request. It answers about a held version from its model the way the wiring speaks
about the model it deploys: its tasks and user tasks without the markers the adapter wrote, with
their task definitions without the deployment's prefixes, each naming the multi-instance elements
around it which hand no item to an iteration (the rule `ZenBpmMultiInstanceItems` applies to the
model it deploys); the start events of the process itself; the elements which put a second token
into a workflow; and the identifiers the model declares, read without rewriting it, the job types of
the markers left out. Where the version is not held any more, or its model cannot be read, the answer
is `null`, with a WARN where the engine failed, which the platform reads as "this adapter cannot
say".

How many workflows run on a version is what the engine counts: the totals of two searches for one
item each (`GET /v1/process-instances`, filtered by the definition key, `state=active` and
`state=failed`), whatever their number (decision 14). Each search names the earliest creation time
there is (`createdFrom=1970-01-01T00:00:00Z`) as its lower bound: at `bdd795a3`
`FindProcessInstancesPage` of `internal/sql/queries/process_instance.sql` searches the index of the
definition's instances by creation time only where a definition and a lower bound are both given,
and otherwise reads every instance the partition holds. A failed instance carries an incident which an
operator resolves, so it still runs, as the probes count it. At the pinned commit `bdd795a3` the
search finds the instances a call activity started as well (`GetProcessInstances` of
`internal/cluster/server/server.go` includes the process type `callActivity` unless child processes
are asked for), so the workflows of a called process are counted, and its total is the sum of exact
counts per partition. Where the engine does not answer, the count is `null` with a WARN.

What a workflow of an older version misses is read from the models, because this adapter brings
VanillaBP's behaviour by writing it into the model it deploys (decision 26): the end markers the
model this start deployed carries and an older one lacks, through which the end of a workflow is
reported; the start markers alike; and the names the deployed model maps into a multi-instance body
which an older one does not map in. Markers are written for every event of a kind at once, so a
version holds them or does not. Only what the deployed model has is named, and a process id this
start deployed nothing under, such as a declared one, is answered `null`, because there is no model
to compare with. Only the older versions on which workflows run are compared, because the platform
tells the answer to those workflows: the platform asks the count of every older version right before,
and the catalog keeps the last count of each version, so the comparison asks the engine nothing more;
a version whose count the engine did not give is compared as well, because nobody can say that none
runs on it. The models are read one after the other, and of each only what it carries of the
markers and mappings is kept, so a process with many versions does not hold all their models at
once.

### 57. The viewer finds the workflow by its business key, and merges what the engine keeps apart into one history

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The viewer/history API of the platform answers in this adapter's own ids, and the core adds the
namespace of the adapter id. The id of a definition is its key at the engine, as a decimal number,
and its BPMN is the model as the engine holds it, read through the models a start keeps (decision
56): the markers the adapter wrote and their diagram are part of it, so every element the history
names is drawn. An id which is no key, and a definition the engine answers `404` for, are unknown;
an engine which does not answer throws, because "unknown" tells the application that the
definition is gone.

**Which workflow.** The core hands the viewer methods the aggregate id only, not the key of the
workflow it hands the probe of the same read. The aggregate id is the workflow's business key
(decision 25), so the viewer searches the instances of the process under that key, every page, with
the earliest creation time as the lower bound so the engine searches its index (decision 56): one
which runs is shown, else the one created last, by creation time and then key. The engine leaves the
instances of embedded sub-processes and multi-instance elements, which carry the business key as
well, out of that search, and the viewer passes them over all the same. Where the search finds no
workflow which runs, and `message-start-lookup` is `scan` and the process has a message start event,
the viewer looks for a running workflow by its id variable as the probes do (the same lookup,
bounded by `message-start-lookup-max-instances`), so a workflow a message started is shown where the
probe found it. A read which finds nothing is repeated every quarter of a second until
`workflow-visibility-timeout` passed: the probe found the workflow a moment before, a node which
lags behind may not show it yet, and nothing repeats a read of the viewer later. Any other workflow
without a business key, one the engine started by a timer, one a message started outside the scan or
which ended, or one somebody started past VanillaBP without one, is not found and is answered as
unknown after that window, which the core turns into its not-found exception. Keeping the key the
core hands the probe for the viewer call which follows was rejected: it would tie the viewer to the
order in which the core calls, which the platform's contract does not promise. A search the engine
does not answer throws, naming the keys of the engine's address and of the time a request may take.

**The history context** of a call activity is the key of the instance it started, as a decimal
number. A context is served only where it names an instance of the process type `callActivity`
whose parents, read through the instance cache, lead to the workflow found, so a call activity of
a called process has its context served as well, and the history of another workflow cannot be
read through a context made up; such a context is answered as unknown with a WARN. The instance of
a context and each parent on the way up, which a node lagging behind may not show yet either, are
read again within the same window, one deadline for the whole read; a walk which meets a root other
than the workflow is refused at once.

**The definitions** are the one the workflow, or the context, runs on, and for each call activity
of its model the definition the engine would start now, resolved as the engine resolves a
`calledElement` at the pinned commit (`ResolveVersion` of `pkg/bpmn/model/extensions/io_mapping.go`,
`resolveCalledProcessDefinition` of `pkg/bpmn/sub_process.go`): the latest version, the version of
a number, or the version which carries a tag, and where none does, the version a tag
`v<number>` names, the number read without the whitespace around it, as Go reads it. Call
activities which start the same definition share its entry. One which names no process, and a
process the engine holds no such version of, are left out; so is a binding with which the engine
refuses to deploy the model (`validateCallActivityVersions` of `pkg/bpmn/model/bpmn20/helper.go`
runs `ResolveVersion` on every call activity while the model is parsed), which only a file the
engine never held can carry. Camunda 8 answers the version the application
deployed; the engine resolves at runtime, so this answers what it would start.

**The history.** At the pinned commit the engine keeps the elements of an embedded sub-process in a
child instance of the process type `subprocess`, and an activation of a multi-instance element as
one entry in the instance the element stands in and a body of the process type `multiInstance`,
which holds an entry per iteration
(`ZenBpmRestClientContractIT#theHistoryOfAnInstanceHoldsItsOwnLevel`). An event sub-process runs in
a child instance of the process type `subprocess` as well, but writes no entry into the instance it
stands in (`buildEventSubprocessInstance` of `pkg/bpmn/event_subprocess_subscription_handler.go`,
`ZenBpmRestClientContractIT#anEventSubProcessWritesNoEntryWhereItStands`), so nothing in that
history says a child is there: the viewer reads the children of every instance whose model has an
event sub-process, and reports a child whose history starts at the start event of one as an
`EVENT_SUB_PROCESS` element, from the creation of the child to the latest end of its entries, as
Camunda 8 reports it. The viewer reads each of them and merges their entries, ordered by the moment
they were entered and then by key, so the workflow's history reads as Camunda 8's does: the entry of
a multi-instance element where it stands is reported as `MULTI_INSTANCE`, as Camunda 8 reports the
body, and each iteration with the type of the element. An instance a call activity started is a
workflow of its own and stays out; the call activity names it as its secondary context. The engine
names no call activity in the instance it started, but creates that instance right after the entry
of the call activity, under a larger key of the same partition, so each entry of a call activity
takes the first instance of its called process with a larger key which no entry before it took, the
entries taken in the order of their keys. The entries of the markers the adapter writes into a model
(decisions 44 and 52), and those of the flows to them, are left out, because they are the adapter's
means to hear the start and the end of a workflow, as the listeners of Camunda 8 are, which its
history never shows. An element with an incident nobody resolved carries the engine's message, read
only for an instance a list of instances counts incidents for, or for one read by its key which
runs. The engine keeps no state of an element and no end of an instance, so no element is reported
as cancelled and the end of a workflow which ended is the latest end of its elements, those of its
sub-processes and event sub-processes included, because an interrupting event sub-process ends the
workflow after its own last element.

A history the engine does not answer, and the model of a definition or the versions of the processes
it calls which cannot be read, cost what they would have told: the elements are reported as `null`,
which the platform's contract names as the answer of a BPMS which keeps no history and not as an
error, and the definitions of the call activities are left out. The first such failure is a WARN,
the next ones are DEBUG until a read of the viewer succeeds again.

What a read costs (decision 14): the definitions cost the search, the model once (it is kept), and
one list of versions per process called; the history costs the search, the model, and for the
workflow and each of its sub-process instances and multi-instance bodies its pages of history, one
read of its children where an entry of it starts one or its model has an event sub-process, and its
incidents where some are counted; a context adds one read of its instance, and one for each parent
the instance cache does not hold; a read which finds nothing is repeated within the window; under
the scan, a search which finds no workflow which runs adds the scan's pages.
`ZenBpmWorkflowViewerTest` pins these numbers.

### 58. The health check stays UP while the job stream is down, however long

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The entry an adapter id adds to the platform's health check (the readiness check on Quarkus) asks
the engine's readiness probe over REST and nothing else. A job stream which cannot reach the
engine, for a wrong `grpc-address`, a TLS mismatch or a blocked gRPC port, leaves it `UP` for as
long as it lasts; the entry names the stream's state as the detail `jobStream`
(`down since <instant>, <n> attempt(s)`), so an operator who looks sees it. Turning the entry
`DOWN` after the stream was down for some bound was rejected. A readiness probe which goes down
takes every replica out of service, and a configuration error of the gRPC side would take them out
all at once, without fixing anything, while the work that goes over REST (starts, correlations,
the probes, the viewer) still succeeds. It would also need a bound, which is either one more key or
a value which fits nobody. Camunda 8 decides the same way: its health asks for the topology and
never for its job workers. What an operator alerts on instead are the adapter's meters (decision
59): `vanillabp.zenbpm.stream.reconnects` rising while `vanillabp.zenbpm.jobs.received` stays flat.
The README's section "Health" says so, and `ZenBpmHealthTest` checks that an engine which answers
ready is `UP` while its job stream keeps failing.

### 59. The adapter's own meters: one binder per application, counted where each event happens

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

What the adapter measures on top of the platform's meters is the interface `ZenBpmMetrics` of the
core, written without a metrics library, with `NONE` for an application without one, and its
Micrometer implementation `MicrometerZenBpmMetrics`, with Micrometer as an optional dependency of
the core and of both platform modules, as Camunda 8 does it. There is one binder per application:
the platform module registers it where Micrometer is there (Spring Boot by the class name
`io.micrometer.core.instrument.MeterRegistry`, Quarkus by the build step of the Micrometer
extension on the deployment classpath), and hands it to every deployment service, which registers
its adapter id. An application's own bean of `ZenBpmMetrics` takes the binder's place: on Spring
Boot the binder is missing-bean conditional on the interface, and on Quarkus the deployment
services prefer a bean of any other producer to the binder. A default bean would not do on Quarkus:
Arc leaves a default bean out of every lookup of a type another bean has, and Micrometer's own
binders are `MeterBinder`s too, so the registry would never be handed the adapter's binder. Every meter carries the adapter id as the tag `adapter`, so two adapter ids publish
two sets which differ in that tag only, and an adapter id without clients registers nothing. The
counts are kept in the binder, one `LongAdder` per meter and adapter id, and a registry is handed a
function counter which reads it: nothing counted before a registry is bound is lost, and every
registry the binder is bound to reads the same number. The counters of an adapter id exist from its
registration on, at zero.

Each counter moves where its event happens, never through a callback a class would have to know
about:

- `jobs.received` in the dispatcher, for every job the stream hands over, and `jobs.redelivered`
  among them for a delivery token above 1. At the pinned commit the engine raises the token of a job
  with every delivery it records, starting at 1 (`RecordJobDeliveries` of
  `internal/cluster/partition/partition_persistence.go`), so a token above 1 says that the engine
  handed the job out before, for whatever reason, a lapsed lock, a retry after a failure or a parked
  task coming back. No memory of the adapter is needed for it, and a restart changes nothing. A
  token of 0, which a leader issuing no tokens sends, counts as no redelivery.
- `jobs.queued` in the dispatcher, once per delivery which is still waiting once its arrival looked
  for a slot. It is a counter, not a gauge of the queue: the queue is a `ConcurrentLinkedDeque`,
  whose size is no plain number.
- `jobs.completed` and `jobs.failed` in the handlers, once the engine took the answer: a completion
  and a BPMN error count as completed, because a BPMN error is an outcome the method chose; a failure
  with or without retries counts as failed. The start and end markers count alike, because their
  jobs are jobs of the engine and part of `jobs.received`. A task left open counts as neither, nor
  does an answer which found the job gone. Its later completion or cancellation through the process
  service does not count either, and neither does a user task's: the job meters count what the
  handlers answered, so that they add up against `jobs.received` on the node which received the
  jobs, as Camunda 8 counts the jobs its handlers took. Phase two runs on whichever node the
  application calls, outside the handler slots.
- `lock.renewed` in the lock renewal for every extension the engine granted to a running handler,
  and `lock.lost` for a renewal which ended while its handler ran, because the engine said the lock
  is lost or could not be asked before it lapsed; the extension which parks a job is neither.
- `usertasks.polls` in the poller, once per look, a look the engine did not answer included.
- `stream.reconnects` is a function counter on `ZenBpmJobStream#reconnects()`, and the gauges
  `slots.busy` and `slots.free` read the executor's semaphore. These are in memory already, so they
  are read at every collection: the platform's `CachedGaugeValue` is for a measurement which asks
  something, and would only make them stale.

The names are a public contract from the first release on. The README's section "Metrics" lists
them, and `MicrometerZenBpmMetricsTest` fails where that list and the meters differ.

### 60. A finding of the start goes to the platform's report under its scope; what a deployment step refuses is thrown

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

What the adapter finds while an application starts is said once, in the block the platform writes
at the end of the start (decisions 96 and 97 of the platform): it is handed to the platform's
`StartupReport` through `ZenBpmFindings`, never logged by the check which found it. These
findings are:

- the notices, warnings and refusals of the validation of the keys;
- a workflow module under `name-clash-avoidance: none`, and `message-start-lookup: scan`;
- an engine of another commit, or one which does not say its commit;
- a model or a list of versions the start could not read;
- a count of workflows the start asked the engine for and did not get;
- a process id declared without a model, where something its methods name does not reach its
  workflows.

Where no report was handed in, as in a test which builds an adapter id by hand, a finding goes into
the log as `<scope>: <message>`, at the level the report would use.

The scope of a finding is what it is about: `zenbpm adapter '<id>'`, `workflow module '<module>',
zenbpm adapter '<id>'` or `process '<process>' of workflow module '<module>', zenbpm adapter
'<id>'`, the last as the platform scopes its own findings about a process. The text does not name
its scope as its subject; it says "this adapter", "this workflow module" or "this BPMN process". The
platform's contract for adapter authors contradicts itself here: its example writes the adapter id
into the text, and its rules right below say never to. The platform's code decides:
`StartupFindings` folds two findings of one topic into one entry where their TEXT is the same, and
writes the scopes on a line of their own, so a text which names its scope is never folded. A
property key is written out in full all the same, with the ids it carries, because a developer
copies it from the message, as the platform does with its own keys; a finding which names such a key
folds only with one which names the same key.

A configuration which ends the start is refused through the report, not thrown: the adapter id gets
a factory without clients, and the platform ends the start with every reason it collected before it
deploys anything, so a developer who got the keys of two adapter ids wrong learns both at once. The
same holds for a protobuf runtime too old for the job stream, under the topic `PARTS AND VERSIONS`
with the dependency as its scope, where every adapter id gets a factory without clients so nothing
loads a class of the job stream. Only without a report is a refusal thrown at once. What a
deployment step refuses (`prepareBpmn`, `wireBpmn`, `deployResources`: a construct ZenBPM cannot
run, `by-adapter`, a process in two files, a message which starts and is awaited, two `job-timeout`s
of one job type, a file the engine refuses, an engine not ready within `startup-wait`) is thrown,
because the platform's `deployment-failure` policy decides whether it ends the start or stands in
the block of an application which boots; a refusal reported instead would let the deployment of that
workflow module go on. The message every use of an adapter id without clients fails with names the
adapter id, because there is no scope beside it.

What the adapter reports about doing its work is no finding and stays a line of the log: the engine
it reached, the tasks it wired, the files it deployed, the job types it subscribed, the wait for the
engine. What happens after the start is logged where it happens, with the adapter id as
`ZenBPM[<id>]:` in front. The platform starts the workflow processing of a Spring Boot application
after the block, so what the adapter finds there, about a declared process id, is written by the
report into the log on its own, while on Quarkus it stands in the block.

No message quotes a value which may hold a secret or the data of a workflow. The validation names
keys, numbers and durations, never an address or a client id; an address which carries a user is
refused, so an address another message names carries none. The variables of a job are never quoted,
not even through the parser's message where they cannot be read, which would quote the token it
stopped at.

The README's section "Boot behavior" lists every finding with the test which holds it.

### 61. On Quarkus the job stream runs on grpc-netty over Quarkus' Netty, not on grpc-netty-shaded

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The core builds the job stream's channel with `Grpc.newChannelBuilder`, which takes whichever
transport the classpath offers, and depends on `grpc-netty-shaded`, which brings a Netty of its
own. On Spring Boot that stays so: the shaded Netty cannot clash with the Netty of the application.

The Quarkus extension excludes `grpc-netty-shaded` and depends on `grpc-netty` and Quarkus' Netty
extension (`quarkus-netty`) instead. The shaded copy does not build into a native image of a Quarkus
application, and nothing Quarkus provides reaches it: Quarkus' native-image substitutions for Netty
name the classes of `io.netty`, not their shaded copies. The native build of
`quarkus/native-image-tests` proved it. With the shaded transport the image build first failed on
classes of the shaded Netty which load Jetty's NPN and Conscrypt, neither of which is on the
classpath, and which Quarkus answers for the unshaded Netty with substitutions; the next failure was
a buffer allocator of the shaded Netty in the image heap. Writing those substitutions again for the
shaded package names would copy a large part of Quarkus' Netty extension into this adapter and
follow every Netty release by hand. Quarkus documents the same limit for its own xDS gRPC
integration, which does not support native executables "due to the issues with shaded grpc-netty
library", and the Quarkiverse extensions for Google Cloud exclude the shaded transport for
`grpc-netty` the same way. Camunda 8's
Quarkus extension depends on `quarkus-netty` for the same reason.

A Quarkus application therefore runs the job stream on the Netty of its Quarkus platform, the one
its other extensions use. Netty is pinned to the version the Quarkus BOM manages in every module
under `quarkus/` (`netty.version.quarkus` in the root POM), because the root POM imports the Spring
Boot BOM first, which lifts Netty to its own, newer major version, while Quarkus' substitutions are
written against exactly the Quarkus version. Renovate leaves Netty alone; it moves with
`quarkus.version`.

What the native image needs on top of that is registered by `ZenBpmNativeImageProcessor`, each
registration with the failure which named it: the gRPC providers the channel finds through the
service loader, the run-time initialization of gRPC's two buffer-allocator holders, the records of
the REST client for Jackson, the classes generated from the proto, and the platform's version
descriptor. The README's section "Native image" says what an application needs and how the native
build is run.

### 62. The engine under test is replaced from the command line, and no stand-in names an engine of its own

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The build reads the engine its tests run against from `zenbpm.image` and `zenbpm.commit` of the
root POM, and both can be set on the command line to run every test against another build of the
engine: `-Dzenbpm.image=ghcr.io/pbinitiative/zenbpm@sha256:<digest> -Dzenbpm.commit=<commit>`. The
image stays pinned by its digest and the commit stays the full one, because `EngineUnderTest`
refuses a tag, which can move between two pulls of one build, and the tests hold the engine to the
commit it reports. The nightly's job `latest-engine` runs the build this way against the engine's
newest build of its `main`: `bin/resolve-latest-engine.sh` turns the moving tag
`ghcr.io/pbinitiative/zenbpm:dev` into its digest and the commit of its revision label, and starts
the image once to read the commit the engine reports.

For that to work, nothing which stands in for the engine names a commit of its own. A stand-in which
answers `GET /system/status` reports the commit of the build's pin, shortened as the engine shortens
it: `FakeEngine#pinnedCommitAsReported` in the core's tests, the adapter's own descriptor in the
stand-ins of `smoke-test` and `quarkus/deployment`. The adapter warns when the engine reports
another commit than the one it was tested with, so a commit written into a stand-in brings that
warning into every test which counts the findings of a start, as soon as the build runs against
another engine, and the same happens when the pin moves. A test which wants the warning makes up a
commit no engine has.

What compares the pin with the repository's own files is left out of such a run: the coverage
gate's `EnginePinTest` holds the README's table and the headers of the copied engine contract to the
pin, which on purpose is not the engine of that run, and `bin/check-engine-copies.sh` compares the
copies with the pinned commit's files. The nightly leaves out the whole gate, as coverage is the
business of the build against the pin.

A red `latest-engine` job does not turn the nightly red (`continue-on-error`), because nothing in
this repository changed, and the workflow writes its finding into the run's summary only: it opens
no issue and writes nowhere, in this repository or the engine's. A person reads it and takes the
finding to the engine's maintainers.

*How often the job `latest-engine` runs is decided by decision 68.*

### 63. The wiki's pages are written in `wiki/` and copied into the wiki after the merge

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The wiki of a GitHub repository is a repository of its own, without pull requests, reviews or
required checks: whoever may push to it changes the user documentation at once. So the pages are
written here, one file per page in the directory `wiki/`, named as the wiki names the page
(`Home.md`, `Configuration.md`, `Deviations.md`, `Engine-APIs.md`, `Native-images.md`,
`_Footer.md`), and they are reviewed and checked in the pull request like code. After the merge,
exactly the merged `wiki/` is copied into the wiki repository and pushed. Nothing is written on the
wiki directly: the next copy overwrites it, and the footer of every page says where to change it.

A page links another page in the wiki's own form, `[Configuration](Configuration)` or
`[Configuration](Configuration#every-key)`, and the repository with a full address of `main`,
because a page is read on the wiki, where a path of the repository resolves to nothing.
`DocumentationTest` in `test-coverage-report/coverage-gate` holds the pages and the README to what
can be checked without reading them: every test they name exists, every link leads to a page and a
heading, every row of `GAPS.md` has its entry on `Deviations`, every key the adapter reads stands on
`Configuration`, and every call of the REST client and every endpoint of the engine on
`Engine-APIs`. `EnginePinTest` holds the engine the page `Home` names to the pin. The README's
section "The wiki" says who copies the pages.

### 64. The blueprints run on ZenBPM through an overlay of this repository, built every night

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

The VanillaBP blueprints belong to the VanillaBP project, and this repository's maintainers are not
its maintainers, so the blueprints get no profile `zenbpm` of their own. The overlay in
`blueprints-overlay/` gives it to them from outside: `bin/build-blueprints-on-zenbpm.sh` clones the
newest `main` of `vanillabp-blueprints/blueprints`, applies the overlay and builds every twin of a
blueprint which runs on ZenBPM with `-Pzenbpm`, and the nightly's job `blueprints` runs the script.

The overlay is a generator, `ZenBpmOverlay.java`, and not a patch or a set of edited files: what a
blueprint needs for ZenBPM is what it has for Camunda 8, the other remote engine, with this adapter
in its place. So every profile `camunda8` gets a profile `zenbpm` beside it, every
`application-camunda8.yaml` an `application-zenbpm.yaml`, every other file named for Camunda 8 a
copy named for ZenBPM, and every directory `processes/camunda8` a directory `processes/zenbpm` with
the same models, which the engine reads as they are. A patch over about a hundred and forty POMs
would stop applying at every change of a line near it, also one which changes nothing for ZenBPM.
One convention the generator translates as well: the Camunda 8 adapter finds a user task by the
external reference of its form, this adapter by its task definition, so a user task which names only
the first gets it as its task definition. Where a model has to differ beyond that, the overlay holds
its ZenBPM variant in `variants/`, with the SHA-256 of the model it was written from in
`variants.txt`. A variant is a copy of a model of the blueprints, which are licensed under the
Apache License 2.0, so it keeps that licence, names its origin in its first comment and is named in
`NOTICE`, as decision 17 has it for code.

What the generator does not know ends the run, naming it and the fix, so a change of the blueprints
the overlay cannot follow turns the nightly red instead of quietly building less: a blueprint which
is not in `blueprints.txt`, a listed one which is gone, a profile `camunda8` or an
`application-camunda8.yaml` with more than the generator translates, another file named for Camunda
8 which names Camunda, a POM which chooses a BPMS without a profile `camunda8`, a profile of a BPMS
activated by anything but `activeByDefault`, and a model which changed since its variant was
written. The job may not fail without turning the run red: the blueprints are what an application
copies, and a blueprint which stops running on ZenBPM is a finding, whether the change came from
here or from upstream. `blueprints.txt` says which blueprints run, and the wiki page `Blueprints`
says why each of the others does not; `BlueprintsOverlayTest` holds the two together and applies the
generator to a small checkout of the blueprints' shape in every build.

The job needs no secret. The adapter is installed into the local Maven repository from the checkout
the nightly runs on, so the blueprints are built against this commit and not against a published
snapshot, and where the adapter's releases will be published does not matter to them. The blueprints
read VanillaBP from the snapshot repository of Maven Central with the settings of
`blueprints-overlay/settings.xml`, which name no registry of the Camunda adapters: naming `-Pzenbpm`
switches off the profile a blueprint activates by default, because Maven leaves a POM's
`activeByDefault` profiles off once another profile of the same POM is activated, so no Camunda
adapter is resolved. A profile activated by a property, a JDK, a file or an operating system stays
on next to `zenbpm`, so a POM which activates the profile of a BPMS that way ends the generator. The
engine is the pin of the root POM, which `bin/zenbpm-engine.sh` reads from there on every start, and
every twin gets an engine of its own: the twins of a blueprint deploy the same processes under the
same identifiers, and a twin must not find the workflows, timers and versions the one before it
left. The blueprints' models are written for Camunda 8, which gives a task without `retries` three
attempts, so the script starts the engine with `JOBS_DEFAULT_RETRIES=3`, as the wiki page
`Configuration` advises for such models.

*"Built every night" is superseded in part by decision 68: the job `blueprints` runs where the
blueprints' `main`, VanillaBP's snapshots or this repository changed since its last run, and every
Sunday.*

*The Camunda adapters publish their snapshots to the snapshot repository of Maven Central now, as
`io.vanillabp`, so `blueprints-overlay/settings.xml` names their registry, too. Nothing else
changes: `-Pzenbpm` still switches off the profile a blueprint activates by default, and the
generator still ends the run where a profile of a BPMS would stay on next to `zenbpm`.*

*Since decision 72 the adapter itself is built against a release of VanillaBP. A blueprint names the
version of VanillaBP it wants itself, a snapshot or a release, and `blueprints-overlay/settings.xml`
lets Maven read both.*

### 65. A release is published by the release workflow from a tag, to this repository's GitHub Packages

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

Where the releases go was open: Maven Central under `org.pbinitiative`, where the engine's Java
client is published, or this repository's GitHub Packages, where the snapshots of `main` go. Central
needs the organisation's namespace token and a signing key as secrets of this repository, and
neither exists. So a release goes to GitHub Packages, under the same server `github` and with the
workflow's own token, as the snapshots do: the root POM's `distributionManagement` names the
registry as its `repository` beside the `snapshotRepository`. Publishing to Central as well is left
to the maintainers; it adds a deploy with the signature and the Central plugin, and the secrets.

`.github/workflows/release.yaml` is the only way a release is published. A pushed tag
`v<major>.<minor>.<patch>` builds that version from the tag with `-Drevision`, with every test and
the coverage gate, and deploys it into a local directory only; the job `build` which does that may
only read. Before it builds, it refuses an engine pin which is no engine release (decision 66) and a
tag which carries no notes; after it, a POM which names a snapshot, because a release which depends
on a snapshot changes under the application which names it. Only then does the job `publish`, the
only one which may write, upload exactly the files `build` staged and tested, with Maven's
`deploy:deploy-file`, and create the GitHub release with the tag's message as its notes. It runs no
build, so no plugin of the build ever holds a token which writes. `WorkflowPermissionsTest` names
every job which may write and what.

Every other run of the workflow is a dry run: a dispatch and a pull request which changes the
release run every step of `build`, write each refusal into the run's summary instead of stopping,
and rehearse the upload into a local directory with the same command. So the release is tested
before a tag exists, and the summary says what a release of that commit would meet. The steps are
the commands of `bin/release.sh`, which `ReleaseScriptTest` runs against stand-ins of git, curl, the
GitHub CLI and Maven; `ReleaseWorkflowTest` holds the workflow to the README's section "Releasing".
No other workflow publishes a release: `publish-snapshots.yaml` deploys the root POM's `revision`
as it stands, and `ReleaseWorkflowTest` keeps that a snapshot.

*Superseded by decision 75 before anything was released: releases go to Maven Central. What this
entry says about the tag, the staged files, the dry run and the one job which may write still
holds.*

### 66. A release names an engine release, which the pin records in `zenbpm.version`, with the image still pinned by its digest

Decided by the implementation pipeline in place of the maintainers, as their policy for the
autonomous run asks.

An adapter release supports the engine it was tested against (decision 15), and that has to be an
engine release: a build of the engine's `main`, named by a digest of its `dev` image, is nothing an
operator can install by its version. So before the adapter's first release the pin moves to an
engine release, and the release refuses to start while it has not.

The plan wrote the released pin as `zenbpm.image` = `ghcr.io/pbinitiative/zenbpm:${zenbpm.version}`.
That cannot work here: `EngineUnderTest` refuses an image named by a tag, because a tag can move
between two pulls of one build (decision 62), and the tests hold the engine to the commit it reports.
So the image stays pinned by its digest, and the release is recorded in a third property of the root
POM, `zenbpm.version`, the engine's release tag (for example `v1.9.0`). It exists only once the pin is
a release; its absence is the state of a pin on `main`. `bin/release.sh engine` checks that the three
belong together before a release builds: the tag is `v<major>.<minor>.<patch>` and no pre-release,
the engine's repository has it and it points at `zenbpm.commit` (the commit an annotated tag points
at, not the tag object), and the registry names `zenbpm.image`'s digest for the tag's image
`ghcr.io/pbinitiative/zenbpm:<tag>`. Each refusal names the three properties and the fix, the steps
of the README's section "Supported engine version".

Once the pin is an engine release and `renovate.json` carries the custom manager for it, which the
plan holds ready (story S12.3.1), Renovate follows the engine's GitHub releases through
`zenbpm.version`; the property alone moves nothing. The pull request Renovate opens moves that
property only, and a person completes it with the commit, the digest and the two copies of the
engine's contract. Until then the check refuses a release of the half-moved
pin.

### 67. The examples are standalone applications in `examples/`, each on both platforms, built and tested on every pull request

The owners of this repository asked for example applications of their own, written for this
adapter and kept here, beside the blueprints of decision 64, which belong to the VanillaBP project
and are only adapted from outside. An example tells a realistic business story. Its model, code,
configuration and tests all belong to this repository. It runs against a standalone engine and is
driven through its own REST API. That API calls VanillaBP, and VanillaBP calls the adapter, as in
a real application.

Each example lives in `examples/<name>/` and comes twice, `springboot/` and `quarkus/`, because the
adapter promises both platforms and an example on one of them would show half of it. A twin is a
Maven project of its own and no module of the root POM. It inherits `spring-boot-starter-parent` or
imports `quarkus-bom` and names the adapter by its version, so a reader can copy the directory out
and build it. Being outside the reactor costs a second build. The job `examples` of `checks.yaml`
runs it on every pull request, after it installs the adapter of the same commit. So a change of the
adapter which breaks an example is red in the pull request which made it. The root build cannot
see that an example drifted from it. So `ExamplesTest` holds the twins to one another and to the
versions of the root POM, and `EnginePinTest` holds the engine they test against to the pin.

What is a rule of this repository's own code applies to an example where an application would
follow it too: Spotless, the diagram of every model (decision 29), the order of methods (decision
19) and package-private test classes (decision 21). Two rules do not: an example's code is not the
adapter's, so no coverage report reads it, and its tests use what the platform brings rather than
VanillaBP's `test-utils` and its `SuppressOutputExtension`, which an application copied out would
not have. Each twin's integration test starts the pinned engine itself from the image its POM names
and walks through the story its README tells, so the README's promises are tested, on both
platforms.

### 68. A job of the nightly runs where something it builds on changed, and every job runs on Sunday

The maintainers asked for it. Most nights none of the nightly's inputs changes, and the jobs
then build what they built the night before. `latest-engine` was red every night after a
deliberate change of the engine, until the pin would move, and a regression arriving meanwhile
would have shown up in a job nobody looks at any more. A run which only starts where something
changed points at that change.

The job `what-changed` reads, with `bin/what-the-nightly-builds-on.sh`, the commit of `main`, the
timestamp and build number of the newest snapshot of every VanillaBP artifact the root POM names,
the digest of `ghcr.io/pbinitiative/zenbpm:dev` and the newest commit of the blueprints' `main`. It
needs no Docker and no login. The modules and the blueprints read further VanillaBP artifacts, such
as `bpms-double-quarkus` or `vanillabp-bom`. They are no inputs of their own, because `spi-for-java`
and `adapter-platform-integration` each publish all their modules in one deploy from their `main`.
Each job gets a key, `nightly-<job>-<SHA-256>` of the inputs it builds on: every job builds on the
commit and on VanillaBP, `latest-engine` also on the engine's digest and `blueprints` also on the
blueprints' commit. Every key also holds the week, by `date -u +%Y-%U`, whose weeks begin on Sunday.
The pinned engine is no input of its own, as it moves only with a commit. The runner image and the
newest Mandrel the native build installs are left out: they change without anything of the adapter's
changing, and the run of Sunday covers them.

A job runs where its key is not in the workflow's cache, which `actions/cache/restore` asks with
`lookup-only`. Once its build passed, the job saves its key with `actions/cache/save`. A failed
build saves nothing, so the job runs again every night until it passes. GitHub reports a skipped job
as passed, so a red job skipped the next night would turn the run and the `Nightly` badge green
while the build is still broken. `latest-engine` saves its key also after a failed build, because it
never turns the run red, and so a new build of the engine is reported in the night after it
appeared, and after that once a week, on Sunday. A key which held into the next week would let the
run of Sunday, which runs every job, fail against inputs an earlier night passed with. It would save
nothing, the earlier key would stay, and Monday would skip the job and turn the run green. With the
week in the key, the run of Sunday finds no key saved before it. A run a person starts can still
fail against a key of its week, and the next nights then skip the job until something changes or
until Sunday. Only that person sees the run red. Deleting a key after a failed build would close
that gap too, but it needs the permission `actions: write`, which the nightly does not ask for. A
failure before the build, such as an image which could not be pulled, saves nothing in any job. Only
a run on `main` saves, because the schedule reads the cache of `main`. A pull request's run could
only save into the cache of its own branch. The cache is no repository, package or issue tracker,
and it needs no permission, so the workflow still writes nowhere in the sense of the README.

Every doubt runs the job. An input which cannot be read leaves the keys of its jobs empty. A
failed `what-changed` lets every job run, since each one's condition is
`!cancelled() && (needs.what-changed.result != 'success' || needs.what-changed.outputs.<job> == 'run')`.
A key GitHub evicted from the cache, after seven days without use, makes its job run once more.
Reading an input a little before the build uses it may record an older input than the one built
on; the job then runs once more the next night. A pull request, a dispatch and the run of Sunday
(`37 2 * * 0`) run every job. Sunday keeps what the nightly was also for, a test which fails now and
then showing up with nobody waiting for it, at least once a week.

The jobs still do not depend on one another: each waits for `what-changed` alone, and a red job
hides the answer of no other.

*Since decision 72 the root POM names a release of VanillaBP. `bin/what-the-nightly-builds-on.sh`
names a release by itself, because a release never changes. So VanillaBP changes a key only when the
root POM moves to another release, and that is a commit. VanillaBP's newest snapshot is a fifth
input. The job `latest-vanillabp` builds on it, and its key holds the week, the commit and that
snapshot. The key of `blueprints` holds it as well, because a blueprint names the VanillaBP it is
built with itself.*

### 69. A key of a partition the engine does not have is a key it does not know

The engine answers a key naming a partition its cluster does not have, such as partition 0 or a
partition of a larger cluster, as it answers any key it does not know: `404`, or an empty page where
the endpoint lists what belongs to the key. The completion, the failure and the lock extension of
such a job are `404` too. This holds once the cluster has formed its partitions; while it forms them
it cannot tell such a key from one of a partition about to form, and answers `502` (the engine's
`docs/reference/jobs.md`, "Keys of a partition the cluster does not have"). The deployment of each
adapter id waits for the engine's readiness before its first request (`ZenBpmEngineWait`), and
readiness answers `503` until the partitions are formed.

So the adapter reads such a key as unknown without a check of its own. The task probes answer
`UNKNOWN_TO_BPMS` on the `404` at once, and the walk over the adapters of a workflow's list costs
what it cost (`ZenBpmProbesIT#aTaskIdTheEngineCannotPlaceIsUnknown`). A completion or cancellation
of a task, and a history context the viewer follows, ask again until `workflow-visibility-timeout`
passed, as for every key the engine does not know, because a lagging node answers `404` for a job it
does not know yet. Both then say the engine does not know the key. A job of such a key is a gone
job to `ZenBpmErrors.isGoneJob`, as every `404` on a job is
(`ZenBpmErrorsIT#aJobOfAPartitionTheEngineDoesNotHaveIsGone`), and the REST client answers an
instance or job of such a key as empty (`ZenBpmRestClientContractIT#aKeyOfAnUnknownPartitionIsEmpty`).

Decision 30 stays: a `502` is unavailable and repeated. The engine still answers it for a partition
without a leader, and for any key while the cluster forms its partitions. Nothing reads the
partitions of `GET /system/status` any more, so the client no longer decodes them.

This supersedes decision 32, which read the partitions after every `502` for a job, because the
engine at the earlier pin answered `502` for a key of a partition it does not have.

*Since the engine's release `v1.11.0` both cases named here as `502`, a partition without a leader and
a cluster which forms its partitions, are answered with `503`. The adapter reads both statuses as
unavailable, so nothing else of this entry changes.*

### 70. The start of a workflow is reported by an execution listener on its start event

The engine runs an `end` execution listener on a start event directly under the process, in the
XML shape of Camunda 8: it creates a job when a token reaches the start event, and the token leaves
the start event only once the job is completed. That is what the start marker of decision 26 was
for, without an element in the model. So a claimed process which starts a workflow of its own gets
`<zenbpm:executionListener eventType="end" type="vanillabp__started__<scoped process id>"/>` in the
`executionListeners` of each start event of the process itself, written while wiring as decision 44
wrote the markers, and nothing else: no element, no flow and no shape
(`ZenBpmStartListenersTest`, `ZenBpmDeploymentIT#aFreshModelDeploysWithItsStartListener`). The
engine follows the `outgoing` references of an element and refuses a listener on one without any.
So a start event which names its flows only through their `sourceRef` gets an `outgoing` reference
for each, and one which no flow leaves is refused with a message of the adapter's own
(`ZenBpmStartListenersTest#aStartEventNoFlowLeavesIsRefused`).

The job type names the process, `vanillabp__started__<scoped process id>`, and the configuration
name of the start report for `job-timeout` and `retry-backoff` is `vanillabp__started`. Every place
which asks whether a model reports its start asks `ZenBpmStartReports`. The handler takes the start
event from the job's element, which for a listener is the start event itself. The adapter completes
the job without variables, and writes the name of the workflow with `PATCH` before, for the reasons
of decisions 7 and 46. They do not depend on what the engine does with a completion's variables. It
writes those of an `end` listener into the instance
(`ZenBpmBpmsInitiatedStartHandlerTest#theAggregateTheApplicationBuiltNamesTheWorkflow`). A start
event which carries the listener gets no second, so a model wired twice is written once. The engine
drops the whitespace around a listener's type, and so does every place of the adapter which compares
one. Only a process which starts a workflow of its own subscribes the type, so the listener in the
model of a process another process calls is refused when the process is wired.

No version of the adapter with start markers was ever released, so the adapter writes no start
marker and reads none. A version a snapshot of the adapter deployed with markers still hands out
their jobs under the start report's type. The handler serves such a job as a start, with the
marker's id as the start event and the kind of a none start event.

Decisions 25, 28, 45, 46, 47 and 48 name "the marker" as the mechanism of a start. Each of them reads
"the start report" from now on and holds unchanged otherwise: the engine stops at the listener's job
as it stopped at the marker's, so a start message is still answered `201` before anything behind
the start event runs, and the start row still records the instance key of a message-started
workflow (`ZenBpmMessageIT`). While its start is reported, the start event of a workflow reads active
in the history and in zenbpm-ui, and an incident of the report stands on the start event
(`ZenBpmTaskProcessingIT#aWorkflowStartedUnderTheNameOfAStrangerEndsInAnIncidentAtItsStartEvent`).

Keeping the markers behind a key was considered and rejected: two shapes of the model would double
every test of the start. A process a workflow service claims may bring no execution listener of its
own wherever the engine runs one, on a start event or on a task. Nothing of the application serves
it, so a workflow would wait at its job for good (`ZenBpmUnsupportedConstructs`). This departs from
the platform's `ADAPTER-AUTHORS.md`, which hands such a listener to `validateTaskWiring` and lets
`implemented-externally=true` exempt it: here a marking does not let it pass, and the message says
so. A listener on the process element itself passes, because the engine never runs it. A process
nobody claims keeps every listener the engine runs, because whoever starts it serves its listeners.
A listener's job is never taken for a task: neither the user-task poller nor a completion, a
cancellation or a probe takes one, and the job stream fails one which shares its type with a task
(`ZenBpmTaskOutcomesTest#theJobOfAListenerIsNoTask`,
`ZenBpmJobHandlerTest#theJobOfAListenerIsNeverHandedToATaskMethod`).

An engine built before the listeners were merged (commit `1508d552`) ignores the listener and would
lose every start without a word, so the pinned engine runs on every node of the cluster before the
application deploys (decision 15, README, "Supported engine version"); the adapter does not check
it.

### 71. On Spring Boot the adapter itself makes a section written as `{}` keep its keys

A YAML file may write a section of the `vanillabp` tree as `{}`, `vanillabp.adapters.zenbpm: {}` for
example, and set the keys of that section in another property source. Spring Boot reads the empty
map as a property with an empty value at the section's name. When it binds an object, it asks for a
value at the object's own name first and never looks at the keys below a value it found. So the
adapter's overlay lost every key below such a section: `rest-address` from the command line or an
environment variable was gone, the adapter id counted as unconfigured, and the start only warned
about a `rest-address` the application had written.

The platform has a rule against it. Where keys exist below a section, the section is bound with the
restriction `NO_DIRECT_PROPERTY`, so Spring Boot skips the empty value and reads the keys. The
platform applies the rule to the types of VanillaBP, which it knows by their package below
`io.vanillabp`, and it asks adapters to keep their section types there. This adapter's types live
below `org.pbinitiative.zenbpmadapter` (decision 16), so the platform's rule passes them by.

`ZenBpmEmptySections` therefore applies the same rule to the types of this adapter, and
`ZenBpmClientAutoConfiguration` registers it as a `ConfigurationPropertiesBindHandlerAdvisor`. It is
adapted from the platform's `EmptySections` and carries the Apache-2.0 header (decision 17). It
covers every type whose class name starts with `org.pbinitiative.zenbpmadapter.`, bound below the
name `vanillabp`, except enums. The rule relies on one promise: such a type is always a section. A
single value of the overlay is a JDK type or an enum, never a class of this adapter, because a
class which is converted from a single text would lose its value under the rule.

Moving the overlay's types into a package below `io.vanillabp` was rejected. That namespace belongs
to the VanillaBP project, and decision 16 keeps this adapter's packages its own.

Quarkus needs nothing. The YAML source of SmallRye Config turns `{}` into no property at all, and a
mapping finds the keys of a map by their names, whichever source is stronger. One difference
between the platforms remains, and it is Quarkus's own: an environment variable cannot say how an
id is spelt, and since `{}` is no property there, a variable reaches a workflow `order`, not
`Order`. On Spring Boot the section written as `{}` gives the id its spelling.

`AnEmptySectionKeepsItsZenBpmKeysTest` holds it on both platforms, for every section the overlay
reads keys from: an adapter id, its section at a workflow module, a workflow and a task, and the
sections of a workflow module, a workflow and a task themselves. The Spring Boot one also holds the
cause, so it fails once Spring Boot binds an empty section differently and the class is not needed
any more. It holds where the rule ends as well: a single value with a key below it keeps its value,
and a section with nothing below it, or outside the `vanillabp` tree, is bound as Spring Boot binds
it.

### 72. The adapter builds against a release of VanillaBP and the two platform BOMs of that release

VanillaBP released `spi-for-java` and `adapter-platform-integration` `2.0.0` on Maven Central on
2026-11-29. Until then the root POM named `2.0.0-SNAPSHOT`, because nothing else existed. That
snapshot no longer moves: VanillaBP's `main` publishes `2.0.1-SNAPSHOT` now, and nothing promises
that the snapshot repository keeps an old snapshot.

So `spi-for-java.version` and `adapter-platform.version` name the release, and the root POM names
no snapshot repository outside a profile. A build, a published POM of this adapter and an
application which uses the adapter read VanillaBP from Maven Central alone.

`springboot.version` and `quarkus.version` are the versions `adapter-platform-integration` imports
at that release, in its `spring-boot-integration/pom.xml` and `quarkus-integration/pom.xml`: 4.1.3
and 3.40.1.2 for `2.0.0`. `netty.version.quarkus` is the Netty which that Quarkus BOM manages. All
of them move in one commit with the platform version and never on their own, because the platform's
integrations are compiled against exactly these versions. The examples name the same versions, and
`ExamplesTest` holds them to the root POM.

A new release of VanillaBP is taken by hand. Renovate leaves `io.vanillabp` alone (`renovate.json`),
because it would move the platform version without the two BOMs.

The adapter's own version stays a snapshot until its first release (decisions 65 and 66).
`bin/release.sh dependencies` still refuses a published POM which names a snapshot, and
`ReleaseWorkflowTest#theReadmeNamesTodaysRefusalsWhileTheyHold` holds the README's section
"Releasing" to the root POM.

A release in the root POM hides what VanillaBP changes next. While the root POM named a snapshot,
the nightly built against every new snapshot, and a change of VanillaBP which broke the adapter
turned it red the next night. So the nightly gets the job `latest-vanillabp`, built like
`latest-engine` (decision 62). It runs the build of `pinned-engine` with the profile
`vanillabp-snapshots`, which adds the snapshot repository of Maven Central, and with the two
properties set to VanillaBP's newest snapshot. The flatten plugin takes the profile out of the
published POMs, so none of them names the snapshot repository, and
`PublishedPomsTest#noPomHandsAnApplicationARepositoryOrAProfile` holds that. The two BOMs stay the
ones of the root POM: where VanillaBP moves a BOM and the build breaks, that is the finding. The
coverage gate is left out, because its tests hold the files of this repository to one another.

`bin/what-the-nightly-builds-on.sh` reads which snapshot is the newest. It is the newest snapshot of
`adapter-platform-integration`, whose root POM stands for all its artifacts, because they come from
one deploy. The `spi-for-java` is the one the POM of that snapshot names, a release or a snapshot.
So the job builds a pair which VanillaBP built itself. The newest snapshot of `spi-for-java` taken
on its own was rejected: the platform's `main` named `spi-for-java` `2.0.0` while `spi-for-java`
already published `2.0.1-SNAPSHOT`, and a build of that pair could fail for something no release of
VanillaBP holds and the adapter cannot fix. The script takes the highest snapshot version the
repository lists, because the `<latest>` of the repository's metadata named an older one. A higher
line which VanillaBP left stays the highest while the repository lists it; the job's summary names
the version it built against.

Right after the root POM moved to a release, VanillaBP's `main` may not have published its next
snapshot yet. The newest snapshot is then the one the release was made from. The script names that
case `none-newer`, and the job ends without a build, because a build against an older VanillaBP is
no check of what comes next.

The job may fail without turning the nightly red, because nothing in this repository changed. It
records a failed build too, so a new snapshot is reported once and then on Sundays. Where
`what-changed` handed on no snapshot, because it failed or the snapshot repository did not answer,
the job fails and says so: there is nothing to build against. The snapshot is the input of a job
which may fail, so reading it must not cost the job `what-changed` its ten minutes: the script
spends at most 90 seconds on it and then leaves it unread.

The newest snapshot is an input of the job `blueprints` as well. A blueprint names the VanillaBP it
is built with itself, and the overlay leaves that alone. While the blueprints follow VanillaBP's
`main`, that is the newest snapshot, so a new upload runs the blueprints again as it did while the
root POM named a snapshot. Where the blueprints name a release, a new snapshot runs them once more
than needed. `NightlyChangeDetectionTest` and `NightlyWorkflowTest` hold the input, the keys and the
job.

### 73. A start of an archived process is permanent

Since its release `v1.11.0` the engine lets an operator archive a process. Every version of it starts
no workflow any more, and archiving cannot be undone. The engine answers a start of such a process
(`POST /v1/process-instances`) with `409`, and it gives a start no `409` for another reason.

So the `409` of a start is permanent, like its `404` (decision 30), and for the same reason: only a
deployment changes the answer, here the one of a changed model, and repeating the start until the
outbox gives up would only delay the message an operator needs. The start's handler rethrows the
answer with a message which says that the process was archived and what starts workflows of it again.
The engine's answer stays the cause, so the classification still reads the status, the method and the
path, and no text of the engine. An entry which was blocked is started again by an operator, as one
blocked by a `404` is.

Every other `409` keeps its meaning of decision 30: it says that a job is gone or a lock is lost, and
one of another call may be repeated. A BPMN file whose process is archived is refused with `409` too.
That ends the deployment of the workflow module, as every file the engine refuses does, so nothing
repeats it, and `ZenBpmErrors#refusedAsArchived` only chooses the message.

### 74. A look at the user tasks waits for a handler slot

A look of the user-task poller ended where no handler slot was free, and the next one started a whole
`user-task-poll-interval` later (decision 12). A look hands jobs over much faster than a notification
runs. So one look told the application of about as many user tasks as there are slots, and then
nothing happened for an interval: with the defaults, four slots and five seconds, less than one user
task a second, on a machine with nothing else to do. The blueprint `module-under-load` showed it. With
four slots its run took 49 to 62 seconds or was not done after 70, with 24 slots it took 22.

So the look waits for the next free slot and goes on. The same run takes 19 to 30 seconds with four
slots since then. A look runs on a thread of its own, so its wait holds up neither the job stream nor
the timing threads (`ZenBpmExecutor#tryExecute(Runnable, Duration)`). Listing again as soon as a slot
became free was rejected: each such look reads every page before it again, and the waits of a
notification which failed are counted in looks, so more looks would shorten them.

- **How long.** All waits of one look together last one interval at most. Then the look ends, what it
  did not hand over stays out of the set, and the next look starts at once, because an interval
  passed already. Only the waits count, not the time the engine takes to list. So where every slot
  stays taken, the engine is asked as often as before, and a look at a long listing still waits.
- **What comes first.** A look which did not reach its end is followed by one which begins with the
  list behind the one it ended in. Otherwise the cancellations of a type, which are listed after its
  creations, would wait for as long as there are more creations than the slots can take.
- **A user task which is gone.** What a look listed grows old while it waits. A creation told for a
  user task which is gone would set a person to work on it, and nothing would correct it where the
  user task was completed at the engine, because a completed one is in no list. So a job handed over
  after a wait is read again (`GET /v1/jobs/{key}`) before its creation is told. Without a wait the
  listing is as good as a second read, and none is made. What remains is the time between that read
  and the method, and an engine node which lags behind, as in decision 12.
- **The stop.** The look ends with the last module, also while it waits, and a notification which
  gets its slot after the stop of its module does not find the module any more.

Two limits remain. The jobs of the stream and the look ask for the same slots, and the dispatcher asks
on the thread which gives a slot back, so it usually comes first. Where jobs always wait at the
dispatcher, the look gets a few of a hundred slots (3 to 9 when measured), so user tasks are told
slowly. An INFO says so once until a look reaches its end. Before, such a look got a slot only where
one happened to be free. And the engine pages by position. A look which waits between two pages may
pass over user tasks, because the ones before them left the state meanwhile; the next look tells
them.

### 75. A release goes to Maven Central, and only there

Decision 65 sent releases to this repository's GitHub Packages, because the organisation's namespace
on Maven Central and a signing key seemed to be missing. They are not: the engine's Java client is
released there under the same groupId `org.pbinitiative.zenbpm`. GitHub Packages asks every user for a
token, even to read a public package, and a build which looks there first asks it for every other
dependency too. VanillaBP comes from Maven Central as well. So an application needs nothing but the
dependency. GitHub Packages keeps the snapshots of `main` and gets no release, because two places
would have to be kept the same.

What decision 65 says about the way there stays: a tag starts it, `build` tests and stages the files
and may only read, and `publish` uploads exactly those files. What is new:

- `bin/release.sh` makes the bundle, and the Central plugin of Maven does not. The plugin would
  sign and upload inside a build, with the key within reach of every plugin and test of that build.
  So `publish` signs the staged files with gpg, packs them with their checksums and uploads them with
  curl. It runs no Maven. The dry run does the same with a throw-away key and checks every signature,
  because the upload itself cannot be rehearsed.
- The upload is one deployment, which Maven Central validates and then publishes as a whole, so a
  job which failed can be run again. It asks the portal first. Where Maven Central holds the version
  already, it uploads nothing and goes on with the GitHub release. The public files on
  `repo1.maven.org` are no source for this: a "not found" stays in the cache there for many minutes
  after the publication.
- A person approves the upload. Maven Central never changes or deletes what it published. So
  `publish` waits for a reviewer of the environment `release`, and only the repository's
  administrators may push a tag `v*`. The signing key and the token are secrets of the organisation,
  as the maintainers decided: the approval guards this workflow, and whoever may push a branch is
  trusted with the key. GitHub creates an environment which is missing without any rule, and lets
  administrators pass the rules of a new one. So `bin/release.sh approval` reads the rules before
  anything is built, and a release without a real approval does not start.
- The documents name the release before it exists. `released.version` in the root POM is the
  version the README and the wiki's page `Home` tell an application to take, and
  `bin/release.sh source` refuses to release another one. So the commit a tag names describes the
  release it is, and nobody has to remember the documents afterwards. Between the merge and the
  release the README on `main` names a version which is not there yet. The same command refuses a
  commit which is not on `main`.

Every build attaches a javadoc jar now, which Maven Central asks for, so the snapshots carry one too.
It asks every POM for a name, a description, an address, a licence, a developer and the source
repository as well (https://central.sonatype.org/publish/requirements/), which `PublishedPomsTest`
checks in every build.
The root POM names no repository for releases, so a `mvn deploy` of a release version fails.

### 76. The copies of the engine's interface files, and the code generated from them, are MIT

`core/src/main/zenbpm/api.yaml` and `core/src/main/proto/zenbpm.proto` are copied from the engine,
whose default licence is the AGPL-3.0-or-later or an enterprise licence. The core jar ships the
classes generated from the proto. An application which links them must not have to ask whether the
AGPL reaches it. The Process Builders Initiative owns the engine and may license its files as it
likes. It already distributes the same two files, and the code generated from them, under the MIT
License in `pbinitiative/zenbpm-java-client`, on Maven Central. The same holds here: the two copies
and the generated code are MIT, confirmed by the maintainers on 2026-12-11. `NOTICE` says so, and it
travels in every published jar. The engine itself is not affected: the adapter talks to it over the
network and ships no other part of it.
