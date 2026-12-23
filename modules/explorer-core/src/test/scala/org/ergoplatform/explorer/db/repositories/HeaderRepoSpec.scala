package org.ergoplatform.explorer.db.repositories

import cats.effect.{IO, Sync}
import doobie.free.connection.ConnectionIO
import eu.timepit.refined.auto._
import org.ergoplatform.explorer.testSyntax.runConnectionIO._
import org.ergoplatform.explorer.db.algebra.LiftConnectionIO
import org.ergoplatform.explorer.db.{repositories, RealDbTest}

import org.scalatest._
import flatspec._
import matchers._

class HeaderRepoSpec extends AnyFlatSpec with should.Matchers with RealDbTest {

  import org.ergoplatform.explorer.commonGenerators._
  import org.ergoplatform.explorer.db.models.generators._

  "HeaderRepo" should "insert/get" in {
    withHeaderRepo[ConnectionIO] { repo =>
      forSingleInstance(headerGen) { header =>
        repo.get(header.id).runWithIO() should be(None)
        repo.insert(header).runWithIO()
        repo.get(header.id).runWithIO() should be(Some(header))
      }
    }
  }

  it should "getAllByHeight" in {
    withHeaderRepo[ConnectionIO] { repo =>
      forSingleInstance(headerGen) { header =>
        repo.insert(header).runWithIO()
        repo.getAllByHeight(header.height).runWithIO() should be(List(header))
      }
    }
  }

  it should "getHeightOf" in {
    withHeaderRepo[ConnectionIO] { repo =>
      forSingleInstance(headerGen) { header =>
        repo.insert(header).runWithIO()
        repo.getHeightOf(header.id).runWithIO() should be(Some(header.height))
      }
    }
  }

  it should "getMany/streamHeaders from the main chain only" in {
    withHeaderRepo[ConnectionIO] { repo =>
      forSingleInstance(headerGen.flatMap(main => headerGen.map(main -> _))) { case (main, orphaned) =>
        repo.insert(main.copy(mainChain = true)).runWithIO()
        repo.insert(orphaned.copy(height = main.height, mainChain = false)).runWithIO()
        val slice  = repo.getMany(0, Int.MaxValue, "desc", "height").runWithIO().map(_.id)
        val stream = repo.streamHeaders(0, Int.MaxValue, "desc", "height").compile.toList.runWithIO().map(_.id)
        List(slice, stream).foreach { ids =>
          ids should contain(main.id)
          ids should not contain orphaned.id
        }
      }
    }
  }

  private def withHeaderRepo[D[_]: LiftConnectionIO: Sync](
    body: HeaderRepo[D, fs2.Stream] => Any
  ): Any =
    body(repositories.HeaderRepo[IO, D].unsafeRunSync())
}
