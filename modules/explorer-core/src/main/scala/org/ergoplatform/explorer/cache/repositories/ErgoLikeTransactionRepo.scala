package org.ergoplatform.explorer.cache.repositories

import java.util.UUID
import cats.effect.Concurrent
import cats.implicits._
import dev.profunktor.redis4cats.RedisCommands
import dev.profunktor.redis4cats.effects.ScriptOutputType
import fs2.Stream
import io.chrisdavenport.log4cats.Logger
import io.chrisdavenport.log4cats.slf4j.Slf4jLogger
import io.circe.parser.parse
import io.circe.Decoder
import io.circe.syntax._
import org.ergoplatform.ErgoLikeTransaction
import org.ergoplatform.explorer.protocol.ergoInstances._
import org.ergoplatform.explorer.settings.UtxCacheSettings

trait ErgoLikeTransactionRepo[F[_], S[_[_], _]] {
  def put(tx: ErgoLikeTransaction): F[Unit]
  def claims: S[F, ErgoLikeTransactionRepo.Claim[F]]
  def count: F[Int]
}

object ErgoLikeTransactionRepo {
  final case class Claim[F[_]](tx: ErgoLikeTransaction, acknowledge: F[Unit], release: F[Unit])

  private[repositories] val enqueue =
    """if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
      |  redis.call('DEL', KEYS[2])
      |  return 1
      |end
      |return 0""".stripMargin
  private[repositories] val acquire =
    """if redis.call('GET', KEYS[1]) == ARGV[1] and
      |   redis.call('SET', KEYS[2], ARGV[2], 'NX', 'PX', ARGV[3]) then return 1 end
      |return 0""".stripMargin
  private[repositories] val complete =
    """if redis.call('GET', KEYS[2]) == ARGV[1] then
      |  redis.call('DEL', KEYS[1], KEYS[2])
      |  return 1
      |end
      |return 0""".stripMargin
  private[repositories] val scanPage =
    """local page = redis.call('SCAN', ARGV[1], 'MATCH', 'txs:*', 'COUNT', 100)
      |table.insert(page[2], 1, page[1])
      |return page[2]""".stripMargin

  private[repositories] val releaseLease =
    """if redis.call('GET', KEYS[2]) == ARGV[1] then return redis.call('DEL', KEYS[2]) end
      |return 0""".stripMargin

  private[repositories] def pages[F[_]](read: String => F[List[String]])(implicit F: Concurrent[F]): Stream[F, String] = {
    def next(cursor: String): Stream[F, String] = Stream.eval(read(cursor)).flatMap {
      case rest :: keys =>
        Stream.emits(keys.filter(_.matches("txs:[0-9a-f]{64}"))) ++
          (if (rest == "0") Stream.empty else next(rest))
      case Nil => Stream.raiseError[F](new IllegalStateException("Missing Redis scan cursor"))
    }
    next("0")
  }

  private[repositories] def decode(key: String, raw: String,
    decoder: Decoder[ErgoLikeTransaction] = ergoLikeTransactionDecoder): Either[String, ErgoLikeTransaction] =
    parse(raw).leftMap(_ => "invalid-json").flatMap { json =>
      Either.catchNonFatal {
        decoder.decodeJson(json).leftMap(_ => "invalid-transaction").flatMap { tx =>
          Either.cond(key == s"txs:${tx.id}", tx, "key-id-mismatch")
        }
      }.leftMap(_ => "invalid-transaction").flatten
    }

  def apply[F[_]: Concurrent](settings: UtxCacheSettings, redis: RedisCommands[F, String, String])
    : F[ErgoLikeTransactionRepo[F, Stream]] =
    Slf4jLogger.create[F].map(new Live(settings, redis, _, ergoLikeTransactionDecoder))

  private[repositories] final class Live[F[_]: Concurrent](settings: UtxCacheSettings,
    redis: RedisCommands[F, String, String], log: Logger[F], decoder: Decoder[ErgoLikeTransaction])
    extends ErgoLikeTransactionRepo[F, Stream] {
    private def keysFor(key: String) = List(key, s"lease:$key")
    private def keys = pages[F](c => redis.eval(scanPage, ScriptOutputType.Multi[String], Nil, List(c)))
    def put(tx: ErgoLikeTransaction): F[Unit] =
      redis.eval(enqueue, ScriptOutputType.Integer[String], keysFor(s"txs:${tx.id}"),
        List(tx.asJson.noSpaces, settings.transactionTtl.toMillis.toString)).void

    def claims: Stream[F, Claim[F]] = keys.chunkN(100).flatMap { batch =>
      Stream.evals(redis.mGet(batch.toList.toSet).map(_.toList)).flatMap { case (key, raw) =>
        decode(key, raw, decoder) match {
          case Left(category) => Stream.eval_(log.warn(s"Malformed queued transaction key=$key category=$category"))
          case Right(tx) => Stream.eval(Concurrent[F].delay(UUID.randomUUID().toString)).flatMap { token =>
            Stream.eval(redis.eval(acquire, ScriptOutputType.Integer[String], keysFor(key), List(raw, token, "60000")))
              .filter(_ == 1L).map { _ =>
                def owned(script: String): F[Unit] =
                  redis.eval(script, ScriptOutputType.Integer[String], keysFor(key), List(token)).void
                Claim(tx, owned(complete), owned(releaseLease))
              }
          }
        }
      }
    }

    def count: F[Int] = keys.compile.fold(Set.empty[String])(_ + _).map(_.size)
  }
}
