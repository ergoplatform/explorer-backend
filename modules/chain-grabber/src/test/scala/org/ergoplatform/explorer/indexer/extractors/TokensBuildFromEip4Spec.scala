package org.ergoplatform.explorer.indexer.extractors

import cats.data.NonEmptyList
import cats.effect.IO
import io.circe.Json
import org.ergoplatform.explorer.{BoxId, HexString, RegisterId, TokenId, TokenType, TxId}
import org.ergoplatform.explorer.indexer.RegistersParsingSpec
import org.ergoplatform.explorer.indexer.models.SlotData
import org.ergoplatform.explorer.protocol.models._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class TokensBuildFromEip4Spec extends AnyFlatSpec with should.Matchers {

  private val firstInputBoxId =
    BoxId("1111111111111111111111111111111111111111111111111111111111111111")
  private val mintedTokenId = TokenId.fromStringUnsafe(firstInputBoxId.value)
  private val otherTokenId =
    TokenId.fromStringUnsafe("2222222222222222222222222222222222222222222222222222222222222222")
  private val out1Id =
    BoxId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
  private val out2Id =
    BoxId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
  private val treeHex = HexString.fromStringUnsafe("0008cd0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")

  // EIP-4 registers: R4 = "TOK", R5 = "desc", R6 = "2"
  private val eip4Regs: Map[RegisterId, HexString] = Map(
    RegisterId.R4 -> HexString.fromStringUnsafe("0e03544f4b"),
    RegisterId.R5 -> HexString.fromStringUnsafe("0e0464657363"),
    RegisterId.R6 -> HexString.fromStringUnsafe("0e0132")
  )

  private def makeSlot(outputs: NonEmptyList[ApiOutput]): SlotData = {
    val base = RegistersParsingSpec.slot(outputs.head)
    val tx = ApiTransaction(
      id         = TxId("5c388f43c7d1f341746f15549b313f072b5275ae2c0fa5b864fd279c850490f3"),
      inputs     = NonEmptyList.one(ApiInput(firstInputBoxId, ApiSpendingProof(None, Json.obj()))),
      dataInputs = List.empty,
      outputs    = outputs,
      size       = 1000
    )
    base.copy(apiBlock = base.apiBlock.copy(transactions = ApiBlockTransactions(base.apiBlock.header.id, List(tx))))
  }

  "TokensBuildFromEip4" should "sum minted token emission across multiple outputs while ignoring unrelated assets" in {
    val out1 = ApiOutput(
      boxId               = out1Id,
      value               = 1000000L,
      creationHeight      = 10000,
      ergoTree            = treeHex,
      assets              = List(ApiAsset(otherTokenId, 999L), ApiAsset(mintedTokenId, 40L)),
      additionalRegisters = eip4Regs
    )
    val out2 = ApiOutput(
      boxId               = out2Id,
      value               = 1000000L,
      creationHeight      = 10000,
      ergoTree            = treeHex,
      assets              = List(ApiAsset(mintedTokenId, 60L), ApiAsset(otherTokenId, 50L)),
      additionalRegisters = Map.empty
    )

    val tokens = new TokensBuildFromEip4[IO].apply(makeSlot(NonEmptyList.of(out1, out2))).unsafeRunSync()
    tokens should have size 1
    val tok = tokens.head
    tok.id should be(mintedTokenId)
    tok.boxId should be(out1Id)
    tok.emissionAmount should be(100L)
    tok.name should be(Some("TOK"))
    tok.description should be(Some("desc"))
    tok.`type` should be(Some(TokenType.Eip004))
    tok.decimals should be(Some(2))
  }

  it should "return empty list when no output carries the first input box ID as token ID" in {
    val out1 = ApiOutput(
      boxId               = out1Id,
      value               = 1000000L,
      creationHeight      = 10000,
      ergoTree            = treeHex,
      assets              = List(ApiAsset(otherTokenId, 50L)),
      additionalRegisters = Map.empty
    )

    val tokens = new TokensBuildFromEip4[IO].apply(makeSlot(NonEmptyList.one(out1))).unsafeRunSync()
    tokens should be(empty)
  }
}
