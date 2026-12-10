package org.ergoplatform.explorer.http.api

import java.nio.charset.StandardCharsets.UTF_8

import cats.effect.IO
import fs2.Stream
import io.circe.parser.decode
import org.ergoplatform.explorer.http.api.streaming.bytesStream
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class StreamingSpec extends AnyFlatSpec with should.Matchers {

  private def renderBytes[A: io.circe.Encoder](values: List[A]): Array[Byte] =
    bytesStream[IO, A](Stream.emits(values))
      .unsafeRunSync()
      .right
      .get
      .compile
      .toVector
      .unsafeRunSync()
      .toArray

  "streaming.bytesStream" should "emit an empty JSON array for an empty stream" in {
    val bytes = renderBytes(List.empty[String])
    new String(bytes, UTF_8) shouldBe "[]"
    decode[List[String]](new String(bytes, UTF_8)) shouldBe Right(Nil)
  }

  it should "encode single and multi-element streams as UTF-8 JSON arrays" in {
    val cases = List(
      List("caf\u00e9"),
      List("caf\u00e9", "\u6771\u4eac"),
      List("ascii", "caf\u00e9", "\u6771\u4eac", "\ud83d\ude00")
    )
    cases.foreach { values =>
      val bytes = renderBytes(values)
      val text = new String(bytes, UTF_8)
      decode[List[String]](text) shouldBe Right(values)
      bytes shouldBe text.getBytes(UTF_8)
    }
  }

  it should "encode JSON object streams as comma-delimited arrays without trailing commas" in {
    val objects = List(
      Map("k" -> "v1"),
      Map("k" -> "caf\u00e9")
    )
    val bytes = renderBytes(objects)
    val text = new String(bytes, UTF_8)
    text shouldBe """[{"k":"v1"},{"k":"caf""" + "\u00e9" + """"}]"""
    decode[List[Map[String, String]]](text) shouldBe Right(objects)
  }
}
