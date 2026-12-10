package org.ergoplatform.explorer.protocol

import java.nio.ByteBuffer
import java.nio.charset.{CodingErrorAction, StandardCharsets}

import cats.instances.either._
import org.ergoplatform.explorer.protocol.models.TokenPropsEip4
import org.ergoplatform.explorer.{HexString, RegisterId}
import sigma.ast.{SByte, SCollection}

import scala.util.Try

trait TokenPropsParser[PropsT] {
  def parse(registers: Map[RegisterId, HexString]): Option[PropsT]
}

object TokenPropsParser {

  private val MaxEip4StringLen = 1000

  def eip4Partial: TokenPropsParser[TokenPropsEip4] =
    new TokenPropsParser[TokenPropsEip4] {
      def parse(registers: Map[RegisterId, HexString]): Option[TokenPropsEip4] = Try {
        val nameOpt = registers.get(RegisterId.R4).flatMap(eip4String)
        nameOpt.map { name =>
          val descriptionOpt = registers.get(RegisterId.R5).flatMap(eip4String)
          val decimalsOpt = registers.get(RegisterId.R6).flatMap(eip4String).flatMap(s => Try(s.toInt).toOption)
          val (description, decimals) = (descriptionOpt.getOrElse(""), decimalsOpt.getOrElse(0))
          TokenPropsEip4(name, description, decimals)
        }
      }.toOption.flatten
    }

  private def allowedChar(c: Char): Boolean =
    c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c != 0x7f)

  private[explorer] def eip4String(raw: HexString): Option[String] =
    Try(RegistersParser[Either[Throwable, *]].parse[SCollection[SByte.type]](raw)
      .toOption.flatMap(value => toUtf8String(value.toArray))).toOption.flatten

  private def toUtf8String(raw: Array[Byte]): Option[String] =
    if (raw.length <= MaxEip4StringLen)
      Try(
        StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(raw))
          .toString
      ).toOption.filter(_.forall(allowedChar))
    else None
}
