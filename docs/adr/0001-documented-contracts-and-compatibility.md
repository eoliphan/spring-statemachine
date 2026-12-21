# Resolve semantic conflicts against UML and Spring contracts

We use [UML 2.5.1, chapter 14](https://www.omg.org/spec/UML/2.5.1) as the semantic baseline for supported state machine concepts, with room for documented Spring extensions and deliberate deviations. This does not imply full UML conformance. [SCXML](https://www.w3.org/TR/scxml/) provides a supplementary reference where comparison helps clarify a question.

## Resolving conflicts

A credible contradiction from any one source warrants investigation. Compare the applicable specification, Spring's public API and reference guide, implementation, tests, formal models, engineering review and evidence from existing applications. Even agreement between the API documentation and guide can conceal a shared mistake.

Check project notes, commit history, regression tests and upstream discussions for evidence of intent. Distinguish a documented exception from a side effect of a narrower fix. Where the evidence runs out, leave the rationale open.

Identify the disputed behavior and check the assumptions behind each account. A counterexample can expose a flaw in the proposed contract, the model or the implementation. Reproduce the behavior in the implementation before calling it a confirmed implementation defect. Assess compatibility separately when deciding whether and how to change behavior.

## Consequences

For example, a manual stop alone does not establish [completion](../../GLOSSARY.md#lifecycle-and-state). A caller may still need to inspect or persist the last known state after stopping. Any correction to completion reporting must preserve that ability, including during an ordinary restart until a replacement state becomes visible.

The [reference guide](../src/reference/asciidoc/appendix-concepts.adoc) says a machine completes when all its directly owned regions complete. A machine that still reports itself incomplete at that point is a potential defect. Before changing that behavior, distinguish the reported result from automatic stopping, which could change when callers receive stop notifications or release resources.
