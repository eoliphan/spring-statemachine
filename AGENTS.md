## Agent skills

### Issue tracker

Track issues in GitHub on eoliphan/spring-statemachine.
See `docs/agents/issue-tracker.md`.

### Triage labels

Use the five standard Fieldkit triage labels.
See `docs/agents/triage-labels.md`.

### Domain docs

Use a single shared domain vocabulary and architecture
decision records across all modules.
See `docs/agents/domain.md`.

### Judging behavior

Before calling behavior correct, normal or a bug, apply
`docs/adr/0001-documented-contracts-and-compatibility.md`.
Start with the known gaps in `docs/semantic-differences.md`, and
add confirmed findings there. The list is incomplete.
Check UML 2.5.1 chapter 14, then the reference guide and Javadoc,
then the implementation and tests. Reproduce a suspected defect
before filing it as confirmed. State where the sources disagree
or say nothing.

### Commit sign-off during fork review

The fork's DCO policy is pending maintainer review. Record missing
`Signed-off-by` trailers once as a policy question. Do not send work
back for that reason alone, rewrite history, or attest for a contributor.
Honor any enforced repository checks. This guidance leaves the inherited
contribution policy unchanged.
