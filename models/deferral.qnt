// Dispatch of an accepted event when the machine changes state while the event waits (#78).
//
// Contract:
//   UML 2.5.1, 14.2.3 "Deferred Events": a deferred event stays in the pool until a
//   configuration no longer defers it.
//   GLOSSARY, Deferral precedence: acceptance by a parallel region takes precedence over
//   deferral in a peer, leaving no deferred copy for later replay.
//
// Three designs share the same receipt, queue and recall steps:
//   step       regions share the outcome of one occurrence (proposed)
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
  //   cancelled: copy removed because a peer acted on its own acceptance.
  type Copy = {
    status: str,
    recallItems: int,   // recall items that wait in the queue of the region
    acts: int,          // times the effect ran in this region
    viaRecall: bool,    // the effect came from the defer list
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
    { status: "acted", acts: c.acts + 1, viaRecall: true, recallItems: c.recallItems - 1 }

  // A held copy may act only when every peer is finished with its own acceptance and none acted
  // on it. Both facts are final once true, so reading them needs no lock across regions.
  def peersYield(r: Region, o: Occ): bool = peers(r).forall(p => {
    val c = copies.get((p, o))
    and {
      not(FRESH.contains(c.status)),
      not(c.status == "acted" and not(c.viaRecall)),
    }
  })

  action init = {
    nondet start = REGIONS.setOfMaps(CONFS).oneOf()
    all {
      conf' = start,
      copies' = tuples(REGIONS, OCCS).mapBy(_ =>
        { status: "unseen", recallItems: 0, acts: 0, viaRecall: false }),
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
  action receive(r: Region, o: Occ): bool = all {
    copies.get((r, o)).status == "unseen",
    copies' = copies.setBy((r, o), c => withStatus(c,
      if (conf.get(r) == "handles") "accepted"
      else if (conf.get(r) == "defers") "held"
      else "denied")),
    conf' = conf,
  }

  // The executor checks the state again when it queues the event.
  action enqueue(r: Region, o: Occ): bool = all {
    copies.get((r, o)).status == "accepted",
    copies' = copies.setBy((r, o), c => withStatus(c,
      if (conf.get(r) == "ignores") "discarded" else "queued")),
    conf' = conf,
  }

  action dispatch(r: Region, o: Occ, whenDeferring: str): bool = all {
    idle(r),
    copies.get((r, o)).status == "queued",
    copies' = copies.setBy((r, o), c => withStatus(c,
      if (conf.get(r) == "handles") "running"
      else if (conf.get(r) == "defers") whenDeferring
      else "discarded")),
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

  action common(r: Region, o: Occ, c: Conf): bool = any {
    move(r, c),
    receive(r, o),
    enqueue(r, o),
    recall(r, o),
  }

  action step = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c), dispatch(r, o, "held"), finish(r, o, true), dispatchRecalled(r, o, true) }
  }

  action localStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c), dispatch(r, o, "held"), finish(r, o, false), dispatchRecalled(r, o, false) }
  }

  action todayStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c), dispatch(r, o, "dropped"), finish(r, o, false), dispatchRecalled(r, o, false) }
  }

  action unclaimedStep = {
    nondet r = REGIONS.oneOf()
    nondet o = OCCS.oneOf()
    nondet c = CONFS.oneOf()
    any { common(r, o, c), dispatch(r, o, "held"), finish(r, o, true), dispatchUnclaimed(r, o) }
  }

  // --- Safety ---

  // An occurrence takes effect at most once in each region.
  val actsAtMostOnce = copies.keys().forall(k => copies.get(k).acts <= 1)

  def open(o: Occ): bool = REGIONS.exists(r =>
    FRESH.contains(copies.get((r, o)).status) or copies.get((r, o)).status == "held")
  def actedSomewhere(o: Occ): bool = REGIONS.exists(r => copies.get((r, o)).acts > 0)

  // A deferring region never gives up an occurrence that nobody acted on.
  val noLossWhileDeferring = OCCS.forall(o => or {
    open(o),
    actedSomewhere(o),
    REGIONS.forall(r => not(Set("dropped", "cancelled").contains(copies.get((r, o)).status))),
  })

  // A deferred copy never acts when a peer acted on its own acceptance, before or after it.
  val noReplayAfterPeerAcceptance = OCCS.forall(o => not(and {
    REGIONS.exists(r => copies.get((r, o)).acts > 0 and copies.get((r, o)).viaRecall),
    REGIONS.exists(r => copies.get((r, o)).acts > 0 and not(copies.get((r, o)).viaRecall)),
  }))

  // --- Witnesses ---

  // Both occurrences act from the defer list.
  val bothRecalled = OCCS.forall(o => REGIONS.exists(r =>
    copies.get((r, o)).acts > 0 and copies.get((r, o)).viaRecall))
  val recalledActs = OCCS.exists(o => REGIONS.exists(r =>
    copies.get((r, o)).acts > 0 and copies.get((r, o)).viaRecall))
  val peerCancelsCopy = OCCS.exists(o => REGIONS.exists(r =>
    copies.get((r, o)).status == "cancelled"))
  // Each region may answer the same occurrence once.
  val bothRegionsAct = OCCS.exists(o => REGIONS.forall(r => copies.get((r, o)).acts > 0))

  // --- Inductive invariant for step: carries the three safety properties to every depth ---

  pure val STATUSES: Set[str] = Set("unseen", "accepted", "queued", "running", "acted",
    "held", "discarded", "denied", "cancelled")
  pure val COPIES: Set[Copy] =
    tuples(STATUSES, 0.to(MAX_RECALL_ITEMS), Set(0, 1), Set(false, true)).map(t =>
      { status: t._1, recallItems: t._2, acts: t._3, viaRecall: t._4 })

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
        c.status == "cancelled" implies peers(r).exists(p =>
          copies.get((p, o)).status == "acted" and not(copies.get((p, o)).viaRecall)),
        c.viaRecall implies peersYield(r, o),
      }
    })),
  }
}
