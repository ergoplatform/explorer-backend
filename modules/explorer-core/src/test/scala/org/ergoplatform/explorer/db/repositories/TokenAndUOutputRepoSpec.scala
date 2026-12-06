package org.ergoplatform.explorer.db.repositories

import cats.effect.{IO, Sync}
import doobie.free.connection.ConnectionIO
import eu.timepit.refined.auto._
import org.ergoplatform.explorer.ErgoTree
import org.ergoplatform.explorer.constraints.OrderingString
import org.ergoplatform.explorer.db.{RealDbTest, repositories}
import org.ergoplatform.explorer.db.algebra.LiftConnectionIO
import org.ergoplatform.explorer.db.models.Token
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class TokenAndUOutputRepoSpec extends AnyFlatSpec with should.Matchers with RealDbTest {

  import org.ergoplatform.explorer.commonGenerators._
  import org.ergoplatform.explorer.db.models.generators._

  "TokenRepo.upsertMany" should "overwrite existing token rows on conflict including clearing optional metadata" in {
    withLiveRepos[ConnectionIO] { (headerRepo, txRepo, outRepo, tokenRepo, _, _, _) =>
      forSingleInstance(extOutputsWithTxWithHeaderGen(mainChain = true)) { case (header, tx, outputs) =>
        val out1 = outputs.head.output
        val out2 = out1.copy(boxId = boxIdGen.sample.get)
        headerRepo.insert(header).runWithIO()
        txRepo.insert(tx).runWithIO()
        outRepo.insert(out1).runWithIO()
        outRepo.insert(out2).runWithIO()

        val tokenId = assetIdGen.sample.get
        val initial = Token(tokenId, out1.boxId, 50L, Some("Old"), Some("OldDesc"), None, Some(2))
        val updated = Token(tokenId, out2.boxId, 100L, None, None, None, None)

        tokenRepo.insertMany(List(initial)).runWithIO()
        tokenRepo.get(tokenId).runWithIO() should be(Some(initial))

        tokenRepo.upsertMany(List(updated)).runWithIO()
        tokenRepo.get(tokenId).runWithIO() should be(Some(updated))
      }
    }
  }

  "UOutputRepo" should "preserve equal confirmed/unconfirmed counts with UNION ALL and exclude stale mempool duplicates" in {
    withLiveRepos[ConnectionIO] { (headerRepo, txRepo, outRepo, _, uTxRepo, uInRepo, uOutRepo) =>
      forSingleInstance(hexStringRGen.flatMap(hex => addressGen.map(_ -> hex))) { case (address, ergoTree) =>
        forSingleInstance(`unconfirmedTransactionWithUInput&UOutputGen`(address, ergoTree)) {
          case (spentConfirmed, liveUOut, uIn, uTx, header, tx) =>
            val liveConfirmed = spentConfirmed.copy(boxId = boxIdGen.sample.get)
            val staleDupUOut  = liveUOut.copy(boxId = liveConfirmed.boxId)

            headerRepo.insert(header).runWithIO()
            txRepo.insert(tx).runWithIO()
            outRepo.insert(spentConfirmed).runWithIO()
            outRepo.insert(liveConfirmed).runWithIO()
            uTxRepo.insert(uTx).runWithIO()
            uInRepo.insert(uIn).runWithIO()
            uOutRepo.insert(liveUOut).runWithIO()
            uOutRepo.insert(staleDupUOut).runWithIO()

            val asc: OrderingString = "asc"
            uOutRepo.countAllByErgoTree(ergoTree).runWithIO() should be(2)

            val combined = uOutRepo.streamAllUnspentByErgoTree(ergoTree, 0, 10, asc).compile.toList.runWithIO()
            combined.map(_.boxId) should contain theSameElementsAs List(liveConfirmed.boxId, liveUOut.boxId)

            val related = uOutRepo.streamAllRelatedToErgoTree(ErgoTree(ergoTree)).compile.toList.runWithIO()
            related.map(_.boxId) should contain theSameElementsAs List(liveUOut.boxId)
        }
      }
    }
  }

  private def withLiveRepos[D[_]: LiftConnectionIO: Sync](
    body: (
      HeaderRepo[D, fs2.Stream],
      TransactionRepo[D, fs2.Stream],
      OutputRepo[D, fs2.Stream],
      TokenRepo[D],
      UTransactionRepo[D, fs2.Stream],
      UInputRepo[D, fs2.Stream],
      UOutputRepo[D, fs2.Stream]
    ) => Any
  ): Any =
    body(
      repositories.HeaderRepo[IO, D].unsafeRunSync(),
      repositories.TransactionRepo[IO, D].unsafeRunSync(),
      repositories.OutputRepo[IO, D].unsafeRunSync(),
      repositories.TokenRepo[IO, D].unsafeRunSync(),
      repositories.UTransactionRepo[IO, D].unsafeRunSync(),
      repositories.UInputRepo[IO, D].unsafeRunSync(),
      repositories.UOutputRepo[IO, D].unsafeRunSync()
    )
}
