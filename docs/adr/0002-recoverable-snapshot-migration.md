# Preserve recoverability when snapshots evolve

An upgrade can strand an in-flight machine or silently restart work that already happened. Read compatible snapshots directly and prefer a known, unambiguous migration over rejecting an obsolete representation. Preserve the original record until recovery succeeds so that a failed attempt can be retried.

## Responsibility and failure

The framework owns translations between its representations. Applications supply mappings that require business knowledge, such as choosing a successor to a removed state. If the saved data and applicable mappings cannot identify a unique valid outcome, reject restoration of the affected machine, retain the source and explain what could not be resolved.

## Consequences

Prefer translation in memory on read. Make migration observable and repeatable, and replace durable data only at a defined safe point after successful recovery. A mixed-version deployment may still need the older representation. Assess reader compatibility and downgrade options before changing what writers emit.

## Restoration and partial updates

Restoration replaces the snapshot's authoritative scope. Otherwise, restoring an older snapshot into a reused instance could retain history from a later run. Preserve the saved position and explicit history independently, even when they differ. If the record's scope is unclear, resolve it through a compatibility rule or migration before declaring recovery successful.

A partial update preserves omitted values only for the same [logical machine](../../GLOSSARY.md#states-and-hierarchy). Reusing an instance or matching a local identifier alone cannot establish that continuity. If identity is uncertain, do not carry retained information into another process.
