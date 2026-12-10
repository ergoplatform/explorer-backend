package org.ergoplatform.explorer.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8

import org.ergoplatform.explorer.protocol.models.TokenPropsEip4
import org.ergoplatform.explorer.{HexString, RegisterId}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should

class TokenPropsParserSpec extends AnyFlatSpec with should.Matchers {

  private val parser = TokenPropsParser.eip4Partial

  private def collByteHex(bytes: Array[Byte]): HexString = {
    val buf = new ByteArrayOutputStream()
    buf.write(0x0e)
    var n = bytes.length
    while (n >= 0x80) {
      buf.write((n & 0x7f) | 0x80)
      n >>>= 7
    }
    buf.write(n)
    buf.write(bytes)
    HexString.fromStringUnsafe(buf.toByteArray.map(b => f"${b & 0xff}%02x").mkString)
  }

  private def utf8Reg(value: String): HexString =
    collByteHex(value.getBytes(UTF_8))

  "TokenPropsParser.eip4Partial" should "parse valid 2-byte, 3-byte, and 4-byte UTF-8 metadata" in {
    val regs = Map[RegisterId, HexString](
      RegisterId.R4 -> utf8Reg("Caf\u00e9"),
      RegisterId.R5 -> utf8Reg("Token \u6771\u4eac \ud83d\ude00\t\n\r"),
      RegisterId.R6 -> utf8Reg("2")
    )
    parser.parse(regs) shouldBe Some(TokenPropsEip4("Caf\u00e9", "Token \u6771\u4eac \ud83d\ude00\t\n\r", 2))
  }

  it should "parse maximum 1000-byte ASCII and 2-byte UTF-8 strings without regex overflow" in {
    val maxAscii = "a" * 1000
    val maxTwoByte = "\u00e9" * 500
    val regs = Map[RegisterId, HexString](
      RegisterId.R4 -> utf8Reg(maxAscii),
      RegisterId.R5 -> utf8Reg(maxTwoByte),
      RegisterId.R6 -> utf8Reg("8")
    )
    parser.parse(regs) shouldBe Some(TokenPropsEip4(maxAscii, maxTwoByte, 8))
  }

  it should "reject payloads exceeding 1000 bytes" in {
    val tooLong = "a" * 1001
    parser.parse(Map(RegisterId.R4 -> utf8Reg(tooLong))) shouldBe None
    parser.parse(
      Map(
        RegisterId.R4 -> utf8Reg("Valid"),
        RegisterId.R5 -> utf8Reg(tooLong)
      )
    ) shouldBe Some(TokenPropsEip4("Valid", "", 0))
  }

  it should "reject malformed UTF-8 sequences and disallowed control bytes" in {
    val invalidInputs = Seq(
      Array[Byte](0x41, 0x00, 0x42),                         // NUL control byte
      Array[Byte](0x41, 0x7f, 0x42),                         // DEL control byte
      Array[Byte](0x01),                                     // SOH control byte
      Array[Byte](0xc0.toByte, 0xaf.toByte),                 // overlong UTF-8
      Array[Byte](0xed.toByte, 0xa0.toByte, 0x80.toByte),    // UTF-16 surrogate
      Array[Byte](0xc3.toByte)                               // truncated 2-byte sequence
    )
    invalidInputs.foreach { bytes =>
      parser.parse(Map(RegisterId.R4 -> collByteHex(bytes))) shouldBe None
    }
  }

  it should "fall back to default description and decimals when R5 or R6 are invalid" in {
    val regs = Map[RegisterId, HexString](
      RegisterId.R4 -> utf8Reg("Caf\u00e9"),
      RegisterId.R5 -> HexString.fromStringUnsafe("ff"),
      RegisterId.R6 -> utf8Reg("not-an-int")
    )
    parser.parse(regs) shouldBe Some(TokenPropsEip4("Caf\u00e9", "", 0))
  }
}
