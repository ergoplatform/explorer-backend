package org.ergoplatform.explorer.indexer.extractors

import cats.data.NonEmptyList
import cats.effect.IO
import io.circe.Json
import org.ergoplatform.explorer.indexer.RegistersParsingSpec
import org.ergoplatform.explorer.protocol.models.{ApiAsset, ApiInput, ApiOutput, ApiSpendingProof}
import org.ergoplatform.explorer.TokenId
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class TokensBuildFromEip4Spec extends AnyFlatSpec with should.Matchers {

  import org.ergoplatform.explorer.commonGenerators._

  "TokensBuildFromEip4" should "sum the amounts of all boxes that receive the new token" in {
    val inputId    = boxIdGen.sample.get
    val newToken   = TokenId.fromStringUnsafe(inputId.value)
    val otherToken = assetIdGen.sample.get
    val first      = output(ApiAsset(otherToken, 5L), ApiAsset(newToken, 40L))
    val second     = output(ApiAsset(newToken, 60L), ApiAsset(otherToken, 7L))

    val slot  = RegistersParsingSpec.slot(first)
    val block = slot.apiBlock
    val tx = block.transactions.transactions.head.copy(
      inputs  = NonEmptyList.one(ApiInput(inputId, ApiSpendingProof(None, Json.obj()))),
      outputs = NonEmptyList.of(first, second)
    )
    val slotWithTx = slot.copy(apiBlock = block.copy(transactions = block.transactions.copy(transactions = List(tx))))

    val tokens = new TokensBuildFromEip4[IO].apply(slotWithTx).unsafeRunSync()
    tokens.map(token => (token.id, token.boxId, token.emissionAmount)) should be(List((newToken, first.boxId, 100L)))
  }

  private def output(assets: ApiAsset*): ApiOutput =
    ApiOutput(
      boxId               = boxIdGen.sample.get,
      value               = 1000000L,
      creationHeight      = 10000,
      ergoTree            = RegistersParsingSpec.sampleHexString,
      assets              = assets.toList,
      additionalRegisters = Map.empty
    )
}
