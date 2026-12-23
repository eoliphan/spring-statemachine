# Persistence Fixtures and Isolated Replays (#13)

This document records the provenance, registrations, construction and regeneration steps for pinned Kryo fixtures, along with isolated failing replays for #15 and #18. Ordinary characterization tests in core, Kryo and the shared store contract stay green without requiring data loss or exceptions as expected behavior.

## Fixture classification

Every pinned fixture belongs to one of three distinct categories:

- **Current-writer output**: bytes emitted by `KryoStateMachineSerialisationService` with `KryoStateMachineSerialisationDefaults.registerDefaults(Kryo)` and the current 8-field `StateMachineContextSerializer`.
- **Reconstructed V1 output**: bytes emitted by a synthetic 7-field serializer (`ReconstructedV1Serializer` / `StateMachineContextSerializerV1`, omitting `childRefs`) modeled after PR #722. These bytes are synthetic reproductions and do not establish failure on historical release artifacts.
- **Independently obtained release bytes**: bytes captured directly from a historical release build. No independently obtained release bytes are pinned yet.

Per [ADR 0002](adr/0002-recoverable-snapshot-migration.md), tests preserve source `byte[]` buffers unchanged across repeated reads and failed decode attempts.

## Pinned Kryo fixtures

All pinned Base64 strings live in `LegacyContextFixtureTests` (`spring-statemachine-kryo/src/test/java/org/springframework/statemachine/kryo/LegacyContextFixtureTests.java`). Production Kryo sources under `spring-statemachine-kryo/src/main` have no changes between `f3e75af2` and `a7788fb8`.

