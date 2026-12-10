package org.ergoplatform.explorer.broadcaster

import cats.data.NonEmptyList
import cats.effect.{Clock, IO, Timer}
import eu.timepit.refined.refineV
import eu.timepit.refined.string.Url
import fs2.Stream
import io.chrisdavenport.log4cats.slf4j.Slf4jLogger
import io.circe.parser.parse
import io.estatico.newtype.ops._
import org.ergoplatform.ErgoLikeTransaction
import org.ergoplatform.explorer.Err.RequestProcessingErr.NetworkErr.InvalidTransaction
import org.ergoplatform.explorer.cache.repositories.ErgoLikeTransactionRepo
import org.ergoplatform.explorer.protocol.ergoInstances.ergoLikeTransactionDecoder
import org.ergoplatform.explorer.protocol.models.{ApiFullBlock, ApiNodeInfo, ApiTransaction}
import org.ergoplatform.explorer.services.ErgoNetwork
import org.ergoplatform.explorer.settings._
import org.ergoplatform.explorer.{BlockId, UrlString}
import org.scalatest.funsuite.AnyFunSuite

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._

class BroadcasterLeaseSpec extends AnyFunSuite {

  private implicit val timer: Timer[IO] = new Timer[IO] {
    val clock: Clock[IO]                     = IO.timer(global).clock
    def sleep(duration: FiniteDuration): IO[Unit] = IO.unit
  }

  private val sampleTx: ErgoLikeTransaction = {
    val raw = """{"inputs":[],"dataInputs":[],"outputs":[]}"""
    ergoLikeTransactionDecoder.decodeJson(parse(raw).right.get).right.get
  }

  private val settings: UtxBroadcasterSettings = {
    val peer = refineV[Url].unsafeFrom("http://fixture.test").coerce[UrlString]
    UtxBroadcasterSettings(
      NetworkSettings(NonEmptyList.one(peer), 100),
      15.seconds,
      RedisSettings("redis://localhost:6379"),
      UtxCacheSettings(5.minutes)
    )
  }

  private def stubNetwork(onSubmit: ErgoLikeTransaction => IO[Unit]): ErgoNetwork[IO] =
    new ErgoNetwork[IO] {
      def getBestHeight: IO[Int]                                 = ???
      def getNodeInfo: IO[ApiNodeInfo]                           = ???
      def getBlockIdsAtHeight(height: Int): IO[List[BlockId]]    = ???
      def getFullBlockById(id: BlockId): IO[Option[ApiFullBlock]] = ???
      def getUnconfirmedTransactions: IO[List[ApiTransaction]]   = ???
      def submitTransaction(tx: ErgoLikeTransaction): IO[Unit]   = onSubmit(tx)
    }

  private final class SingleItemLeaseRepo(tx: ErgoLikeTransaction) extends ErgoLikeTransactionRepo[IO, Stream] {
    var present: Boolean = true
    var leased: Boolean  = false
    var acks: Int        = 0
    var releases: Int    = 0

    def put(t: ErgoLikeTransaction): IO[Unit] = IO { present = true; leased = false }

    def claims: Stream[IO, ErgoLikeTransactionRepo.Claim[IO]] =
      Stream.eval(IO {
        if (present && !leased) {
          leased = true
          Some(
            ErgoLikeTransactionRepo.Claim[IO](
              tx,
              acknowledge = IO { if (leased) { acks += 1; present = false; leased = false } },
              release = IO { if (leased) { releases += 1; leased = false } }
            )
          )
        } else None
      }).unNone

    def count: IO[Int] = IO(if (present) 1 else 0)
  }

  test("releases lease on unexpected failure so the next poll can reclaim and acknowledge") {
    implicit val log = Slf4jLogger.create[IO].unsafeRunSync()
    val repo         = new SingleItemLeaseRepo(sampleTx)
    var attempts     = 0
    val network = stubNetwork { _ =>
      IO { attempts += 1 }.flatMap { _ =>
        if (attempts == 1) IO.raiseError(new RuntimeException("transient failure"))
        else IO.unit
      }
    }

    val broadcaster = new UtxBroadcaster[IO](settings, network, repo)
    broadcaster.run.take(1).compile.drain.unsafeRunSync()

    assert(attempts == 2)
    assert(repo.releases == 1)
    assert(repo.acks == 1)
    assert(!repo.present && !repo.leased)
  }

  test("acknowledges and removes invalidated transactions via the active claim") {
    implicit val log = Slf4jLogger.create[IO].unsafeRunSync()
    val repo         = new SingleItemLeaseRepo(sampleTx)
    val network      = stubNetwork(tx => IO.raiseError(InvalidTransaction(tx.id)))

    val broadcaster = new UtxBroadcaster[IO](settings, network, repo)
    broadcaster.run.take(1).compile.drain.unsafeRunSync()

    assert(repo.releases == 0)
    assert(repo.acks == 1)
    assert(!repo.present && !repo.leased)
  }
}
