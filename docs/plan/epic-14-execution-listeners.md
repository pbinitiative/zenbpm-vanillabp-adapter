# E14 - Execution listeners: the start report, and the listeners a model brings

**Goal.** Two things, both on the engine which runs execution listeners through its element
lifecycle:

1. **The start of a workflow is reported by a listener.** The adapter writes a
   `zenbpm:executionListener eventType="end"` on each start event of a claimed process. The service
   task `vanillabp__started__<start event id>` that it inserted and drew is no longer generated.
2. **The listeners a model brings are checked as the engine checks them.** The engine now runs
   listeners on tasks and on message throw events, several per element. The adapter refuses what
   the engine refuses, with a message of its own, in every process of a file. In a process a
   workflow service claims it also refuses every listener of the model which the engine runs,
   because nothing of the application serves it. A process nobody claims keeps every listener the
   engine runs. A listener's job is never taken for a task.

**Status: merged.** Pull request pbinitiative/zenbpm-vanillabp-adapter#99 was squash-merged on
2026-11-29 as `c2d2a2c`. It pins the engine's `main` at `fe0858f7` (2026-11-25), which holds the
merged listener redesign pbinitiative/zenbpm#913 (`1508d552`, 2026-11-21). Its `build` check was
green on its last head `e89399c` (run 46295767903), with 100.00 % instruction coverage on both
platforms in the local build of `9a39dd8`. The plan pages, this file among them, came in a pull
request of their own, which kept #99 within the number of files a CodeRabbit review takes.
Decisions 69 and 70 went in as proposals; the maintainers may still decide otherwise, see
"Decisions", below.

This file was rewritten on 2026-11-12 for the engine's redesign, corrected on 2026-11-18 for the
review of the engine's pull request, and rewritten again on 2026-11-29 to match the branch: the
user decided that a claimed process refuses every listener of its model (goal 2), which replaces the
hand-over to the core this file planned before.

## What the engine does at the pin

The contract is the engine's `docs/reference/bpmn/execution-listeners.md` at `fe0858f7`. The
engine story is
[`../engine-enablement/E13.6-execution-listeners.md`](../engine-enablement/E13.6-execution-listeners.md).
What this epic relies on:

| Topic | The engine at the pin |
|---|---|
| Where listeners run | `start` and `end` on a service, send or user task, a business rule task with a task definition, and an intermediate event which throws a message; `end` on a start event directly under the process. Also inside an embedded sub-process and a called process. Not on a multi-instance activity. |
| Order in one element | input mappings, the `start` listeners, the element's own job, output mappings, the `end` listeners, then the token leaves. Boundary events watch the element's own job only. |
| Several listeners | Listeners of one event type run one after the other, in the order of the model. Two listeners of an element with the same `eventType` and `type` are refused. |
| Variables | A `start` listener's completion variables are local to the element. An `end` listener's completion variables are written to the instance as they are, without an output mapping and in place of a variable of the same name. |
| A listener's job | `listenerEventType` (REST) and `listener_event_type` (job stream) are `start` or `end`, absent for an element's own job. `elementId` and `elementType` are those of the listener's element, so a listener on a user task carries `USER_TASK`. |
| Failures | A failure with an error code is answered `400`. Retries are spent as for every job; the incident stands on the listener's element. |
| The process element | An execution listener on `<process>`, anywhere in it outside the flow nodes, is deployed and never run. A task listener there is refused. |
| Everything else | A task listener anywhere, an execution listener on any other element, one outside the `executionListeners` of its own element's `extensionElements` at any depth, one on an element outside the flow of the process, without an `id`, with an `id` another flow node shares or without an `outgoing` reference, one with a blank `type`, or with a `type`, `retries` or `retryBackoff` which is an expression or a literal the engine cannot parse: all are refused with `400`. |
| The manual task | Since `516a7d6c` (2026-11-05, in the pin) the engine runs a manual task as a task which completes at once. It takes no listener. |
| An older engine | An engine built before `1508d552` ignores listeners. The pinned engine has to run on every node before the application deploys. |

**Done when.** All of the following hold, on both platforms, against the pin:

- [x] The adapter generates no start-marker service task and no start-marker shape for a model of
      the application.
