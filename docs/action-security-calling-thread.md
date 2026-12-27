# Calling-Thread Action Security Evidence (#69, #11)

- **Target production baseline**: `e8ef0762eac29cd4eabd7891a9d5ba7db4b923c9` (no `src/main` changes; only `ActionSecurityTests.java` and this record changed).
- **Test seam**: `spring-statemachine-core/src/test/java/org/springframework/statemachine/security/ActionSecurityTests.java` (`@EnableMethodSecurity(securedEnabled = true)`, proxied `Action` bean with `@Secured("ROLE_USER")` on `execute`, registered directly as the entry action of `S1`, `autoStartup(false)`, calling thread only). A test interceptor on the same proxy records each attempt before the security check..

## Focused Commands and Fresh Results

- `./gradlew :spring-statemachine-core:test --tests 'org.springframework.statemachine.security.ActionSecurityTests' --rerun`: `3` executed, `3` passed, `0` failed, `0` errors, `0` skipped.
  - Executed tests: `actionBeanIsProtected()`, `authorizedThenUnauthorized()`, `unauthorizedThenAuthorized()`.
- `./gradlew :spring-statemachine-core:test --tests 'org.springframework.statemachine.security.*' --rerun`: `110` executed, `110` passed, `0` failed, `0` errors, `0` skipped across all 9 security test classes.
- **Skips**: `0` skips. `@Disabled("TODO: REACTOR rethink security things")` was removed from `ActionSecurityTests`, and no security test remains skipped.

## Separate Observations and Destination Referral

| Order test | Send (caller) | ResultType | `complete()` terminal | Body effects | Observed destination |
| --- | --- | --- | --- | --- | --- |
| `authorizedThenUnauthorized` (startup `startup-foo`) | `A1` (`caller-user`, `ROLE_USER`) | `ACCEPTED` | `onComplete()` | `1` (`caller-user`, test thread) | `[S1]` |
| `authorizedThenUnauthorized` (startup `startup-foo`) | `A2` (`caller-foo`, `ROLE_FOO`) | `ACCEPTED` | `onError(StateMachineException)` -> `AuthorizationDeniedException` | `0` | `[S1]` (recorded before teardown, not pinned) |
| `unauthorizedThenAuthorized` (startup `startup-user`) | `A1` (`caller-foo`, `ROLE_FOO`) | `ACCEPTED` | `onError(StateMachineException)` -> `AuthorizationDeniedException` | `0` | `[S1]` (recorded before `B`, not pinned) |
| `unauthorizedThenAuthorized` (startup `startup-user`) | `A2` (`caller-user`, `ROLE_USER`) | `ACCEPTED` | `onComplete()` | `1` (`caller-user`, test thread) | `[S1]` |

- **Human review referral**: In both orders, the denied `S1` entry action transitions to `[S1]` while reporting `AuthorizationDeniedException` via `result.complete()` and running `0` body effects. This matches `docs/src/reference/asciidoc/sm-error-handling.adoc:75` and `GLOSSARY.md:43` for entry actions. Per #32 and #69, no new denied-destination rule is defined here; any contract change (such as halting in `S0` on a denied entry action) is referred for human review.

## Sensitivity Fault Record for #11 (Isolated Copy)

- **Isolation**: Disposable temporary git worktree created from the tested source, mutated, tested, and deleted (`git worktree remove --force`), leaving the committed source clean.
- **Mutation diff** (`ActionSecurityTests.java` `SecuredAction.execute`):
  ```diff
  -        @Secured("ROLE_USER")
           @Override
           public void execute(StateContext<States, Events> context) {
  ```
- **Command**: `./gradlew :spring-statemachine-core:test --tests 'org.springframework.statemachine.security.ActionSecurityTests' --rerun`
- **Result**: `3` executed, `0` passed, `3` failed, `0` errors, `0` skipped.
  - `actionBeanIsProtected()`: failed (`AssertionError`, expected `AccessDeniedException` for `control-foo`).
  - `authorizedThenUnauthorized()`: failed at `A2` (`caller-foo`) with unauthorized effect `[Call[principal=caller-foo, thread=Thread[#3,Test worker,5,main]]]` against expected empty and changed completion `terminal=onComplete()` against expected `AccessDeniedException`.
  - `unauthorizedThenAuthorized()`: failed at `A1` (`caller-foo`) with unauthorized effect `[Call[principal=caller-foo, thread=Thread[#3,Test worker,5,main]]]` against expected empty and changed completion `terminal=onComplete()` against expected `AccessDeniedException`.

## Faults in Production Code (Isolated Copy)

Each fault was planted alone and then removed. The command is the same as above.

| Fault | Result |
| --- | --- |
| `Actions.from` calls the target behind the proxy, so the machine bypasses the security check | `2` of `3` failed: both caller orders |
| `StateMachineEventResult.complete()` reports an unrelated `AccessDeniedException` | `2` of `3` failed: both caller orders |

The tests require the exception that the proxy threw to be in the cause chain of the processing result. They do not require a particular wrapper class.