| Fixture constant | Classification | Source revision | Registrations | Compatibility claim supported |
| --- | --- | --- | --- | --- |
| `CURRENT_WRITER_INLINE_CHILD_F3E75AF2` | Current-writer output | `f3e75af2` (verified byte-identical at `a7788fb8`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes original single inline child followed by parent history and ID. |
| `CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2` | Current-writer output | `f3e75af2` (verified byte-identical at `a7788fb8`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes original referenced child IDs with empty inline children and empty history. |
| `CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8` | Current-writer output | `a7788fb8` (same writer and defaults as `f3e75af2`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes two distinct inline children (IDs, states, events, history) followed by parent fields without duplicating children or crossing field boundaries. |
| `RECONSTRUCTED_V1_TWO_INLINE_CHILDREN` | Reconstructed V1 output | `a7788fb8` (synthetic 7-field V1 writer) | Production defaults with `StateMachineContext` and `DefaultStateMachineContext` assigned `ReconstructedV1Serializer` | Valid 7-field V1 encoding of two distinct children followed by parent history and ID under the V1 reader; serves as the isolated #18 replay input for the current reader. Does not prove behavior on independently obtained release bytes. |

### Fixture inputs and regeneration

1. `CURRENT_WRITER_INLINE_CHILD_F3E75AF2`
   - Base64: `AQADAVOyAAAUAQENAQADAVMysgAAFAEAEAEAAwFyb290I8wUAQAQAQEDAwMGAwFyb2/0FAEA`
   - Input: child (`id="root#L"`, `state="S22"`, `event=null`, `childs=[]`, `childRefs=[]`, `history={}`) inside root (`id="root"`, `state="S2"`, `event=null`, `childs=[child]`, `childRefs=[]`, `history={"S2":"S22"}`), with `ArrayList` and `HashMap` concrete collections.
   - Regenerate: encode `saved` with `new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(saved)` at `f3e75af2` (or `a7788fb8`) and Base64-encode the byte array. Retain the original pinned bytes when changing writers.

2. `CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2`
   - Base64: `AQADAVOyAAAUAQAQAQADAXJvb/QUAQIDAXJvb3QjzAMBcm9vdCPS`
   - Input: root (`id="root"`, `state="S2"`, `event=null`, `childs=[]`, `childRefs=["root#L", "root#R"]`, `history={}`), with `ArrayList` and `HashMap`.
   - Regenerate: encode `saved` with `new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(saved)` at `f3e75af2` (or `a7788fb8`) and Base64-encode the byte array.

3. `CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8`
   - Base64: `AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzBQBAA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDEAMBcm9vdCPSFAEAEAEBAwQDCAMBcm9v9BQBAA==`
   - Input: `left` (`id="root#L"`, `state="S22"`, `event="open-left"`, `childs=[]`, `childRefs=[]`, `history={"H2":"S22"}`) and `right` (`id="root#R"`, `state="S31"`, `event="open-right"`, `childs=[]`, `childRefs=[]`, `history={"H3":"S31"}`) inside `root` (`id="root"`, `state="S2"`, `event="switch"`, `childs=[left, right]`, `childRefs=[]`, `history={"S2":"S22"}`).
   - Regenerate: encode `twoChildContext()` with `new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(saved)` at `a7788fb8` and Base64-encode the byte array.

4. `RECONSTRUCTED_V1_TWO_INLINE_CHILDREN`
   - Base64: `AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDDwMBcm9vdCPSEAEBAwQDCAMBcm9v9A==`
   - Input: identical logical context to `twoChildContext()` above (`left`, `right`, `root`).
   - Registrations: `KryoStateMachineSerialisationDefaults.registerDefaults(kryo)` with `StateMachineContext.class` and `DefaultStateMachineContext.class` reassigned to `ReconstructedV1Serializer` (7 fields: `event`, `state`, `eventHeaders`, `variables`, `childs`, `historyStates`, `id`; no `childRefs`).
   - Regenerate: encode `twoChildContext()` via `encodeReconstructedV1WithProductionRegistrations(saved)` in `LegacyContextFixtureTests` at `a7788fb8` and Base64-encode the byte array.

`StateMachineContextSerializerTests` also contains an unregistered default-Kryo test (`testReconstructedV1WithTwoChildrenDecodesWithV1Reader`) using `kryo.writeClassAndObject` with `StateMachineContextSerializerV1`.

## Isolated failing replay for #15 (sibling history writes)

- **Tested revision**: `a7788fb8`
- **Target test**: `HistoryWriteTests.traceSibling` (`spring-statemachine-core/src/test/java/org/springframework/statemachine/persist/HistoryWriteTests.java`)
- **Command**:

```sh
./gradlew --no-parallel :spring-statemachine-core:test --tests '*HistoryWriteTests' --rerun-tasks
```

- **Replay assertions**: add these assertions immediately after `var latest = store.read("order");` in `HistoryWriteTests.traceSibling` (and transfer them to #15 together with release and reacquisition checks):

```java
assertThat(latest.getState()).isEqualTo("S31");
assertThat(latest.getHistoryStates()).containsEntry("S2", "S22");
```

- **Observed baseline results at `a7788fb8`**:
  - Both variants first execute the root write under key `order`: `WriteRecord[phase=pre, machine=root, key=order, activeConfiguration=[S2, S22], outgoingPosition=S3, rememberedValues={S2=S22}]`.
  - Both live machines finish in `[S3, S31]` with `S2` remembering `S22`.
  - `siblingWithUnsetHistory` (`H3` declared and unset): child initialization `initial child [S31]` throws `StateMachineException` caused by `NullPointerException` on `HistoryPseudoState.getState().getId()`. No subsequent child write occurs (`subsequentChildWrites=[]`). The fresh read returns `order S3 {S2=S22}`, failing `assertThat(latest.getState()).isEqualTo("S31")` (expected `"S31"`, observed `"S3"`).
  - `siblingWithoutHistory` (no `H3` declaration): child initialization `initial child [S31]` succeeds and writes `WriteRecord[phase=initial, machine=child, key=order, activeConfiguration=[S31], outgoingPosition=S31, rememberedValues={}]`, replacing the root record. The fresh read returns `order S31 {}`, failing `assertThat(latest.getHistoryStates()).containsEntry("S2", "S22")` (expected `{S2=S22}`, observed `{}`).

## Isolated failing replay for #18 (reconstructed V1 two-child decode)

- **Tested revision**: `a7788fb8`
- **Target tests**: `LegacyContextFixtureTests` and `StateMachineContextSerializerTests`
- **Command**:

```sh
./gradlew --no-parallel :spring-statemachine-kryo:test --tests '*LegacyContextFixtureTests' --tests '*StateMachineContextSerializerTests' --rerun-tasks
```

- **Replay steps**:
  1. Decode `byte[] bytes = Base64.getDecoder().decode(RECONSTRUCTED_V1_TWO_INLINE_CHILDREN);` with the current production reader: `var decoded = codec.deserialiseStateMachineContext(bytes);`.
  2. Assert all expected fields with `assertTwoChildContext(decoded)` (parent `id="root"`, `state="S2"`, `event="switch"`, `historyStates={"S2":"S22"}`, `childReferences=[]`; child 0 `id="root#L"`, `state="S22"`, `event="open-left"`, `historyStates={"H2":"S22"}`; child 1 `id="root#R"`, `state="S31"`, `event="open-right"`, `historyStates={"H3":"S31"}`; distinct children with empty grandchildren and references) and verify `bytes` is unchanged for retries (ADR 0002).
- **Observed baseline results at `a7788fb8`**:
  - Decoding `RECONSTRUCTED_V1_TWO_INLINE_CHILDREN` with `KryoStateMachineSerialisationService` throws `java.lang.ClassCastException: class java.util.HashMap cannot be cast to class java.util.List`.
  - Decoding the default-Kryo `writeClassAndObject` two-child V1 stream in `StateMachineContextSerializerTests` with `StateMachineContextSerializer` throws the same `java.lang.ClassCastException: class java.util.HashMap cannot be cast to class java.util.List`.
  - The source `byte[]` remains unchanged after the exception.
  - Mechanism: after `StateMachineContextSerializer.read` finishes the 7 V1 fields of child 0, `input.canReadInt()` remains true because sibling child 1 and parent fields follow in the buffer. Reading `childRefs` for child 0 consumes child 1 recursively, and child 1's own `if (input.canReadInt())` check consumes the parent `historyStates` `HashMap` and fails casting it to `List`.
  - Scope limit: this replay uses reconstructed V1 bytes and does not establish failure on independently obtained historical release bytes.

## Portable store readback control (#4)

`AcquisitionContract.reacquireRestoresPopulatedShallowHistory` verifies populated shallow history persistence, independent store readback, release, fresh acquisition and shallow history re-entry across all store backends without backend adapter changes:

```sh
./gradlew --no-parallel --continue \
  :spring-statemachine-data-common:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-jpa:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-redis:test --tests '*AcquisitionContractTests' \
  :spring-statemachine-data-common:spring-statemachine-data-mongodb:test --tests '*AcquisitionContractTests'
```

Run Redis and MongoDB against disposable containers on the default test ports and inspect the JUnit XML reports to confirm zero skips.
