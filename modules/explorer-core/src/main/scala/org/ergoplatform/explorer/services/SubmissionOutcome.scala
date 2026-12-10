package org.ergoplatform.explorer.services

import cats.MonadError
import cats.syntax.all._
import io.circe.Json
import org.http4s.Status

sealed trait SubmissionOutcome
object SubmissionOutcome {
  case object Accepted extends SubmissionOutcome
  case object TerminalRejected extends SubmissionOutcome
  case object RetryableFailure extends SubmissionOutcome

  def fromPeer(status: Status, body: Json, expectedId: String, structurallyInvalid: Boolean): SubmissionOutcome =
    if (status.isSuccess && body.asString.contains(expectedId)) Accepted
    else if (status == Status.BadRequest && structurallyInvalid) TerminalRejected
    else RetryableFailure

  def observe[F[_]](request: F[SubmissionOutcome])(implicit F: MonadError[F, Throwable]): F[SubmissionOutcome] =
    request.handleError(_ => RetryableFailure)

  def combine(peers: List[SubmissionOutcome]): SubmissionOutcome =
    if (peers.contains(Accepted)) Accepted
    else if (peers.nonEmpty && peers.forall(_ == TerminalRejected)) TerminalRejected
    else RetryableFailure
}
