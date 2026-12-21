# Issue tracker

Issues and specifications live in GitHub Issues on
eoliphan/spring-statemachine.

## Repository targeting

Always explicitly target eoliphan/spring-statemachine.
The GitHub CLI may default to the archived upstream repository.

Use -R eoliphan/spring-statemachine on all gh issue commands.
Use repos/eoliphan/spring-statemachine for API requests.

## Conventions

- Create issues with `gh issue create`.
- Read issues with `gh issue view --json number,title,body,labels,comments`.
- List issues with `gh issue list` using appropriate filters.
- Link child issues using `--parent` or `--add-sub-issue`.
- Record dependencies using `--blocked-by` or `--add-blocked-by`.
- A ticket is unblocked when all its blockers are closed.
- Apply and remove labels using `gh issue edit`.
- Comment with an explanation before closing an issue.
- Reference upstream issues using their full repository or URL.

## Pull requests as a triage surface

**PRs as a request surface: no.**

Existing implementation, review and manual merge workflows
remain unchanged.

## Publishing and fetching

When a skill requests publication, create a GitHub issue.
When a skill requests a ticket, retrieve its description,
comments, labels and dependencies.

## Wayfinding

Use a parent issue labelled `wayfinder:map` to hold notes,
decisions and unresolved questions.

Link research, prototype, grilling and implementation tickets
as sub-issues using the corresponding wayfinder labels.

Select the first open, unassigned child without open blockers.
Claim it by assigning yourself.

Record findings before closing the child and update the
parent's decisions with a summary and link.
