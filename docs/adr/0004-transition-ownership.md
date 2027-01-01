# Derive the owner of a transition from its source and target

The builder derives which machine or region owns a transition from the transition's source and target states. Today the root machine owns every transition unless the model names an owner with `.state(...)`, which the reference guide does not mention. As a result, one event moves only one of two parallel regions, and the model gives no sign of the reason.

The owner decided this on 2026-12-29. It is not implemented yet.

An explicit `.state(...)` stays valid.

## Repair the failures first

At 89c083bd, a transition that a nested machine owns can prevent the parent from completing, lose history, leave a deferred event unrecalled, or fail to leave through an exit point. One case never returns. These failures need repair before, or together with, the new default. Otherwise the default would expose more applications to them.

## Considered options

- **Keep `.state(...)` explicit and document it.** This changes no existing application, but the simplest way to write a parallel model stays wrong.
- **Reject or warn about a shared event without an owner.** This shows the problem, but it makes users state something that the model already implies.

## Consequences

A second region can start to react to an event that only one region handled before. A setting restores the old rule. The setting is deprecated from the start and goes away in the next major release.
