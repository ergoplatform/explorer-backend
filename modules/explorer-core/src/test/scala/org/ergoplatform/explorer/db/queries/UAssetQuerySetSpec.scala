package org.ergoplatform.explorer.db.queries

import scala.io.Source

import doobie.util.log.LogHandler
import org.ergoplatform.explorer.BoxId
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class UAssetQuerySetSpec extends AnyFlatSpec with should.Matchers {

  private implicit val lh: LogHandler = LogHandler.nop

  "UAssetQuerySet.getAllByBoxId" should "qualify a.box_id when joining node_u_assets with tokens" in {
    val sql = UAssetQuerySet.getAllByBoxId(BoxId("0" * 64)).sql.toLowerCase.replaceAll("\\s+", " ").trim

    sql should include("from node_u_assets a")
    sql should include("left join tokens t on a.token_id = t.token_id")
    sql should include("where a.box_id = ?")
    sql should not include ("where box_id =")
  }

  it should "disambiguate box_id because both node_u_assets and tokens define it in V9__Schema.sql" in {
    val stream = getClass.getResourceAsStream("/db/V9__Schema.sql")
    stream should not be null
    val schema = try Source.fromInputStream(stream, "UTF-8").mkString finally stream.close()

    val uAssetsBlock = "(?is)CREATE TABLE node_u_assets\\s*\\((.*?)\\);".r.findFirstMatchIn(schema).map(_.group(1))
    val tokensBlock  = "(?is)CREATE TABLE tokens\\s*\\((.*?)\\);".r.findFirstMatchIn(schema).map(_.group(1))

    uAssetsBlock.exists(_.toLowerCase.contains("box_id")) shouldBe true
    tokensBlock.exists(_.toLowerCase.contains("box_id")) shouldBe true

    val sql = UAssetQuerySet.getAllByBoxId(BoxId("a" * 64)).sql.toLowerCase
    val unqualifiedBoxId = "(?<!\\.)\\bbox_id\\b".r
    unqualifiedBoxId.findFirstIn(sql) shouldBe None
  }
}
