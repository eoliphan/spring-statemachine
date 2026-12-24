# Persistence Fixtures and Isolated Replays (#13)

This document records the provenance, registrations, construction and regeneration steps for pinned Kryo fixtures, along with isolated failing replays for #15 and #18. Ordinary characterization tests in core, Kryo and the shared store contract stay green without requiring data loss or exceptions as expected behavior.

## Fixture classification

Every pinned fixture belongs to one of three distinct categories:

- **Current-writer output**: bytes emitted by `KryoStateMachineSerialisationService` with `KryoStateMachineSerialisationDefaults.registerDefaults(Kryo)` and the current 8-field `StateMachineContextSerializer`.
- **Reconstructed V1 output**: bytes emitted by a synthetic 7-field serializer (`ReconstructedV1Serializer` / `StateMachineContextSerializerV1`, omitting `childRefs`) modeled after PR #722. These bytes are synthetic reproductions and do not establish failure on historical release artifacts.
- **Independently obtained release bytes**: bytes captured directly from a historical release build. No independently obtained release bytes are pinned yet.

Per [ADR 0002](adr/0002-recoverable-snapshot-migration.md), tests preserve source `byte[]` buffers unchanged across repeated reads and failed decode attempts.

## Pinned Kryo fixtures

All pinned Base64 strings live in `LegacyContextFixtureTests` (`spring-statemachine-kryo/src/test/java/org/springframework/statemachine/kryo/LegacyContextFixtureTests.java`).

Keep production revision and test harness revision distinct:

- **Production Kryo revision**: `f3e75af2` and `a7788fb8` are byte-identical under `spring-statemachine-kryo/src/main` (`git diff f3e75af2..a7788fb8 -- spring-statemachine-kryo/src/main` is empty, and `t3/implement-issue-13` makes zero changes under `src/main`).
- **Test harness revision**: the two single-child/referenced fixtures originated in `f69a0bb7` (pinned from `f3e75af2`). The two-child helpers (`twoChildContext()` and `encodeReconstructedV1WithProductionRegistrations(...)`) do not exist at `a7788fb8`; they were introduced in `t3/implement-issue-13` (first committed at `9cd50907` and maintained at `HEAD` of `t3/implement-issue-13`).

