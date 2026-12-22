// One parent entry and at most one child save, both targeting the same record.
// The store atomically replaces a record. Only history fields are modeled.
module history {
  type Record = { owner: str, sibling: str }
  pure val prior = { owner: "old", sibling: "S22" }
  pure val updated = { owner: "new", sibling: "S22" }
  var saved: Record
  var phase: str
  var childPhase: str

  action init = all { saved' = prior, phase' = "pre", childPhase' = "" }
  action begin = all {
    phase == "pre", saved' = saved, childPhase' = "",
    nondet outcome = Set("pending", "veto").oneOf()
    phase' = outcome
  }
  // A failed final write leaves the previous record recoverable even
  // though the live machine has moved. No implicit rollback or retry.
  action settle(publish: bool): bool = all {
    phase == "pending",
    childPhase' = childPhase,
    nondet result = Set("success", "abort", "cancel", "writeFailure").oneOf()
    all {
      phase' = result,
      saved' = if (result == "success" and publish) updated else saved
    }
  }
  action child(value: Record): bool = all {
    childPhase == "", or { phase == "pending", phase == "success" },
    childPhase' = phase, phase' = phase, saved' = value
  }
  val established = if (phase == "success") updated else prior
  val safe = saved == established
  val before = phase == "pending" and childPhase == "pending"
  val after = phase == "success" and childPhase == "success"
  val failed = phase == "abort" and childPhase == "pending"
  val cancelled = phase == "cancel" and childPhase == "pending"
  val rejected = phase == "veto"
  val unsaved = phase == "writeFailure"

  action step = any { begin, child(established), settle(true) }
  action leakStep = any { begin, child(updated), settle(true) }
  action staleStep = any { begin, child(established), settle(childPhase == "") }
  action eraseStep = any { begin, child({ ...established, sibling: "" }), settle(true) }
}
