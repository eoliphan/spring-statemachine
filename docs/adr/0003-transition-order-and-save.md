# Run exit, transition and entry actions in that order, and save before entry

A transition from one state to another runs in this order: exit actions, transition action, save, entry actions. UML and SCXML require exit, transition, entry, and nothing documents the current order as a deliberate deviation. Neither UML nor the reference guide says when the state is saved, so we define that here.

The owner decided this on 2026-12-29. It is not implemented yet. Today the order is transition action, save, exit actions, entry actions.

## Established configuration

The change takes effect when the save succeeds. Without persistence, it takes effect after the transition action. An entry action that fails afterwards does not undo the transition.

## When a save fails

- The machine stays in the source state, and no entry action of the target runs.
- [Extended state](../../GLOSSARY.md#states-and-hierarchy) returns to the variables that existed before the transition. This covers variables that were added, removed or replaced. It does not cover a change inside a mutable object.
- The timers and activity of the source state start again. Its entry action does not run again.
- The event result does not change.

A transition action that fails and stops the transition has the same result: the machine stays in the source state, its variables are restored, and its timers and activity start again. Otherwise a retry would apply the same change twice.

## When the save conflicts with a newer record

The caller sees the conflict as an error when event processing completes. The event is still reported as accepted, because acceptance does not mean that processing succeeded. The machine sets a [machine error](../../GLOSSARY.md#errors-and-recovery) and refuses ordinary events until it is reloaded. The framework does not send the event again, because the event may no longer be valid in the newer state.

## Considered options

- **Save first, then exit, transition, entry.** A failed save would have no side effects, but the record would miss the variables that the transition action changes.
- **Exit, transition, entry, then save.** The record would hold every change, but entry actions would run before a save that can still fail.
- **Keep the current order.** A failed save leaves the source state untouched, but the order contradicts UML and SCXML without a stated reason.

## Consequences

- An exit action can run more than once, because it has already run when a save fails. The guide must say so.
- Variable changes made by an entry action reach the store only with the next save. We accept this rather than save twice for each transition.
- Applications can depend on the old order without knowing it. A setting restores it. The setting is deprecated from the start and goes away in the next major release.
