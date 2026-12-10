package org.ergoplatform.explorer.broadcaster

import cats.effect.{Concurrent, Sync, Timer}
import cats.syntax.applicativeError._
import cats.syntax.flatMap._
import cats.syntax.functor._
import dev.profunktor.redis4cats.RedisCommands
import fs2.Stream
import io.chrisdavenport.log4cats.Logger
import io.chrisdavenport.log4cats.slf4j.Slf4jLogger
import org.ergoplatform.explorer.services.SubmissionOutcome
import org.ergoplatform.explorer.cache.repositories.ErgoLikeTransactionRepo
import org.ergoplatform.explorer.services.ErgoNetwork
import org.ergoplatform.explorer.settings.UtxBroadcasterSettings

/** Broadcasts new transactions to the network.
  */
final class UtxBroadcaster[F[_]: Timer: Sync: Logger](
  settings: UtxBroadcasterSettings,
  network: ErgoNetwork[F],
  repo: ErgoLikeTransactionRepo[F, Stream]
) {

  private val log = Logger[F]

  def run: Stream[F, Unit] = {
    def loop(delayTicks: Int): Stream[F, Unit] =
      Stream.eval(Timer[F].sleep(settings.tickInterval * delayTicks)) >>
        Stream.eval(broadcastPool.handleErrorWith { err =>
          log.error(err)("Unable to finish broadcasting queue").as(true)
        }).flatMap { retry =>
          Stream.emit(()) ++ loop(UtxBroadcaster.nextDelay(delayTicks, retry))
        }
    loop(1)
  }

  private def broadcastPool: F[Boolean] =
    repo.getAll.evalMap { tx =>
      network.submitTransaction(tx).flatMap { outcome =>
        log.info(s"Transaction ${tx.id}: $outcome") >>
          UtxBroadcaster.finish(outcome, repo.delete(tx.id))
      }
    }.compile.fold(false)(_ || _)
}

object UtxBroadcaster {
  private[broadcaster] def nextDelay(previous: Int, retry: Boolean): Int =
    if (retry) math.min(8, previous * 2) else 1

  private[broadcaster] def finish[F[_]: Sync](outcome: SubmissionOutcome, acknowledge: => F[Unit]): F[Boolean] =
    outcome match {
      case SubmissionOutcome.RetryableFailure => Sync[F].pure(true)
      case _ => acknowledge.as(false)
    }


  def apply[F[_]: Timer: Concurrent](
    settings: UtxBroadcasterSettings,
    network: ErgoNetwork[F],
    redis: RedisCommands[F, String, String]
  ): F[UtxBroadcaster[F]] =
    Slf4jLogger.create.flatMap { implicit logger =>
      ErgoLikeTransactionRepo[F](settings.utxCache, redis)
        .map(new UtxBroadcaster(settings, network, _))
    }
}