- [x] Every start the adapter reports is reported once, with the same aggregate and the same
      idempotency: a start by the application, a timer start, a start message, a start past
      VanillaBP, and a called process starting a workflow of its own (the existing ITs, green at
      the pin).
- [x] A model the engine deploys is deployed by the adapter, and a model the engine refuses is
      refused by the adapter with a message naming the file, the process and the element.
      `ZenBpmListenerModelsIT` holds both directions against the pinned engine for listeners.
- [x] A modelled listener of a claimed process which the engine would run ends the boot, on both
      platforms. `implemented-externally=true` does not lift it.
- [x] No job of a listener is handed to a `@WorkflowTask` method, reported as a user task, or
      completed or cancelled as a task.
- [x] GAPS 8 is narrowed to the end of a workflow. GAPS 9 stays open as it is.
- [x] The pull request's `build` check is green: run 46295767903 on `e89399c`, all four jobs
      (`build`, `build on Java 21`, `examples`, `workflow-lint`) passed.

**What does not change:**

- **The cost of a start:** one job, one transaction and one load of the aggregate (decision 26).
- **The end markers** (decision 52). The engine runs no listener on an end event yet.
- **Cancellations** (GAPS 9). An instance cancelled at the engine is reported by nothing, except
  through the user-task poller where the workflow has a user task the application is told of
  (decision 12).
- **The job type of the start report:** `vanillabp__started__<scoped process id>`, with
  `vanillabp__started` as its name for `job-timeout` and `retry-backoff`.
- **The write-back of the workflow's name:** `PATCH`, then `complete` without variables (decisions 7
  and 46). The engine writes what an `end` listener's job is completed with to the instance, so a
  test holds that the completion carries none.
- **How a user task is found:** by its own job (decision 12).

**Baseline.** Analysed on 2026-11-29 against:

- the adapter's branch `feature/e14-start-listeners` at `9a39dd8`, on `main` at `3a209c3`;
- the engine's `main` at `fe0858f7`, and the image
  `ghcr.io/pbinitiative/zenbpm@sha256:ac0796152a4ac803b74768084e20f0b93391ec8d3f1361726dad2fe2f354c0bb`
  built from it;
- `adapter-platform-integration`: `ADAPTER-AUTHORS.md`, "validateTaskWiring", and its decision 119;
- `camunda8-adapter` decision 27, the adapter which serves modelled listeners.

---

## Decisions

AGENTS.md rules that a decision is changed only after asking the maintainers. The pull request
marks both entries below as proposals.

1. **Decision 69** (a key of a partition the engine does not have is unknown) was accepted on
   2026-11-08. It supersedes decision 32.
2. **Decision 70** (the start is reported by an execution listener) is on the branch only, so it
   was reworded freely. It now also says:
   - the adapter completes its start report without variables, for the reasons of decisions 7 and
     46, which do not depend on what the engine does with a completion's variables;
   - a start event which names its flows only through their `sourceRef` gets an `outgoing`
     reference for each, and one which no flow leaves is refused;
   - every place which compares a listener's type drops the whitespace around it, as the engine
     does;
   - the listener in the model of a process which starts no workflow of its own, a called one for
     example, is refused at wiring, because nothing subscribes its type there;
   - a claimed process may bring no execution listener the engine runs. This departs from the
     platform's `ADAPTER-AUTHORS.md`, which hands such a listener to `validateTaskWiring` and lets
     `implemented-externally=true` exempt it. Here a marking does not let it pass. A listener on the
     process element passes, because the engine never runs it;
   - a listener's job is never taken for a task;
   - an engine built before `1508d552` ignores the listener and loses every start without a word.
3. **No new decision and no new `GAPS.md` row.** The plan before proposed a decision "a modelled
   listener belongs to the engine and to its worker" and a GAPS row "no method serves a listener of
   the model". The user's rule of 2026-11-29 makes both unnecessary: decision 70 carries the rule,
   and GAPS 14 lists "in a claimed process, every execution listener of the model the engine runs,
   which nothing of the application serves".

`origin/main` holds decisions up to 68 and 71. The branch adds 69 and 70 before 71. The next free
number is 72. Re-check against open pull requests before the pull request.

---

## F14.1 The engine which runs listeners through its element lifecycle

