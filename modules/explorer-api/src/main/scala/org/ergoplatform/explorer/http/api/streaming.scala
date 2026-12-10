package org.ergoplatform.explorer.http.api

import cats.Applicative
import cats.syntax.either._
import fs2.Stream
import java.nio.charset.StandardCharsets.UTF_8
import io.circe.Encoder
import io.circe.syntax._
import tofu.streams.Compile
import tofu.syntax.monadic._

object streaming {

  type CompileStream[F[_]] = Compile[Stream[F, *], F]

  def bytesStream[F[_]: Applicative, A: Encoder](fa: Stream[F, A]): F[Either[ApiErr, Stream[F, Byte]]] =
    (Stream.emit("[") ++ fa.map(_.asJson.noSpaces).intersperse(",") ++ Stream.emit("]"))
      .flatMap(part => Stream.emits(part.getBytes(UTF_8)))
      .pure
      .map(_.asRight[ApiErr])
}
