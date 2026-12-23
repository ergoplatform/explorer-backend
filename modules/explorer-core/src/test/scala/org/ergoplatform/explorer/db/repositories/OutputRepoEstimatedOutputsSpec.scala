package org.ergoplatform.explorer.db.repositories

import cats.effect.IO
import doobie.free.connection.{AsyncConnectionIO, ConnectionIO}
import org.ergoplatform.explorer.db.RealDbTest
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class OutputRepoEstimatedOutputsSpec extends AnyFlatSpec with should.Matchers with RealDbTest {

  import org.ergoplatform.explorer.commonGenerators._
  import org.ergoplatform.explorer.db.models.generators._

  "OutputRepo" should "sum new unspent outputs that are not on the genesis address" in {
    val outputs = OutputRepo[IO, ConnectionIO].unsafeRunSync()
    val inputs  = InputRepo[IO, ConnectionIO].unsafeRunSync()
    val rows = for {
      unspent  <- outputGen(mainChain = true)
      spent    <- outputGen(mainChain = true)
      input    <- inputGen(mainChain = true, spent.boxId)
      genesis  <- outputGen(mainChain = true)
      orphaned <- outputGen(mainChain = false)
      old      <- outputGen(mainChain = true)
    } yield (unspent, spent, input, genesis, orphaned, old)
    forSingleInstance(rows) { case (unspent, spent, input, genesis, orphaned, old) =>
      outputs
        .insertMany(
          List(
            unspent.copy(value = 1L, timestamp = 1000L),
            spent.copy(value = 10L, timestamp = 1000L),
            genesis.copy(value = 100L, timestamp = 1000L),
            orphaned.copy(value = 1000L, timestamp = 1000L),
            old.copy(value = 10000L, timestamp = 999L)
          )
        )
        .runWithIO()
      inputs.insert(input).runWithIO()

      outputs.estimatedOutputsSince(1000L)(genesis.address).runWithIO() should be(BigDecimal(1))
    }
  }
}
