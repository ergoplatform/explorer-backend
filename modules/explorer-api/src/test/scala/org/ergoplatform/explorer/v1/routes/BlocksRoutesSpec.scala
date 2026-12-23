package org.ergoplatform.explorer.v1.routes

import cats.effect.{ContextShift, IO}
import doobie.free.connection.{AsyncConnectionIO, ConnectionIO}
import io.chrisdavenport.log4cats.Logger
import io.chrisdavenport.log4cats.slf4j.Slf4jLogger
import org.ergoplatform.explorer.db.repositories.{HeaderRepo, OutputRepo, TransactionRepo}
import org.ergoplatform.explorer.db.{RealDbTest, Trans}
import org.ergoplatform.explorer.http.api.decodingFailureHandler._
import org.ergoplatform.explorer.http.api.v1.routes.BlocksRoutes
import org.ergoplatform.explorer.http.api.v1.services.Blocks
import org.ergoplatform.explorer.settings.{RequestsSettings, ServiceSettings}
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.http4s.implicits._
import org.http4s.{Request, Response, Status}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

import scala.concurrent.ExecutionContext

class BlocksRoutesSpec extends AnyFlatSpec with should.Matchers with RealDbTest {

  import org.ergoplatform.explorer.commonGenerators._
  import org.ergoplatform.explorer.db.models.generators._

  "GET /api/v1/blocks/stream/summary" should "sort blocks by height by default" in {
    val headers = HeaderRepo[IO, ConnectionIO].unsafeRunSync()
    val txs     = TransactionRepo[IO, ConnectionIO].unsafeRunSync()
    val outputs = OutputRepo[IO, ConnectionIO].unsafeRunSync()
    val address = addressGen.sample.get
    val blocks  = balanceOfAddressGen(mainChain = true, address, sellOrderErgoTree, List((1L, 10), (1L, 20)))
    forSingleInstance(blocks) { blocks =>
      blocks.foreach { case (header, output, tx) =>
        headers.insert(header.copy(height = tx.inclusionHeight)).runWithIO()
        txs.insert(tx).runWithIO()
        outputs.insert(output).runWithIO()
      }

      val request                = Request[IO](uri = uri"/api/v1/blocks/stream/summary")
      val response: Response[IO] = routes.orNotFound.run(request).unsafeRunSync()
      response.status should be(Status.Ok)
      val body: String = response.as[String].unsafeRunSync()
      val ids          = blocks.sortBy(-_._3.inclusionHeight).map(_._1.id.toString)
      val order        = ids.map(body.indexOf(_))
      order.head should be >= 0
      order should be(sorted)
    }
  }

  private def routes = {
    import tofu.fs2Instances._
    implicit val cs: ContextShift[IO] = IO.contextShift(ExecutionContext.global)
    implicit val logger: Logger[IO]   = Slf4jLogger.getLogger[IO]
    val settings                      = ServiceSettings(chunkSize = 100)
    val service                       = Blocks[IO, ConnectionIO](settings)(Trans.fromDoobie(xa)).unsafeRunSync()
    BlocksRoutes[IO](RequestsSettings(500, 100, 1536), service)
  }
}
