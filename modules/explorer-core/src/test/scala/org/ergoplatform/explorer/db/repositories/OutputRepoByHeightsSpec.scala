package org.ergoplatform.explorer.db.repositories

import cats.effect.IO
import doobie.free.connection.{AsyncConnectionIO, ConnectionIO}
import org.ergoplatform.explorer.db.RealDbTest
import org.ergoplatform.explorer.db.models.{Header, Output}
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.scalacheck.Gen
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class OutputRepoByHeightsSpec extends AnyFlatSpec with should.Matchers with RealDbTest {

  import org.ergoplatform.explorer.commonGenerators._
  import org.ergoplatform.explorer.db.models.generators._

  "OutputRepo" should "stream boxes by ErgoTree template hash from a range of heights" in {
    val headers = HeaderRepo[IO, ConnectionIO].unsafeRunSync()
    val outputs = OutputRepo[IO, ConnectionIO].unsafeRunSync()
    val inputs  = InputRepo[IO, ConnectionIO].unsafeRunSync()
    val blocks = for {
      spent    <- blockGen(height = 10, mainChain = true)
      unspent  <- blockGen(height = 20, mainChain = true)
      orphaned <- blockGen(height = 20, mainChain = false)
      later    <- blockGen(height = 30, mainChain = true)
      input    <- inputGen(mainChain = true, spent._2.boxId)
    } yield (spent, unspent, orphaned, later, input)
    forSingleInstance(blocks) { case (spent, unspent, orphaned, later, input) =>
      List(later, orphaned, unspent, spent).foreach { case (header, output) =>
        headers.insert(header).runWithIO()
        outputs.insert(output).runWithIO()
      }
      inputs.insert(input).runWithIO()
      val hash = spent._2.ergoTreeTemplateHash

      val all = outputs.streamAllByErgoTreeTemplateHashByEpochs(hash, 10, 20).compile.toList.runWithIO()
      all.map(out => out.output -> out.spentByOpt) should be(
        List(spent._2 -> Some(input.txId), unspent._2 -> None)
      )

      outputs.streamUnspentByErgoTreeTemplateHashByEpochs(hash, 10, 20).compile.toList.runWithIO() should be(
        List(unspent._2)
      )
    }
  }

  private def blockGen(height: Int, mainChain: Boolean): Gen[(Header, Output)] =
    for {
      header <- headerGen
      output <- outputGen(mainChain)
    } yield header.copy(height = height, mainChain = mainChain) -> output.copy(headerId = header.id)
}
