// Dispatch of an accepted event when the machine changes state while the event waits (#78).
//
// Contract:
//   UML 2.5.1, 14.2.3 "Deferred Events": a deferred event stays in the pool until a
//   configuration no longer defers it.
//   GLOSSARY, Deferral precedence: acceptance by a parallel region takes precedence over
//   deferral in a peer, leaving no deferred copy for later replay.
//
// A region that defers on receipt gives way to any peer that accepts. A region that accepted and
// then kept the event at dispatch gives way only to a peer that acted on its own acceptance.
//
// The designs share the same receipt, queue and recall steps:
//   step       regions share the outcome of one occurrence (proposed)
//   lateStep   the same rule, but copies are not removed at once
//   localStep  the region keeps the event and asks nobody (the obvious repair)
//   todayStep  the region drops the event (behaviour at b7a03543)
module deferral {
  type Region = int
  type Occ = int
  // DEFERS keeps the event, HANDLES has a transition for it, IGNORES has neither.
  type Conf = str

  // One occurrence as one region sees it.
  //   unseen -> accepted -> queued -> running -> acted
  //   held: in the defer list.  dropped: discarded in a deferring state.
  //   cancelled: copy removed because a peer took the occurrence over.
  type Copy = {
    status: str,
    recallItems: int,   // recall items that wait in the queue of the region
    acts: int,          // times the effect ran in this region
    viaRecall: bool,    // the effect came from the defer list
    accepted: bool,     // the region accepted it on receipt
    owed: bool,         // the region met it in a deferring state, whatever the design then did
  }

  pure val REGIONS: Set[Region] = Set(1, 2)
  // Two occurrences with equal payloads. Only their identity separates them.
  pure val OCCS: Set[Occ] = Set(1, 2)
  pure val CONFS: Set[Conf] = Set("defers", "handles", "ignores")
  pure val FRESH: Set[str] = Set("unseen", "accepted", "queued", "running")
  pure val MAX_RECALL_ITEMS = 2

  var conf: Region -> Conf
  var copies: (Region, Occ) -> Copy

  pure def peers(r: Region): Set[Region] = REGIONS.exclude(Set(r))
  pure def withStatus(c: Copy, s: str): Copy = { ...c, status: s }
  pure def actFresh(c: Copy): Copy = { ...c, status: "acted", acts: c.acts + 1 }
  pure def actRecalled(c: Copy): Copy =
    { ...c, status: "acted", acts: c.acts + 1, viaRecall: true, recallItems: c.recallItems - 1 }

  def actedFresh(r: Region, o: Occ): bool =
    copies.get((r, o)).status == "acted" and not(copies.get((r, o)).viaRecall)

  // A peer acted on its own acceptance, or it accepted what this region only deferred.
  def takenOver(r: Region, o: Occ): bool = peers(r).exists(p => or {
    actedFresh(p, o),
    copies.get((p, o)).accepted and not(copies.get((r, o)).accepted),
  })

  // A held copy may act only when every peer is finished with its own acceptance and none took
  // over. Both facts are final once true, so reading them needs no lock across regions.
  def peersYield(r: Region, o: Occ): bool = and {
    peers(r).forall(p => not(FRESH.contains(copies.get((p, o)).status))),
    not(takenOver(r, o)),
  }

