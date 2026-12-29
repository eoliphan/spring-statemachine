# Spring Statemachine

This shared vocabulary describes the intended behavior of Spring Statemachine across modules. The [domain review register](docs/domain-review.md) tracks where current behavior differs or still needs verification.

## Language

### States and hierarchy

**State machine**:
A model of the situations a system can occupy and the transitions it can take. A machine instance follows that model during execution.

**Logical machine**:
The continuing execution of one modeled process, such as the handling of a particular order, across runs and machine instances. A machine identifier is evidence of continuity only within the scope in which it identifies that process.

**State**:
A situation a machine can occupy, such as awaiting payment.

**Initial state**:
The **State** selected on ordinary initial entry to a machine or **Region**.

**Extended state**:
Values carried alongside the **State configuration**, such as a retry count that a **Guard** can inspect.

**Region**:
A part of a machine or **Composite state** with its own states and transitions. Its place in the hierarchy distinguishes it from other regions, even when local names coincide.

**State identifier**:
The name or value that identifies a **State** within its owning **Region**.

**Composite state**:
A **State** containing one or more regions. A composite state with two or more regions is orthogonal.

**Submachine**:
A machine nested within a **State** of another machine.

**Leaf state**:
A **State** with no nested states.

**State configuration**:
The arrangement of occupied states across a machine's hierarchy and regions, including enclosing states and their occupied descendants.

**Established configuration**:
A **State configuration** that has taken effect for the machine or region concerned. With persistence, it takes effect once its **Snapshot** is saved, so an **Entry action** can fail even when the transition establishes its destination.

### Lifecycle and state

**Run**:
One period of execution from startup through stopping. A restart begins another run, even if the same machine instance is reused.

**Ordinary restart**:
Starting a stopped machine again without an intervening **Reset** or **Restoration**. The new **Run** follows initial entry even while the previous state may still be observable.

**Running**:
The lifecycle phase after startup has finished and before stopping begins.

**Stopped**:
The lifecycle condition after execution has ceased. Stopping alone does not establish **Completion**.

**Active state**:
A **State** occupied during execution. A state can become active during startup, before the machine is **Running**.

**Active configuration**:
The **State configuration** occupied during execution. It can include several active leaves in different regions.

**Active leaf**:
A **Leaf state** in the **Active configuration**.

**Last known state**:
The state retained for observation after a run stops. It remains visible through ordinary restart until a replacement state becomes visible.

**End state**:
A **State** that marks **Completion** of the enclosing **Region**. The corresponding UML term is *final state*.

**Termination**:
In UML, the immediate end of the entire machine's execution through a terminate pseudostate. A single **Region** reaching an **End state** does not imply termination.

**Completion**:
A **Region** completes when it reaches its **End state** or regains it through **Restoration**. A machine completes when all its directly owned regions complete, so a **Submachine** can finish while its parent continues.

**Completion event**:
An internal indication that a state's entry and ongoing activities have finished and all regions directly owned by that state, or its **Submachine**, have completed. It can enable a **Transition** out of the state.

### Reset and restoration

**Reset**:
The operation of establishing a starting configuration for a state machine. Starting the machine is a separate operation.

**Restoration**:
Recovery through **Reset** that replaces the configuration and history within the scope for which a **Snapshot** is authoritative. It preserves the saved position and remembered history independently, without replaying the transitions or entry actions that established them.

**Partial restoration**:
An incomplete recovery in which only some required parts of a saved configuration have been restored. The affected machine remains unavailable for ordinary processing until a valid configuration is established.

**Deferred startup**:
The interval in which a restored machine awaits a separate start. Timer expiration during this interval cannot trigger a transition or its effects before startup.

### History

**History state**:
A pseudostate that directs entry according to a region's history.

**History re-entry**:
Entry through a **History state** during execution. It includes the entry actions along the selected path.

**History owner**:
A particular **History state** declaration in its enclosing scope. Each owner has independent history, even when local identifiers coincide.

**Provisional entry**:
An attempted entry whose outcome is still pending. Its destination may already be visible while the previous **Remembered configuration** remains authoritative.

**Remembered configuration**:
The portion of an **Established configuration** retained by a **History owner** for later re-entry. An ordinary initial visit counts, while **Restoration** alone leaves the saved history intact even when it differs from the saved position.

**Shallow history**:
History of the immediate substate last occupied in a **Region**. Re-entry uses ordinary entry rules for any states nested beneath it.

**Deep history**:
History of the full **State configuration** last occupied in a **Region**, including the nested states of each parallel region.

