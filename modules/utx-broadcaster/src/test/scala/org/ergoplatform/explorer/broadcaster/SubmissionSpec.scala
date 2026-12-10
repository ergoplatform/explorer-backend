package org.ergoplatform.explorer.broadcaster

import cats.effect.IO
import io.circe.Json
import org.ergoplatform.explorer.services.SubmissionOutcome._
import org.http4s.Status
import org.scalatest.funsuite.AnyFunSuite

class SubmissionSpec extends AnyFunSuite {
  val id = "a" * 64
  def peer(status: Status, body: Json = Json.Null, invalid: Boolean = false) =
    fromPeer(status, body, id, invalid)

  test("all server errors retain the entry") {
    assert(combine(List(peer(Status.BadGateway), peer(Status.ServiceUnavailable))) == RetryableFailure)
  }
  test("transport timeouts retain the entry") {
    assert(observe[IO](IO.raiseError(new java.net.SocketTimeoutException)).unsafeRunSync() == RetryableFailure)
  }
  test("a returned transaction ID wins over other responses, in either order") {
    val accepted = peer(Status.Ok, Json.fromString(id))
    for (other <- List(RetryableFailure, TerminalRejected)) {
      assert(combine(List(other, accepted)) == Accepted)
      assert(combine(List(accepted, other)) == Accepted)
    }
    assert(peer(Status.Ok, Json.fromString("other")) == RetryableFailure)
  }
  test("only unanimous bad requests for a locally invalid shape are terminal") {
    val terminal = peer(Status.BadRequest, invalid = true)
    assert(combine(List(terminal, terminal)) == TerminalRejected)
    assert(combine(List(terminal, RetryableFailure)) == RetryableFailure)
    assert(peer(Status.BadRequest) == RetryableFailure)
    assert(peer(Status.TooManyRequests, invalid = true) == RetryableFailure)
  }
  test("retry retains the entry and backs off, terminal outcomes acknowledge once") {
    var acknowledgements = 0
    def finish(result: org.ergoplatform.explorer.services.SubmissionOutcome) =
      UtxBroadcaster.finish[IO](result, IO { acknowledgements += 1 }).unsafeRunSync()
    assert(finish(RetryableFailure) && acknowledgements == 0)
    assert((1 to 5).scanLeft(1)((n, _) => UtxBroadcaster.nextDelay(n, true)) == Seq(1,2,4,8,8,8))
    assert(!finish(TerminalRejected) && !finish(Accepted) && acknowledgements == 2)
    assert(UtxBroadcaster.nextDelay(8, false) == 1)
  }
}