### S14.1.1 Re-pin

- [x] **Done** in `ae32765` (2026-11-29), after the engine change was merged.

**What was built.** `README.md`, "Supported engine version", followed in full: `zenbpm.commit`
`fe0858f7298b75854655577b0061e2ac4d06188b` and `zenbpm.image` with the digest above, both read by
`bin/resolve-latest-engine.sh` from `ghcr.io/pbinitiative/zenbpm:dev`; the engine reports that
commit. The copies `api.yaml` and `zenbpm.proto` come from that commit, and
`bin/check-engine-copies.sh` passes against GitHub. The README table, `wiki/Home.md`, the ten
example POMs and `examples/README.md` name the new pin. No `localhost:5000` image is named any more.

**What the re-pin showed** (fit check):

- `listenerEventType` gains `start`; a listener's job carries its element's type.
- The default order of the listings is documented, and `GET /v1/jobs?sortBy=createdAt` now sorts as
  asked; before, the engine sorted by key, newest first. The adapter always sends `sortBy` and
  `sortOrder`, so nothing else changes.
- The engine runs manual tasks (`516a7d6c`). The adapter refused them; S14.2.1 lets them pass.
- No engine release contains the pin: `v1.10.0` came before the merge.

**Acceptance criteria**

- [x] The pin names the engine commit; the copies match it; the full build is green against it
      (local, 2026-11-29: core 1292 unit and 108 integration tests, Spring Boot green).
- [x] The pull request's run id: 46295767903, green.

### S14.1.2 A listener's job is never taken for a task

- [x] **Done** in `9a39dd8`.

**What was built.**

1. `ZenBpmWire.Job` reads the optional `listenerEventType`. `JobRef` carries it, answers
   `isOfAListener()`, and `isAUserTask()` is `false` for a listener's job.
2. The user-task poller passes over a listener's job.
3. A completion or cancellation of a task id which names a listener's job is refused before the
   commit with a message naming the listener, and phase two sends nothing for such a key.
4. The probes answer a listener's job as unknown.
5. The job stream fails a listener's job which is not the start report without retries, so it ends
   as an incident on its element, with a message naming the element, the type and the fix.

**Deviation.** The plan asked for a Spring IT and a Quarkus test with a user task whose `start`
listener is marked `implemented-externally`. Under decision 70 such a model is refused in a claimed
process, so it cannot be deployed through the adapter. The guard is held by unit tests instead:
`ZenBpmRestClientTest#theJobOfAListenerIsNoUserTask`,
`ZenBpmUserTaskPollerTest#theJobOfAListenerOnAUserTaskIsNotHandedOver`,
`ZenBpmTaskOutcomesTest#theJobOfAListenerIsNoTask`, `#theStartReportIsNoTask` and
`#phaseTwoOfAListenersJobSendsNothing`, `ZenBpmTaskProbesTest#theJobOfAListenerIsUnknown`, and
`ZenBpmJobHandlerTest#theJobOfAListenerIsNeverHandedToATaskMethod`.

**Acceptance criteria**

- [x] No listener's job reaches a method, the poller's notifications, or a task's completion.
- [x] Mutants are caught, each by its unit test: `isAUserTask` ignoring the listener, the stream
      handing a listener's job to a task, the outcomes taking one.

---

## F14.2 The listeners a model brings

### S14.2.1 Refuse what the engine refuses

- [x] **Done** in `d7096c8` and `9a39dd8`.

**What was built.** `ZenBpmUnsupportedConstructs` refuses, in every process of a file, what the
engine refuses, in the engine's order (`CheckListeners` and `ValidateListenerPositions` of
`pkg/bpmn/model/bpmn20/execution_listener_validation.go`):

- over the whole file: a task listener anywhere, also on the process element; an execution listener
  which does not belong to a flow node, sits anywhere but in the `executionListeners` of its own
  element's `extensionElements`, or belongs to an element outside the flow of the process;
- per element which carries listeners: no `id`, an `id` another flow node has too, an element which
  runs none (a multi-instance activity, a business rule task which calls a decision or names no
  task type, a throw event without a message, every other element), an event type the element does
  not run, two listeners with the same event type and type, no `outgoing` reference;