**Default history transition**:
An optional transition from a **History state** used when history is unset or the owning **Region** previously completed. In either case, ordinary region entry applies if no such transition is defined.

**Unset history**:
The condition of a **History owner** that has no **Remembered configuration**. A scope without a **History state** has no owner at all.

**Populated history**:
The condition of a **History owner** that has a **Remembered configuration**.

### Transitions and events

**Transition**:
A rule for how a machine can respond in a given state. An internal transition can perform work without leaving that state.

**Guard**:
A condition that must hold for a **Transition** to be eligible.

**Action**:
Work performed as part of a **Transition**, on entering or leaving a **State**, or while a state is active.

**Exit action**:
An **Action** performed on leaving a **State**, before any **Transition action**. Nested states are left before the states that enclose them.

**Transition action**:
An **Action** that belongs to a **Transition**, performed after the source is left and before the target is entered.
_Avoid_: Effect

**Entry action**:
An **Action** performed on entering a **State**, after any **Transition action**. Enclosing states are entered before the states nested in them.

**Transition owner**:
The machine or **Region** responsible for a **Transition**. Each region responds to an **Event** with the transitions it owns.

**Exit point**:
A pseudostate through which a **Composite state** is left. When several of its parallel regions lead to the same exit point, the state is left once all of those regions reach it.

**Triggerless transition**:
A **Transition** that can proceed without a triggering event when its prerequisites are satisfied. Also called an *anonymous transition*.

**Event**:
An occurrence offered to a machine for processing. Different regions can respond differently to the same occurrence.

**Accepted event**:
An **Event** a **Region** has taken responsibility for processing. Acceptance alone does not establish a state change or successful processing.

**Denied event**:
An **Event** a **Region** declines to process or retain.

**Deferred event**:
An **Event** retained within the current **Run** until the **Active configuration** no longer defers it. On recall, the machine consumes or discards that occurrence.

**Deferral precedence**:
The innermost state decides whether an **Event** is deferred or handled, and within one state an eligible transition takes precedence over deferral. A nested state's deferral therefore takes precedence over a transition in an enclosing state. Acceptance by a parallel region takes precedence over deferral in a peer, leaving no deferred copy for later replay.

**Event receipt**:
The machine-wide outcome that at least one **Region** accepted or deferred an **Event**, regardless of evaluation order.

**Event processing completion**:
The end of processing an **Event**, whether processing succeeded or failed. It is independent of the machine's own **Completion**.

### Errors and recovery

**Processing failure**:
An unsuccessful operation during execution. A failure can be reported to the caller without leaving a **Machine error**.

**Machine error**:
A blocking condition set by the application or framework that survives an ordinary stop and restart. By default, it blocks ordinary events in the affected scope while a notified parent and unaffected siblings remain eligible to process events.

**Configuration validity**:
The condition that all required parts of a machine's configuration are present and consistent with its model. Clearing a **Machine error** cannot make a partially restored configuration valid.

**Error recovery**:
Removal of a blocking **Machine error** within the recovered scope, including through a successful **Reset** or **Restoration**. Recovery leaves errors in other scopes and newer errors intact, independently of earlier diagnostic reports.

**Save conflict**:
A failed attempt to save a **Snapshot** because the stored record is newer than the one the machine loaded. The losing machine holds a stale position until **Restoration**.

### Timers

**Relative one-shot timer**:
A trigger that fires once after a configured delay. For a restored state, the full delay begins when execution resumes.

**Periodic timer**:
A trigger that fires at regular intervals. Restored execution starts a fresh schedule at startup using the configured timing, without replaying missed intervals.

### Persistence

**Snapshot**:
A saved account of a machine or part of it at a particular point in execution. An ordinary snapshot excludes pending deferred events and elapsed timer durations.

**Snapshot migration**:
Conversion of a **Snapshot** from an earlier representation or machine definition to a current one, preserving the meaning of the saved position and history.

**Ambiguous history**:
Saved history with more than one plausible **History owner** or remembered target after accounting for the machine's structure and available context.

**Complete snapshot**:
A **Snapshot** authoritative for the entire configuration and history in its declared scope. An omitted **History owner** within that scope has **Unset history**.

**Partial observation**:
Information about only some owners in a scope. An absent observation says nothing about that owner's history and leaves it unchanged.

**Partial update**:
A change that merges supplied values into the existing information for the same **Logical machine**. Omitted values remain unchanged.

**History update**:
An instruction to set one owner's **Remembered configuration** or explicitly clear it. Consecutive identical updates have the same effect as one, and updates to distinct owners can be applied in either order.
