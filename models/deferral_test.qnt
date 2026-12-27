// Exact schedules for deferral.qnt. Each one is short enough to replay in Java.
module deferral_test {
  import deferral.* from "./deferral"

  // Both regions start in a state that handles the event.
  action bothHandle = all {
    conf' = REGIONS.mapBy(_ => "handles"),
    copies' = tuples(REGIONS, OCCS).mapBy(_ =>
      { status: "unseen", recallItems: 0, acts: 0, viaRecall: false, accepted: false, owed: false }),
  }

  // Both regions accept, then region 1 enters a deferring state before dispatch.
  run accepted =
    bothHandle
      .then(receive(1, 1, true)).then(enqueue(1, 1))
      .then(receive(2, 1, true)).then(enqueue(2, 1))
      .then(move(1, "defers"))

  // Today: the peer enters a state that ignores the event, and nobody acts on it.
  run todayLosesTheEventTest =
    accepted
      .then(dispatch(1, 1, "dropped", false))
      .then(move(2, "ignores")).then(dispatch(2, 1, "dropped", false))
      .expect(not(keptUntilResolved))

  // The obvious repair adds a second effect: the peer acts, then region 1 replays its copy.
  run localRepairReplaysAfterPeerTest =
    accepted
      .then(dispatch(1, 1, "held", false))
      .then(dispatch(2, 1, "held", false)).then(finish(2, 1, false))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, false))
      .expect(not(noReplayAfterPeerAcceptance))

  // Proposed: the copy is cancelled when the peer acts.
  run sharedOutcomeCancelsCopyTest =
    accepted
      .then(dispatch(1, 1, "held", true))
      .then(dispatch(2, 1, "held", true)).then(finish(2, 1, true))
      .expect(copies.get((1, 1)).status == "cancelled" and noReplayAfterPeerAcceptance)

  // Proposed: a recall while the peer still runs does nothing yet.
  run recallWaitsForPeerTest =
    accepted
      .then(dispatch(1, 1, "held", true)).then(dispatch(2, 1, "held", true))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).status == "held" and copies.get((1, 1)).acts == 0)
      .then(finish(2, 1, true))
      .expect(copies.get((1, 1)).status == "cancelled")

  // Proposed: a blocked recall does not use up the copy. A later recall acts.
  run recallSucceedsAfterBlockedAttemptTest =
    accepted
      .then(dispatch(1, 1, "held", true))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).status == "held")
      .then(move(2, "ignores")).then(dispatch(2, 1, "held", true))
      .then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).acts == 1)

  // Proposed: the peer acts before region 1 dispatches, so region 1 keeps no copy.
  run peerActsBeforeDispatchTest =
    accepted
      .then(dispatch(2, 1, "held", true)).then(finish(2, 1, true))
      .then(dispatch(1, 1, "held", true))
      .expect(copies.get((1, 1)).status == "cancelled")

  // Glossary: region 1 only defers, so acceptance by region 2 removes its copy.
  // It stays removed when region 2 later discards the event.
  run acceptanceRemovesDeferredPeerCopyTest =
    bothHandle
      .then(move(1, "defers")).then(receive(1, 1, true))
      .expect(copies.get((1, 1)).status == "held")
      .then(receive(2, 1, true)).then(enqueue(2, 1))
      .expect(copies.get((1, 1)).status == "cancelled")
      .then(move(2, "ignores")).then(dispatch(2, 1, "held", true))
      .expect(copies.get((1, 1)).acts == 0 and keptUntilResolved)

  // Proposed: both regions keep the event, and each answers it once.
  run bothKeepAndBothActTest =
    accepted
      .then(dispatch(1, 1, "held", true))
      .then(move(2, "defers")).then(dispatch(2, 1, "held", true))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .then(move(2, "handles")).then(recall(2, 1)).then(dispatchRecalled(2, 1, true))
      .expect(REGIONS.forall(r => copies.get((r, 1)).acts == 1))

  // Proposed: if the peer discards the event, the copy acts once.
  run copyActsWhenPeerDiscardsTest =
    accepted
      .then(dispatch(1, 1, "held", true))
      .then(move(2, "ignores")).then(dispatch(2, 1, "held", true))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).acts == 1 and keptUntilResolved)
}