- per listener: a blank `type`, and a `type`, `retries` or `retryBackoff` which is an expression or
  a literal the engine cannot parse (retries from 0 to 2147483647; ISO 8601 durations separated by
  commas, without years or months).

An empty `taskListeners` element passes, and so does an execution listener on the process element.
A manual task passes.

**Tests**

- `ZenBpmUnsupportedConstructsTest`: one case per rule, and what passes.
- `ZenBpmListenerModelsIT` (core, not Spring): 37 models deployed to the pinned engine and checked
  as a process nobody claims. Each case names the verdict it expects, and both the engine and the
  adapter must give it. A later pin which changes a rule fails this test.

**Acceptance criteria**

- [x] The adapter and the pinned engine accept and refuse the same listener models. The IT holds it.
- [x] Mutants are caught by the IT: the manual task refused again, the scan of positions switched off.

### S14.2.2 A claimed process brings no listener the engine runs

- [x] **Done** in `d7096c8` and `9a39dd8`, by the user's rule of 2026-11-29. This replaces the hand-over
  to the core which the plan before described (see "Later, not in this epic").

**What was built.**

1. In a claimed process, every execution listener of the model which the engine runs is refused,
   on a start event or on a task. The section of the message says that VanillaBP serves no listener
   of the model, unlike `allow-listeners` of the Camunda 8 adapter, that the workflow would wait at
   it for good, and that marking it `implemented-externally` does not let it pass.
2. Only the adapter's own listener passes: `eventType="end"` with the type
   `vanillabp__started__<scoped process id>` on a start event of the process itself, compared without
   surrounding whitespace. So a model wired before is taken again.
3. Where the process starts no workflow of its own, as a called process, its own listener in the
   model is refused when the process is wired, because nothing subscribes its type there
   (`ZenBpmDeploymentWiringTest#aStartListenerNobodySubscribesIsRefused`).
4. A process nobody claims keeps every listener the engine runs: whoever starts it serves them.

**Tests**

- Unit, `ZenBpmUnsupportedConstructsTest`: a modelled listener on a start event and on a task of a
  claimed process, one beside the adapter's own, another process's `vanillabp__started__` type, the
  adapter's type on a task; the same listeners pass unclaimed.
- Spring, `ZenBpmModelledListenerBootTest`, and Quarkus, `ZenBpmModelledListenerTest`: a claimed
  process with a modelled start listener ends the start with the full message.

**Acceptance criteria**

- [x] A modelled listener of a claimed process ends the boot with a message which names the file,
      the process, the element and the fix, on both platforms.
- [x] Mutant: the own listener in a process which starts no workflow is caught.

---

## F14.3 The start is reported by a listener

### S14.3.1 Write the start listener

- [x] **Done** in `0c365e7`, `ce615e5` and `9a39dd8`.