| Fixture constant | Classification | Production revision | Test harness revision | Registrations | Compatibility claim supported |
| --- | --- | --- | --- | --- | --- |
| `CURRENT_WRITER_INLINE_CHILD_F3E75AF2` | Current-writer output | `f3e75af2` (unchanged at `a7788fb8`) | `f69a0bb7` (retained at `HEAD`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes original single inline child followed by parent history and ID. |
| `CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2` | Current-writer output | `f3e75af2` (unchanged at `a7788fb8`) | `f69a0bb7` (retained at `HEAD`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes original referenced child IDs with empty inline children and empty history. |
| `CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8` | Current-writer output | `a7788fb8` (identical `src/main` to `f3e75af2`) | `t3/implement-issue-13` (`9cd50907` / `HEAD`) | Production defaults (`KryoStateMachineSerialisationDefaults`) | Current reader decodes two distinct inline children (IDs, states, events, history and absent headers/variables) followed by parent fields without duplicating children or crossing field boundaries. |
| `RECONSTRUCTED_V1_TWO_INLINE_CHILDREN` | Reconstructed V1 output | `a7788fb8` (identical `src/main` to `f3e75af2`) | `t3/implement-issue-13` (`9cd50907` / `HEAD`) | Production defaults with `StateMachineContext` and `DefaultStateMachineContext` assigned `ReconstructedV1Serializer` | Valid 7-field V1 encoding of two distinct children followed by parent history and ID under the V1 reader; serves as the isolated #18 replay input for the current reader. Does not prove behavior on independently obtained release bytes. |

### Fixture inputs and regeneration

To regenerate any fixture against an isolated `f3e75af2` or `a7788fb8` production baseline checkout, overlay `LegacyContextFixtureTests.java` from `t3/implement-issue-13` (`HEAD` or `9cd50907`) onto that checkout (`git checkout <harness-ref> -- spring-statemachine-kryo/src/test/java/org/springframework/statemachine/kryo/LegacyContextFixtureTests.java`) and run `:spring-statemachine-kryo:test --tests '*LegacyContextFixtureTests' --rerun-tasks --info`. On `t3/implement-issue-13` itself, `spring-statemachine-kryo/src/main` is unchanged from `f3e75af2` and `a7788fb8`, so running the test directly exercises the same production writer and registrations.

1. `CURRENT_WRITER_INLINE_CHILD_F3E75AF2`
   - Base64: `AQADAVOyAAAUAQENAQADAVMysgAAFAEAEAEAAwFyb290I8wUAQAQAQEDAwMGAwFyb2/0FAEA`
   - Input: child (`id="root#L"`, `state="S22"`, `event=null`, `eventHeaders=null`, `extendedState=null`, `childs=[]`, `childRefs=[]`, `history={}`) inside root (`id="root"`, `state="S2"`, `event=null`, `eventHeaders=null`, `extendedState=null`, `childs=[child]`, `childRefs=[]`, `history={"S2":"S22"}`), with `ArrayList` and `HashMap` concrete collections.
   - Entry point and regeneration: call `new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(saved)` inside `LegacyContextFixtureTests.inlineChildFollowedByParentFields` and Base64-encode the resulting byte array. Retain the original pinned bytes when changing writers.

2. `CURRENT_WRITER_REFERENCED_CHILDREN_F3E75AF2`
   - Base64: `AQADAVOyAAAUAQAQAQADAXJvb/QUAQIDAXJvb3QjzAMBcm9vdCPS`
   - Input: root (`id="root"`, `state="S2"`, `event=null`, `eventHeaders=null`, `extendedState=null`, `childs=[]`, `childRefs=["root#L", "root#R"]`, `history={}`), with `ArrayList` and `HashMap`.
   - Entry point and regeneration: call `new KryoStateMachineSerialisationService<String, String>().serialiseStateMachineContext(saved)` inside `LegacyContextFixtureTests.referencedChildren` and Base64-encode the resulting byte array.

3. `CURRENT_WRITER_TWO_INLINE_CHILDREN_A7788FB8`
   - Base64: `AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzBQBAA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDEAMBcm9vdCPSFAEAEAEBAwQDCAMBcm9v9BQBAA==`
   - Input: `left` (`id="root#L"`, `state="S22"`, `event="open-left"`, `eventHeaders=null`, `extendedState=null`, `childs=[]`, `childRefs=[]`, `history={"H2":"S22"}`) and `right` (`id="root#R"`, `state="S31"`, `event="open-right"`, `eventHeaders=null`, `extendedState=null`, `childs=[]`, `childRefs=[]`, `history={"H3":"S31"}`) inside `root` (`id="root"`, `state="S2"`, `event="switch"`, `eventHeaders=null`, `extendedState=null`, `childs=[left, right]`, `childRefs=[]`, `history={"S2":"S22"}`).
   - Entry point and regeneration: using `LegacyContextFixtureTests` from `t3/implement-issue-13` (on `t3/implement-issue-13` directly, or overlaid onto an isolated `a7788fb8` / `f3e75af2` checkout), encode `twoChildContext()` via `codec.serialiseStateMachineContext(twoChildContext())` (which delegates to `KryoStateMachineSerialisationService` with `KryoStateMachineSerialisationDefaults.registerDefaults(Kryo)`) and Base64-encode the byte array.

4. `RECONSTRUCTED_V1_TWO_INLINE_CHILDREN`
   - Base64: `AQMBc3dpdGPoAwFTsgAAFAECDQEDAW9wZW4tbGVm9AMBUzKyAAAUAQAQAQEDAUiyAwgDAXJvb3QjzA0BAwFvcGVuLXJpZ2j0AwFTM7EAABQBABABAQMBSLMDDwMBcm9vdCPSEAEBAwQDCAMBcm9v9A==`
   - Input: identical logical context to `twoChildContext()` above (`left`, `right`, `root`).
   - Registrations: `KryoStateMachineSerialisationDefaults.registerDefaults(kryo)` with `StateMachineContext.class` and `DefaultStateMachineContext.class` reassigned to `ReconstructedV1Serializer` (7 fields: `event`, `state`, `eventHeaders`, `variables`, `childs`, `historyStates`, `id`; no `childRefs`).
   - Entry point and regeneration: using `LegacyContextFixtureTests` from `t3/implement-issue-13` (on `t3/implement-issue-13` directly, or overlaid onto an isolated `a7788fb8` / `f3e75af2` checkout), encode `twoChildContext()` via `LegacyContextFixtureTests.encodeReconstructedV1WithProductionRegistrations(twoChildContext())` and Base64-encode the byte array.

`StateMachineContextSerializerTests.reconstructedV1WithTwoChildrenDecodesWithV1Reader` also exercises the unregistered default-Kryo `writeClassAndObject` path using `StateMachineContextSerializerV1`.

## Isolated failing replay for #15 (sibling history writes)

- **Tested production revision**: `a7788fb8`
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

- **Tested production revision**: `a7788fb8` (harness from `t3/implement-issue-13`)
- **Target tests**: `LegacyContextFixtureTests` and `StateMachineContextSerializerTests`
- **Command**:

```sh
./gradlew --no-parallel :spring-statemachine-kryo:test --tests '*LegacyContextFixtureTests' --tests '*StateMachineContextSerializerTests' --rerun-tasks
```

- **Replay steps (production registrations)**: wrap decoding in `try / finally` so source `byte[]` preservation (ADR 0002) is checked even when decoding throws, while letting the original failure escape:

```java
byte[] bytes = Base64.getDecoder().decode(RECONSTRUCTED_V1_TWO_INLINE_CHILDREN);
byte[] original = bytes.clone();
StateMachineContext<String, String> decoded;
try {
	decoded = codec.deserialiseStateMachineContext(bytes);
} finally {
	assertThat(bytes).containsExactly(original);
}
assertTwoChildContext(decoded);
```

- **Replay steps (default Kryo in `StateMachineContextSerializerTests`)**: using the `bytes` produced in `reconstructedV1WithTwoChildrenDecodesWithV1Reader`, run the matching `try / finally` check against the current `StateMachineContextSerializer`:

```java
Kryo kryoCurrent = new Kryo();
kryoCurrent.addDefaultSerializer(StateMachineContext.class, new StateMachineContextSerializer<>());
byte[] original = bytes.clone();
StateMachineContext<String, String> decoded;
try {
	decoded = (StateMachineContext<String, String>) kryoCurrent
			.readClassAndObject(new Input(new ByteArrayInputStream(bytes)));
} finally {
	assertThat(bytes).containsExactly(original);
}
assertThat(decoded).isEqualTo(root);
```

- **Expected successful assertions (for #18 once fixed)**:
  - **Production-registration fixture (`LegacyContextFixtureTests.RECONSTRUCTED_V1_TWO_INLINE_CHILDREN`)**:
    - `root`: `id="root"`, `state="S2"`, `event="switch"`, `eventHeaders=null`, `extendedState != null` with `extendedState.getVariables()=null`, `historyStates={"S2":"S22"}`, `childReferences=[]`, `childs` size 2 with distinct elements.
    - `child 0`: `id="root#L"`, `state="S22"`, `event="open-left"`, `eventHeaders=null`, `extendedState != null` with `extendedState.getVariables()=null`, `historyStates={"H2":"S22"}`, `childReferences=[]`, `childs=[]`.
    - `child 1`: `id="root#R"`, `state="S31"`, `event="open-right"`, `eventHeaders=null`, `extendedState != null` with `extendedState.getVariables()=null`, `historyStates={"H3":"S31"}`, `childReferences=[]`, `childs=[]`.
    - Source `byte[]` unchanged for retries (verified in `finally` even on failure).
  - **Default-Kryo direct replay (`StateMachineContextSerializerTests.reconstructedV1WithTwoChildrenDecodesWithV1Reader`)**:
    - `root`: `id="root"`, `state="S2"`, `event="switch"`, `eventHeaders={"rootHeader":"rootValue"}`, `extendedState.getVariables()={"rootKey":"rootVar"}`, `historyStates={"S2":"S22"}`, `childReferences=[]`, `childs` size 2 with distinct elements.
    - `child 0`: `id="root#L"`, `state="S22"`, `event="open-left"`, `eventHeaders={"h1":"v1"}`, `extendedState.getVariables()={"k1":"val1"}`, `historyStates={"H2":"S22"}`, `childReferences=[]`, `childs=[]`.
    - `child 1`: `id="root#R"`, `state="S31"`, `event="open-right"`, `eventHeaders={"h2":"v2"}`, `extendedState.getVariables()={"k2":"val2"}`, `historyStates={"H3":"S31"}`, `childReferences=[]`, `childs=[]`.
    - Source `byte[]` unchanged for retries (verified in `finally` even on failure).
- **Observed baseline results at `a7788fb8`**:
  - Both the production-registration replay (`KryoStateMachineSerialisationService`) and the default-Kryo replay (`StateMachineContextSerializer`) execute the `finally` check (passing `assertThat(bytes).containsExactly(original)`) and let `java.lang.ClassCastException: class java.util.HashMap cannot be cast to class java.util.List` escape.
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
