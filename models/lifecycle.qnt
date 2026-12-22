// One acquisition, one store, and a linear automatic chain from 2 through 4.
// Position 0 denotes absence. Position 1 is fresh initialization.
module lifecycle {
  type Machine = { original: int, saved: int, active: int, phase: str, failures: int, writes: int, actions: int }
  var m: Machine
  var ticks: int

  action init = {
    nondet saved = Set(0, 2).oneOf()
    all {
      ticks' = 0,
      m' = { original: saved, saved: saved, active: 0, phase: "read", failures: 0, writes: 0, actions: 0 }
    }
  }

  action readStore = all {
    m.phase == "read",
    m' = { ...m, active: m.saved, phase: "ready" }
  }

  val ready = m.phase == "ready"
  action failRead = all {
    m.phase == "read", m.failures == 0,
    m' = { ...m, failures: 1 }
  }
  val retried = m.failures == 1 and ready
  pure def started(s: Machine): Machine =
    if (s.active == 0)
      { ...s, phase: "done", active: 1, saved: 1, writes: s.writes + 1 }
    else { ...s, phase: "chain" }

  action start = all { ready, m' = started(m) }
  val fresh = m.phase == "done" and m.active == 1
  val restored = m.phase == "chain" and m.active == 2
  // Only the first edge has a counted action, as in the #6 regression.
  pure def advance(s: Machine, source: int): Machine = {
    val target = source + 1
    { ...s, active: target, phase: if (target == 4) "done" else "chain",
      actions: s.actions + (if (source == 2) 1 else 0) }
  }

  action fire = all { m.phase == "chain", m' = advance(m, m.active) }
  val finished = m.phase == "done" and m.active == 4
  val intermediate = m.active == 3

  val protectedRecord = m.original == 0 or (m.saved == m.original and m.writes == 0)
  val once = m.actions <= 1
  val terminal = m.phase != "done" or
    (if (m.original == 0) fresh and m.writes == 1 else finished and m.actions == 1)
  // One failed read, one successful read, startup, and two edges at most.
  val withinBound = ticks < 5 or m.phase == "done"
  val safe = protectedRecord and once and terminal and withinBound

  // Negative controls. Start with no state before the read (#2), or
  // select an edge by the stopped position instead of the active one (#6).
  action earlyStart = all { m.phase == "read", m' = started(m) }
  action staleFire = all { m.phase == "chain", m' = advance(m, m.saved) }
  action overwriteStep = all { ticks' = ticks + 1, any { readStore, failRead, earlyStart, start, fire } }
  action repeatStep = all { ticks' = ticks + 1, any { readStore, failRead, start, staleFire } }

  action step = all { ticks' = ticks + 1, any { readStore, failRead, start, fire } }
}