  action init = {
    nondet start = REGIONS.setOfMaps(CONFS).oneOf()
    all {
      conf' = start,
      copies' = tuples(REGIONS, OCCS).mapBy(_ =>
        { status: "unseen", recallItems: 0, acts: 0, viaRecall: false, accepted: false, owed: false }),
    }
  }

  // A region handles one queue item at a time, so its state cannot change while it runs one.
  def idle(r: Region): bool = OCCS.forall(o => copies.get((r, o)).status != "running")

  // Any other event moves the region.
  action move(r: Region, c: Conf): bool = all {
    idle(r),
    conf.get(r) != c,
    conf' = conf.set(r, c),
    copies' = copies,
  }

  // The region decides ACCEPTED, DEFERRED or DENIED. Regions decide at different times.
  // With cancel, acceptance and deferral of one occurrence never leave a deferred copy.
  action receive(r: Region, o: Occ, cancel: bool): bool = {
    val here = conf.get(r)
    all {
      copies.get((r, o)).status == "unseen",
      copies' = copies.keys().mapBy(k => {
        val c = copies.get(k)
        if (k == (r, o)) { ...c,
          status:
            if (here == "handles") "accepted"
            else if (here == "ignores") "denied"
            else if (cancel and takenOver(r, o)) "cancelled"
            else "held",
          accepted: here == "handles",
          owed: here == "defers",
        }
        else if (cancel and here == "handles" and k._2 == o and c.status == "held" and not(c.accepted))
          withStatus(c, "cancelled")
        else c
      }),
      conf' = conf,
    }
  }

  // The executor checks the state again when it queues the event.
  action enqueue(r: Region, o: Occ): bool = all {
    copies.get((r, o)).status == "accepted",
    copies' = copies.setBy((r, o), c => withStatus(c,
      if (conf.get(r) == "ignores") "discarded" else "queued")),
    conf' = conf,
  }

  action dispatch(r: Region, o: Occ, whenDeferring: str, cancel: bool): bool = all {
    idle(r),
    copies.get((r, o)).status == "queued",
    copies' = copies.setBy((r, o), c => { ...c,
      status:
        if (conf.get(r) == "handles") "running"
        else if (conf.get(r) == "ignores") "discarded"
        else if (cancel and takenOver(r, o)) "cancelled"
        else whenDeferring,
      owed: conf.get(r) == "defers",
    }),
    conf' = conf,
  }

  // The effect runs and its result becomes visible. The proposed design then cancels peer copies.
  action finish(r: Region, o: Occ, cancelPeers: bool): bool = all {
    copies.get((r, o)).status == "running",
    copies' = copies.keys().mapBy(k =>
      if (k == (r, o)) actFresh(copies.get(k))
      else if (cancelPeers and k._2 == o and copies.get(k).status == "held")
        withStatus(copies.get(k), "cancelled")
      else copies.get(k)),
    conf' = conf,
  }

  // Every accepted event queues the whole defer list again, so items can repeat.
  action recall(r: Region, o: Occ): bool = all {
    copies.get((r, o)).status == "held",
    copies.get((r, o)).recallItems < MAX_RECALL_ITEMS,
    copies' = copies.setBy((r, o), c => { ...c, recallItems: c.recallItems + 1 }),
    conf' = conf,
  }

  action dispatchRecalled(r: Region, o: Occ, asksPeers: bool): bool = all {
    idle(r),
    copies.get((r, o)).recallItems > 0,
    copies' = copies.setBy((r, o), c =>
      if (c.status == "held" and conf.get(r) == "handles" and (not(asksPeers) or peersYield(r, o)))
        actRecalled(c)
      else { ...c, recallItems: c.recallItems - 1 }),
    conf' = conf,
  }

  // Negative control: act without claiming the event from the defer list (before #41).
  action dispatchUnclaimed(r: Region, o: Occ): bool = all {
    idle(r),
    copies.get((r, o)).recallItems > 0,
    conf.get(r) == "handles",
    copies' = copies.setBy((r, o), c => actRecalled(c)),
    conf' = conf,
  }

  action common(r: Region, o: Occ, c: Conf, cancel: bool): bool = any {
    move(r, c),
    receive(r, o, cancel),
    enqueue(r, o),
    recall(r, o),
  }

  action step = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c, true), dispatch(r, o, "held", true), finish(r, o, true), dispatchRecalled(r, o, true) }
  }

  // Removal is not atomic across regions: a stale copy can stay, but it must not act.
  action lateStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c, false), dispatch(r, o, "held", false), finish(r, o, false), dispatchRecalled(r, o, true) }
  }

  action localStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c, true), dispatch(r, o, "held", false), finish(r, o, false), dispatchRecalled(r, o, false) }
  }

  action todayStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c, true), dispatch(r, o, "dropped", false), finish(r, o, false), dispatchRecalled(r, o, false) }
  }

  action unclaimedStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c, true), dispatch(r, o, "held", true), finish(r, o, true), dispatchUnclaimed(r, o) }
  }

  // --- Safety ---

  // An occurrence takes effect at most once in each region.
  val actsAtMostOnce = copies.keys().forall(k => copies.get(k).acts <= 1)

  // A region that met an occurrence in a deferring state keeps it until it acts or a peer takes over.
  val keptUntilResolved = copies.keys().forall(k => copies.get(k).owed implies or {
    copies.get(k).status == "held",
    copies.get(k).acts > 0,
    copies.get(k).status == "cancelled" and takenOver(k._1, k._2),
  })

  // A deferred copy never acts when a peer took the occurrence over, before or after it.
  val noReplayAfterPeerAcceptance = copies.keys().forall(k =>
    copies.get(k).viaRecall implies not(takenOver(k._1, k._2)))

  // Acceptance leaves no deferred copy behind. lateStep does not promise this.
  val noCopyAfterPeerAcceptance = copies.keys().forall(k =>
    copies.get(k).status == "held" implies not(takenOver(k._1, k._2)))

  // --- Witnesses ---

  // Both occurrences act from the defer list.
  val bothRecalled = OCCS.forall(o => REGIONS.exists(r =>
    copies.get((r, o)).acts > 0 and copies.get((r, o)).viaRecall))
  val recalledActs = OCCS.exists(o => REGIONS.exists(r =>
    copies.get((r, o)).acts > 0 and copies.get((r, o)).viaRecall))
  val peerCancelsCopy = OCCS.exists(o => REGIONS.exists(r =>
    copies.get((r, o)).status == "cancelled"))
  // Two regions that both kept the occurrence each answer it once.
  val bothRegionsRecall = OCCS.exists(o => REGIONS.forall(r => copies.get((r, o)).viaRecall))
  // Each region may answer the same occurrence once.
  val bothRegionsAct = OCCS.exists(o => REGIONS.forall(r => copies.get((r, o)).acts > 0))

  // --- Inductive invariant for step: carries the four safety properties to every depth ---

  pure val STATUSES: Set[str] = Set("unseen", "accepted", "queued", "running", "acted",
    "held", "discarded", "denied", "cancelled")
  pure val COPIES: Set[Copy] =
    tuples(STATUSES, 0.to(MAX_RECALL_ITEMS), Set(0, 1), Set(false, true), Set(false, true), Set(false, true)).map(t =>
      { status: t._1, recallItems: t._2, acts: t._3, viaRecall: t._4, accepted: t._5, owed: t._6 })

  val typeOK = and {
    conf.in(REGIONS.setOfMaps(CONFS)),
    copies.in(tuples(REGIONS, OCCS).setOfMaps(COPIES)),
  }

  val inductive = and {
    typeOK,
    REGIONS.forall(r => OCCS.forall(o => {
      val c = copies.get((r, o))
      and {
        c.acts == 1 iff c.status == "acted",
        c.viaRecall implies c.status == "acted",
        c.recallItems > 0 implies not(FRESH.contains(c.status)),
        c.status == "unseen" implies not(c.accepted),
        Set("accepted", "queued", "running").contains(c.status) implies c.accepted,
        actedFresh(r, o) implies c.accepted,
        c.owed iff or { Set("held", "cancelled").contains(c.status), c.viaRecall },
        c.status == "cancelled" implies takenOver(r, o),
        c.status == "held" implies not(takenOver(r, o)),
        c.viaRecall implies peersYield(r, o),
      }
    })),
  }
}
