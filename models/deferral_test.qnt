// Exact schedules for deferral.qnt. Each one is short enough to replay in Java.
module deferral_test {
  import deferral.* from "./deferral"

  // Both regions start in a state that handles the event.
  action bothHandle = all {
    conf' = REGIONS.mapBy(_ => "handles"),
    copies' = tuples(REGIONS, OCCS).mapBy(_ =>
      { status: "unseen", recallItems: 0, acts: 0, viaRecall: false }),
  }

  // Both regions accept, then region 1 enters a deferring state before dispatch.
  run accepted =
    bothHandle
      .then(receive(1, 1)).then(enqueue(1, 1))
      .then(receive(2, 1)).then(enqueue(2, 1))
      .then(move(1, "defers"))

  // Today: the peer enters a state that ignores the event, and nobody acts on it.
  run todayLosesTheEventTest =
    accepted
      .then(dispatch(1, 1, "dropped"))
      .then(move(2, "ignores")).then(dispatch(2, 1, "dropped"))
      .expect(not(noLossWhileDeferring))

  // The obvious repair adds a second effect: the peer acts, then region 1 replays its copy.
  run localRepairReplaysAfterPeerTest =
    accepted
      .then(dispatch(1, 1, "held"))
      .then(dispatch(2, 1, "held")).then(finish(2, 1, false))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, false))
      .expect(not(noReplayAfterPeerAcceptance))

  // Proposed: the copy is cancelled when the peer acts.
  run sharedOutcomeCancelsCopyTest =
    accepted
      .then(dispatch(1, 1, "held"))
      .then(dispatch(2, 1, "held")).then(finish(2, 1, true))
      .expect(copies.get((1, 1)).status == "cancelled" and noReplayAfterPeerAcceptance)

  // Proposed: a recall while the peer still runs does nothing yet.
  run recallWaitsForPeerTest =
    accepted
      .then(dispatch(1, 1, "held")).then(dispatch(2, 1, "held"))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).status == "held" and copies.get((1, 1)).acts == 0)

  // Proposed: if the peer discards the event, the copy acts once.
  run copyActsWhenPeerDiscardsTest =
    accepted
      .then(dispatch(1, 1, "held"))
      .then(move(2, "ignores")).then(dispatch(2, 1, "held"))
      .then(move(1, "handles")).then(recall(1, 1)).then(dispatchRecalled(1, 1, true))
      .expect(copies.get((1, 1)).acts == 1 and noLossWhileDeferring)
}
