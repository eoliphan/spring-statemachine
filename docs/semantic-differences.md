# Known semantic gaps and differences

Use this as a starting point when you judge whether behavior is correct. It lists where UML, the Spring documentation and the code are known to disagree or say nothing. [ADR 0001](adr/0001-documented-contracts-and-compatibility.md) defines how to resolve a conflict.

**This list is incomplete.** It holds findings made so far, not the result of a clause-by-clause review. A missing entry does not mean that behavior conforms. Recheck an entry against the current code before you rely on it.

## What each source can settle

ADR 0001 does not rank sources strictly: a credible contradiction from any one of them warrants investigation. This table describes what each source is good evidence for.

| Source | Use it for | Limits |
|---|---|---|
| Owner decisions in ADRs and fork tickets | The chosen behavior of this fork | May still differ from the current code |
| [UML 2.5.1](https://www.omg.org/spec/UML/2.5.1), clause 14 | Baseline meaning of supported concepts | Leaves some behavior open. No rule found there for persistence or rollback. |
| [PSSM 1.0](https://www.omg.org/spec/PSSM/1.0), clauses 9.3 and 9.4 | Precise expected order of behavior, with tests | Interprets UML strictly. See [Using PSSM](#using-pssm). |
| Reference guide and Javadoc | What Spring promises to users | Can share a mistake with the code |
| Upstream maintainer comments | Original intent | Intent at that time, not a contract |
| Code and tests | Current behavior | Do not prove that the behavior is intended |
| Upstream issues and changelog | Leads, user reports and compatibility risk | Reports may be unconfirmed or already fixed |
| [SCXML](https://www.w3.org/TR/scxml/) | A second opinion where UML is unclear | Upstream did not adopt it |

The upstream maintainer described UML as the basis in issue comments:

- "uml spec we rely on" ([#205](https://github.com/spring-attic/spring-statemachine/issues/205#issuecomment-213424957), 2016)
- "UML spec is quite loose on some parts and leaves a lot of things undefined to get decided by the implementation" ([#379](https://github.com/spring-attic/spring-statemachine/issues/379#issuecomment-308442903), 2017)
- On SCXML: "definitely it would not suit needs for our use cases" ([#78](https://github.com/spring-attic/spring-statemachine/issues/78#issuecomment-115278780), 2015). The question there was an XML configuration format, not semantics.

The reference guide itself does not rank its sources.

## Known entries

**Conflict** means that the code contradicts a source. **Undefined** means that no source settles the question. **Interpretation** means that Spring chose a meaning where UML is open.

| Behavior today | Compared with | Kind | Status |
|---|---|---|---|
| A transition action runs before the exit action of the source state. | UML 14.2.3.9.6 and SCXML 3.1.1: exit, transition, entry. The guide does not document a deviation. | Conflict | Reproduced at 3b29338f. Repair decided in #128. [Upstream #960](https://github.com/spring-attic/spring-statemachine/issues/960) |
| Leaving a state with parallel regions does not run the exit actions of the states inside them. Only the exit action of the outer state runs. | UML 14.2.3.4.6, PSSM Exiting 003 | Conflict | Reproduced at 89c083bd with two regions. A single nested region works. See #125. [Upstream #1167](https://github.com/spring-attic/spring-statemachine/issues/1167) |
| Entering deep history also runs the entry action of the nested initial state, before the remembered state is entered. Shallow history runs the entry action of the remembered state twice. | PSSM History 001 and 004. UML 14.2.3.4.4 | Conflict | Reproduced at 89c083bd. The final state is correct if no nested machine owns the transitions. See #131. |
| A state that defers an event never uses its own transition for that event. | UML 14.2.3.4.4 and PSSM test Deferred 002: the state's own transition overrides deferral. The guide describes only deferral against a superstate or a parallel region. | Conflict | Reproduced at 89c083bd. Repair decided in #129. |
| A nested state's transition does not override deferral by the state around it. | PSSM Deferred 003. The guide covers only the opposite case. | Conflict | Reproduced at 89c083bd. Repair decided in #129. |
| One event moves only one parallel region, unless each transition names its owning state with `.state(...)`. | UML 14.2.3.9.1, PSSM Event 009. The guide does not mention `.state(...)`. | Conflict | Reproduced at 89c083bd. Repair decided in #126. See [Transition ownership](#transition-ownership). Upstream [#547](https://github.com/spring-attic/spring-statemachine/issues/547), [#1111](https://github.com/spring-attic/spring-statemachine/issues/1111) |
| With `.state(...)`, history, parent completion, recall of deferred events and exit points can fail. | PSSM History 001, Transition 017, Deferred 001 | Conflict | Reproduced at 89c083bd. See #126. See [Transition ownership](#transition-ownership). |
| A machine that starts in a state with two parallel regions completes that state at once. Entering the same state through a transition waits correctly. | UML 14.2.3.8.3, PSSM Transition 017 | Conflict | Reproduced at 3b29338f and 89c083bd. Repaired with #127 and #119 for the default `CHILD` policy, also after a restore. `PARENT` keeps the early exit. |
| A state with parallel regions does not complete on its second visit. The region that finished last stops when it starts again. | UML 14.2.3.8.3 | Conflict | Reproduced at f9c9511f. Repaired with #119. |
| A transition from a nested state to the state around it re-enters the last active nested state, not the initial state. | PSSM Entering 009 | Conflict | Reproduced at 89c083bd. Repair decided in #130. #99 covers re-entry after a restore. |
| The first parallel region that reaches an exit point leaves the whole state. | PSSM Exit 002: the exit point acts as a join. The guide does not describe this case. | Conflict | Reproduced at 89c083bd. Repair decided in #132. |
| State is saved after the transition action and before the exit and entry actions. | No rule found in UML clause 14. The guide does not state the order. | Undefined | Reproduced at 3b29338f. New order decided in #128. |
| Variable changes remain after a failed save. | The guide says that a failed save can halt the change "instead of ending in an inconsistent state". | Conflict with the guide's intent | Reproduced at 3b29338f. Repair decided in #123. |
| A failed save does not stop a choice or history transition. | The same guide passage. | Conflict | Confirmed on four stores. Repair decided in #102. |
| A failed save still reports `ACCEPTED` and completes normally. | The guide does not define the event result. | Undefined | Decided in #102: leave unchanged. A save conflict will also report an error on completion (#122). |
| Variable changes made by an internal transition are not saved until the next state change. | No rule found in UML clause 14. The guide does not mention it. | Undefined | Reproduced at 89c083bd. Undecided, see #133. |
| Variable changes made by an entry action are not saved until the next state change. | No rule found in UML clause 14. The guide does not mention it. | Undefined | Reproduced at 89c083bd. Decided: leave unchanged and document. |
| A state with one nested machine can complete before that machine ends. | UML 14.2.3.8.3 | Conflict | Repaired in 89c083bd (#104) for the default `CHILD` policy. `PARENT` keeps the early exit. |
| `stateDo` on a state that contains other states never runs. | The guide states no such exception. | Conflict | Reproduced. Repair decided in #103. |
| A state can complete before its asynchronous entry action finishes. | UML 14.2.3.8.3 | Conflict | Reproduced. Undecided, see #116. |
| A recalled deferred event that nothing handles stays saved. | The guide says that the machine should discard it. | Conflict | Documented in the guide. See #62. |
| Internal transitions for one event in two parallel regions run only one action when a common parent owns them. | UML 14.2.3.9.1: each region can fire a transition for the event. | Conflict | See #79 and #92. |
| A guard that throws counts as `false`. | No rule found in UML clause 14 for a guard that throws. | Interpretation | Deliberate. [Upstream #477](https://github.com/spring-attic/spring-statemachine/issues/477#issuecomment-359181241) |

### Transition ownership

`.state(...)` on a transition selects the machine that owns it. Its only documentation is one line of Javadoc. Without it, the root machine owns the transition. The probes at 89c083bd showed these results:

| Case | Root machine owns the transition | Nested machine owns it, with `.state(parent)` |
|---|---|---|
| One event, two parallel regions | Only one region moves | Both regions move |
| Two parallel regions reach their end states | The parent completes, if each region has its own event | The parent completes |
| One nested machine reaches its end state | The parent completes | **The parent never completes** |
| Leave, then return through deep history, single nested machine | The remembered state is restored | **The initial state is entered** |
| Transition from the parent to its own history, two nested levels | The remembered state is restored | **No nested state is active, and later events are denied** |
| Event deferred in a single nested machine, then recalled | Recalled | **Not recalled** |
| Event deferred in one of two parallel regions, then recalled | **Not recalled** | Recalled |
| Transition into an exit point | The state is left | **With an event, the state is not left. Without a trigger, the machine loops forever.** |

Set `.state(...)` only on transitions inside parallel regions, until this is repaired. Leave it out on a transition into an exit point, also inside parallel regions. Deep history with a second region worked in both columns.

The owner decided the repairs in #122, #123, #126, #128, #129, #130 and #132 on 2026-12-29. [ADR 0003](adr/0003-transition-order-and-save.md) and [ADR 0004](adr/0004-transition-ownership.md) give the reasons for the largest changes.

## Adding an entry

- Cite the clause, guide passage or comment that you compared.
- Say whether the behavior was reproduced, and at which revision.
- Link the ticket or decision. Update the entry when either changes.
- Write "no rule found" when you searched and found nothing. Do not write that a specification permits the behavior.

## Sources not yet mined

- **Upstream issues.** 74 of 892 mention UML. They need checking against the current code.
- **Upstream maintainer comments** that explain a choice.
- **Changelog and commit history**, for behavior changed on purpose.
- **The PSSM tests that the translator skips.** See [Using PSSM](#using-pssm).
- **OMG issue trackers** for [UML](https://issues.omg.org/issues/spec/UML) and [PSSM](https://issues.omg.org/issues/spec/PSSM), for known ambiguities and errors in the specifications.

## Using PSSM

PSSM defines precise execution semantics for UML state machines. Two parts are useful here:

- **Clause 9.4** lists numbered requirements, such as Exiting 003, and links most of them to tests. Use these IDs as the rows of a clause-by-clause review.
- **Clause 9.3** has about 100 small tests. Each gives a model, the events to send, the expected trace and any acceptable alternative traces.

Do not translate the tests by hand. The files in `tools/pssm` do it:

- `extract.py` reads the published test suite and writes one table of models, events and expected traces. It prints a reason for each test that it skips.
- `PssmRunnerTests.java` builds each model with the Spring DSL, sends the events and compares the traces.
- `PssmProbeTests.java` holds the small models that isolate each confirmed difference.
- `TransitionOwnerProbeTests.java` and `RegionStartProbeTests.java` are the replays for #126 and #127.
- The other `*ProbeTests.java` files are the replays for #128 to #133.

These files are not part of the build. To run them:

1. Download `PSSM_TestSuite.xmi` and the PDF from the OMG into a directory outside this repository. Convert the PDF to text.
2. Run `python3 -I tools/pssm/extract.py <suite.xmi> <pssm.txt> <tests.tsv>`.
3. Copy the Java files into the `org.springframework.statemachine.support` test package of the core module.
4. Run `PSSM_TESTS=<tests.tsv> ./gradlew :spring-statemachine-core:test --tests '*PssmRunnerTests' -i --rerun`.

Set `PSSM_OWNER=none` to leave out `.state(...)`, or `PSSM_OWNER=exit` to reproduce the endless loop.

The translator covers 67 tests. Two runs at 89c083bd gave the same result for every test:

| Result | Tests | Cause |
|---|---|---|
| Match | 25 | |
| Not supported by the Spring DSL | 14 | Region without an initial state, terminate pseudostate, initial transition to a junction or nested state, exit point with several transitions |
| Only the order differs | 6 | A transition action runs before the exit action (#124) |
| Differs | 5 | Exit actions in parallel regions (#125): Exiting 001, 003 and 005, Transition 011-D, Event 016-B |
| Differs | 6 | History 001-A to 001-D, 002-A and 002-B. The main cause is transition ownership. Not every trace was isolated separately. |
| Differs | 4 | An entry point without `withEntry`, which Spring requires: Entry 002-A and 002-D, Transition 011-B and 011-E. Not treated as a defect. |
| Differs | 3 | Deferral against a transition: Deferred 002, 003 and 004-A |
| Differs | 2 | Exit point as a join: Exit 002, Fork 001 |
| Differs | 1 | Re-entry of the surrounding state: Transition 011-C |
| Differs | 1 | `stateDo` on a composite state (#103): Transition 017 |

The runner leaves out transition actions that the Spring DSL cannot express, such as those on a fork. A match does not cover them.

Before you treat a difference as a defect:

- Reduce it to one behavior. Many PSSM tests use completion transitions, and the exit and transition order (#124) can hide the result under test.
- Test with and without `.state(...)`. The two can give different results.
- Check that Spring supports the model. For example, `withFork` and `withJoin` take no transition actions.
- Check the PSSM issue tracker. Some published tests have reported errors.
- Apply ADR 0001. PSSM does not cover persistence or timer triggers, and Spring does not claim PSSM conformance.

Cite test names and requirement IDs. Do not copy the specification text or diagrams into this repository, because its license restricts redistribution.

## Design references

Use these for ideas when UML is silent, mainly on persistence, effects and API ergonomics. They are not evidence that Spring's behavior is right or wrong. A difference from them is not a defect.

| Reference | What it is | Useful for |
|---|---|---|
| [Harel, "Statecharts: a visual formalism for complex systems"](https://www.inf.ed.ac.uk/teaching/courses/seoc/2006_2007/resources/statecharts.pdf) (1987) | The paper that introduced statecharts. It is not a standard, and it discusses formal semantics only briefly. | Why hierarchy, parallel regions and history exist |
| [XState](https://github.com/statelyai/xstate) (JavaScript and TypeScript) | A library "inspired by the SCXML specification" | **Effects:** a [pure transition function](https://stately.ai/docs/pure-transitions) returns the next state and the actions without running them. **Restore:** machine actions [are not run again](https://stately.ai/docs/persistence), but invocations restart. Relevant to #123 and #124. |
| [Fulcrologic Statecharts](https://github.com/fulcrologic/statecharts) (Clojure) | A library that follows SCXML semantics without the XML | Separate, replaceable parts for the algorithm, data, event queue and stored state. Low priority. |

Later statechart variants, such as STATEMATE, define different semantics. Do not cite "Harel semantics" to settle a UML question.