**What stands.** For a claimed process which starts a workflow of its own (`reportsItsStart`),
`ZenBpmStartListeners` writes into each start event of the process itself (none, message and timer;
not a sub-process's):

```xml
<zenbpm:executionListeners>
  <zenbpm:executionListener eventType="end" type="vanillabp__started__<scoped process id>"/>
</zenbpm:executionListeners>
```

It writes no `retries`, no shape, no flow and no id. A message start event which maps its outputs
still passes the aggregate id on (decision 48). The handler (`ZenBpmBpmsInitiatedStartHandler`)
takes the start event from the job's element, calls the core, writes the workflow's name with
`PATCH` and completes the job without variables. The adapter writes and reads no start marker: no
version with one was released. A job of a start marker which a snapshot of the adapter deployed is
still served as a start, with the marker's id as the start event and the kind of a none start event.

**What changed against the earlier plan**

1. **Beside the model's own listeners.** Not needed: a claimed start event carries no modelled
   listener (S14.2.2), so the adapter's listener is the only one.
2. **A start event without an `outgoing` reference.** The writer gives a start event which names
   its flows only through their `sourceRef` an `outgoing` reference for each, as the start markers
   did, because the engine follows those references. A start event which no flow leaves is refused
   by the writer with a message of its own (`ZenBpmStartListenersTest#aStartEventNoFlowLeavesIsRefused`),
   not by `ZenBpmUnsupportedConstructs`, because only the writer knows whether the process reports
   its start.
3. **The completion carries no variable.** `ZenBpmBpmsInitiatedStartHandlerTest#theAggregateTheApplicationBuiltNamesTheWorkflow`
   holds that its body is `{}`.
4. **The engine stops at the listener's job.** The ITs which rely on the stop are green at the pin:
   `ZenBpmMessageIT`, `ZenBpmLifecycleIT`, `ZenBpmTaskProcessingIT`, `ZenBpmMarkerTasksIT`, and on
   Quarkus `ZenBpmWorkflowLifecycleTest`.

**Acceptance criteria**

- [x] A model deployed by the adapter carries no start-marker element or shape, keeps its sequence
      flows and diagram, and carries the adapter's listener on each start event of the process
      itself.
- [x] Every start kind is reported once, with the same aggregate, on both platforms.
- [x] Decision 47's `201` and decision 25's start row hold, each by its IT.
- [x] Mutant: the writer comparing the untrimmed type is caught.
- [x] Coverage is 100 % on both platforms.

### S14.3.2 One notion of "this start event reports its start"

- [x] **Done.** `ZenBpmStartReports` finds the adapter's listener by its type among several on a
  start event, and uses the same match as the writer (`ZenBpmStartListeners#isAStartReport`), so a
  padded type counts (`ZenBpmStartListenersTest#aPaddedTypeIsTheSameType`). The older-versions
  notice and the held models of a declared process ask it.

**Acceptance criteria**

- [x] One match decides everywhere whether a start event reports its start.

---

## F14.4 Documents and gaps

### S14.4.1 Decisions, GAPS, README, wiki and examples

- [x] **Done** on 2026-11-29: the README and the wiki in `b9be198` on #99, the plan pages in the
  pull request stacked on it.

**What was written**

- `DECISIONS.md`: decision 70 as described above; decision 26 and decision 44 marked superseded by
  70; decision 32 superseded by 69.
- `GAPS.md`, `wiki/Deviations.md` and `docs/architecture/03-deviations-and-gaps.md`: GAPS 1 names
  the start report; GAPS 8 says where the engine runs listeners and that none runs on the end of a
  process; GAPS 14 lists the listener rules, the claimed-process rule and the manual task. Rows
  which cite their evidence at the old pin say "at commit `bdd795a3`".
- `README.md`: "Deployment" says how listeners are checked, the claimed-process rule, that
  `implemented-externally` does not lift it, and that a listener's job is never a task. "The start
  report" says which `outgoing` references the adapter adds, which start events end the start, and
  that the report is completed without variables. "Supported engine version" names the upgrade
  order and the engine commit `1508d552`. Every sentence names its test.
- `wiki/Configuration.md`: the `outgoing` references among what the adapter writes, and that an
  execution listener of the model cannot be marked `implemented-externally`.
  `wiki/Engine-APIs.md`: `listenerEventType` and `listener_event_type`, and what the adapter does
  with a listener's job.
- The plan: `plan/epic-13-engine-enablement.md`, E13.6, says this epic delivers the start half of
  part (b); `plan/00-roadmap.md` has E14 in the epic table and the order;
  `engine-enablement/E13.6-execution-listeners.md` is marked merged and ticks its last criteria;
  `docs/analysis/02-spi-requirements-mapping.md`, the start row; `docs/open-questions.md`,
  questions 5 and 11. This file and the E13.6 page are committed with them.
- `UPGRADE.md` gets no entry: there has been no release.

**Acceptance criteria**

- [x] `DocumentationTest` and the full build are green.
- [x] Every README and wiki sentence changed here names its test.
- [x] Every example builds on both platforms against the pin (`mvn -f examples/pom.xml verify`,
      local, 2026-11-29).

---

## Order and pull requests

The branch goes to `main` as one pull request: the re-pin makes the engine run listeners on tasks,
and the adapter must neither refuse them with an outdated reason nor mistake their jobs, so
F14.1 to F14.3 cannot be split, and the README and wiki of S14.4.1 go with them. The plan pages
follow in a second pull request stacked on the first, because a CodeRabbit review takes at most
100 files. #99 needs the `build` check, and `bin/check-deploy-safety.sh` because it touches
deploying. Evidence (run ids, and what each run showed in words) goes into each story's acceptance
block, as in E9.

Commits on the branch, oldest first:

| Commit | What |
|---|---|
| `a008520` | Re-pin to a local engine snapshot; decision 69 |
| `f8a8fdb` | S14.1.1 of the first plan: admission by the engine's feature list (reverted by `5498488`) |
| `6fe128f` | Refuse listeners the engine refused at the snapshot, and a modelled start listener |
| `22aba71` | A version tag of a version with start markers (removed by `ce615e5`) |
| `0c365e7` | The start is reported by an execution listener; decision 70 |
| `ce615e5` | Start markers dropped entirely |
| `5498488` | The feature admission reverted |
| `af68b86` | Re-pin to the local snapshot `1851f949` |
| `ae32765` | Re-pin to the engine's `main` at `fe0858f7` (S14.1.1) |
| `d7096c8` | The listener rules of the merged engine, and the claimed-process rule |
| `9a39dd8` | Review fixes: the engine's full listener rules, `ZenBpmListenerModelsIT`, a listener's job is no task, the manual task, the `outgoing` references, decision 70 reworded |
| `b9be198` | S14.4.1: README and wiki |

The plan pages, this file and the E13.6 page among them, are one commit on
`feature/e14-plan-pages`, stacked on `b9be198`.

Two independent reviews of `d7096c8` (Claude Opus 5.5 and Copilot GPT 6.2 Sol, 2026-11-29, in
`docs/reviews/`, not committed) were checked finding by finding. Every finding was fixed in
`9a39dd8` except one: a listener on the process element of a claimed process passes, because the
engine never runs it, and the decision now says so.

## Risks

| Risk | Where it shows | What holds it |
|---|---|---|
| An engine built before `1508d552`, or a cluster not fully upgraded, ignores the listeners | every start lost | the documented upgrade order: the pinned engine on every node first (README, "Supported engine version"). The adapter does not check it |
| A later engine changes where listeners run or what it refuses | the adapter refuses a model the engine deploys, or the other way round | `ZenBpmListenerModelsIT` fails at the re-pin which brings the change |
| A model drawn for Camunda 8 with listeners of its own, in a claimed process | the boot ends until each listener is removed | the message names every element; serving or marking listeners is a later epic |
| A definition deployed past the adapter carries a listener whose type equals a task's | the stream would hand its job to a task method | the stream fails such a job as an incident with the fix (S14.1.2) |
| A model whose claimed start event has no flow | the boot ends | the writer's message names the start event and the fix |
| A cancelled workflow stays unreported | `@WorkflowEnded` never runs | GAPS 9, unchanged by this epic |
| The maintainers keep decision 26 | F14.3 stops | S14.1.2 and F14.2 stand on their own against the pin |
| The maintainers want the platform's contract instead of the refusal | S14.2.2 changes | the hand-over below is planned and needs no change of F14.1 or F14.3 |

## Later, not in this epic

- **A modelled listener handed to the core.** What `ADAPTER-AUTHORS.md` asks: every listener of a
  claimed process goes to `validateTaskWiring` as `BpmnTaskSpec.listener(elementId, type)`, the core
  ends the boot unless the listener is marked `implemented-externally=true` (platform decision 119),
  and a marked one is deployed and left to its worker. A `@WorkflowTask` method which names a
  listener's type is refused; a listener's `type` is left as drawn under every name-clash-avoidance
  mode; a type which equals a job type the module subscribes or polls is refused. This was S14.2.2
  of the plan before 2026-11-29.
- **A method serves a listener** by its job type, behind a key (the twin of camunda8-adapter
  decision 27).
- **The workflow's name with the completion.** The start handler could complete its job with the
  name and spare the `PATCH`. That changes decision 46, and the `PATCH` also reaches an instance the
  completion does not (decisions 34 and 35), so it is a question for the maintainers.
- **The end markers** (decision 52) go once the engine runs an `end` listener on an end event or on
  the process.
- **A cancelled workflow** (GAPS 9) needs the engine's `cancel` listener on the process element. The
  epic as it was planned with it is kept in `docs/reviews/2026-11-08-E13.6-cancel-listener-backup/`
  (not committed).
