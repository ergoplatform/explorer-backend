package org.ergoplatform.explorer.indexer

import cats.effect.IO
import doobie.free.connection.ConnectionIO
import org.ergoplatform.explorer.MainNetConfiguration
import org.ergoplatform.explorer.db.repositories.EpochInfoRepo
import org.ergoplatform.explorer.db.{RealDbTest, Trans}
import org.ergoplatform.explorer.indexer.GrabberTestNetwork.Source
import org.ergoplatform.explorer.indexer.processes.EpochsIndexer
import org.ergoplatform.explorer.services.nodeApiGenerator
import org.ergoplatform.explorer.settings.{EnabledIndexes, IndexerSettings, NetworkSettings, RedisSettings}
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should
import tofu.logging.Logs

import scala.concurrent.duration._

class EpochsIndexerSpec extends AnyFlatSpec with RealDbTest with MainNetConfiguration with should.Matchers {

  import org.ergoplatform.explorer.commonGenerators._

  private lazy val settings =
    IndexerSettings(
      chainPollInterval = 1.milli,
      epochPollInterval = 1.milli,
      writeOrphans      = true,
      network           = NetworkSettings(mainnetNodes, selfCheckIntervalRequests = 5),
      db                = dbSettings,
      protocol          = protocolSettings,
      indexes = EnabledIndexes(
        boxRegisters    = true,
        scriptConstants = true,
        blockExtensions = true,
        adProofs        = true,
        blockStats      = true
      ),
      startHeight = None,
      RedisSettings("")
    )

  implicit val logs: Logs[IO, IO] = Logs.sync[IO, IO]

  "EpochsIndexer" should "store the parameters of each new epoch" in {
    forSingleInstance(nodeApiGenerator.generateNodeInfo) { info =>
      val heights = Iterator(1024, 1024, 2048)
      val network = new GrabberTestNetwork[IO](
        Source(List.empty),
        info.copy(parameters = info.parameters.copy(height = heights.next()))
      )
      EpochsIndexer[IO, ConnectionIO](settings, network)(Trans.fromDoobie(xa))
        .flatMap(_.run.take(3L).compile.drain)
        .unsafeRunSync()

      val repo = EpochInfoRepo[IO, ConnectionIO].unsafeRunSync()
      repo.getByEpochId(1).runWithIO().map(_.height) should be(Some(1024))
      repo.getLastEpoch.runWithIO().map(_.height) should be(Some(2048))
    }
  }
}
