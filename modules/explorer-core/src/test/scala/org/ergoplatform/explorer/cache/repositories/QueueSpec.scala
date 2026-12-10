package org.ergoplatform.explorer.cache.repositories

import java.lang.reflect.{InvocationHandler, Method, Proxy}

import cats.effect.IO
import dev.profunktor.redis4cats.RedisCommands
import io.chrisdavenport.log4cats.slf4j.Slf4jLogger
import io.circe.Decoder
import io.circe.parser.parse
import org.ergoplatform.ErgoLikeTransaction
import org.ergoplatform.explorer.protocol.ergoInstances.ergoLikeTransactionDecoder
import org.ergoplatform.explorer.settings.UtxCacheSettings
import org.scalatest.funsuite.AnyFunSuite

import scala.collection.mutable
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._

class QueueSpec extends AnyFunSuite {
  import ErgoLikeTransactionRepo._

  implicit val cs = IO.contextShift(global)

  private val sampleKey = "txs:" + "a" * 64
  private val tree      = "0008cd02b26b5d0e874589c7c5754a6a6af408081fffffe311184f44a25b80c7f2bc62b5"

  private def sampleTransaction(value: Long): ErgoLikeTransaction = {
    val raw =
      s"""{"inputs":[],"dataInputs":[],"outputs":[{"value":$value,"creationHeight":1,
         |"ergoTree":"$tree","assets":[],"additionalRegisters":{}}]}""".stripMargin
    ergoLikeTransactionDecoder.decodeJson(parse(raw).right.get).right.get
  }

  private final class InMemoryRedis(pageSize: Int = 2) {
    private case class Entry(value: String, expiresAtMs: Long)
    private val entries = mutable.LinkedHashMap.empty[String, Entry]
    var nowMs: Long     = 1000L

    private def live(key: String): Option[Entry] =
      entries.get(key).flatMap { e =>
        if (e.expiresAtMs <= nowMs) {
          entries.remove(key)
          None
        } else Some(e)
      }

    def get(key: String): Option[String] = live(key).map(_.value)
    def pttl(key: String): Long          = live(key).map(_.expiresAtMs - nowMs).getOrElse(-2L)
    def putRaw(key: String, value: String, ttlMs: Long): Unit =
      entries.update(key, Entry(value, nowMs + ttlMs))
    def advance(ms: Long): Unit = nowMs += ms

    def evalScript(script: String, keys: List[String], args: List[String]): Any =
      script match {
        case s if s == enqueue =>
          val List(txKey, leaseKey) = keys
          val List(payload, ttlStr) = args
          if (live(txKey).isEmpty) {
            entries.update(txKey, Entry(payload, nowMs + ttlStr.toLong))
            entries.remove(leaseKey)
            1L
          } else 0L

        case s if s == acquire =>
          val List(txKey, leaseKey)            = keys
          val List(expectedRaw, token, ttlStr) = args
          if (live(txKey).exists(_.value == expectedRaw) && live(leaseKey).isEmpty) {
            entries.update(leaseKey, Entry(token, nowMs + ttlStr.toLong))
            1L
          } else 0L

        case s if s == complete =>
          val List(txKey, leaseKey) = keys
          val List(token)           = args
          if (live(leaseKey).exists(_.value == token)) {
            entries.remove(txKey)
            entries.remove(leaseKey)
            1L
          } else 0L

        case s if s == releaseLease =>
          val List(_, leaseKey) = keys
          val List(token)       = args
          if (live(leaseKey).exists(_.value == token)) {
            entries.remove(leaseKey)
            1L
          } else 0L

        case s if s == scanPage =>
          val cursor = args.head.toInt
          val matched = entries.keys.toList.filter(k => k.startsWith("txs:") && live(k).isDefined)
          val page    = matched.slice(cursor, cursor + pageSize)
          val next    = if (cursor + pageSize < matched.size) (cursor + pageSize).toString else "0"
          next :: page

        case other =>
          throw new UnsupportedOperationException(s"Unexpected script: $other")
      }

    def commands: RedisCommands[IO, String, String] = {
      val handler = new InvocationHandler {
        override def invoke(proxy: Any, method: Method, args: Array[AnyRef]): AnyRef =
          method.getName match {
            case "eval" =>
              val script = args(0).asInstanceOf[String]
              val keys   = args(2).asInstanceOf[List[String]]
              val values = if (args.length >= 4) args(3).asInstanceOf[List[String]] else Nil
              IO(evalScript(script, keys, values))
            case "mGet" =>
              val keys = args(0).asInstanceOf[Set[String]]
              IO(keys.flatMap(k => live(k).map(e => k -> e.value)).toMap)
            case other =>
              throw new UnsupportedOperationException(s"Unexpected RedisCommands method: $other")
          }
      }
      Proxy
        .newProxyInstance(
          classOf[RedisCommands[IO, String, String]].getClassLoader,
          Array(classOf[RedisCommands[IO, String, String]]),
          handler
        )
        .asInstanceOf[RedisCommands[IO, String, String]]
    }
  }

  test("scan continues after empty pages, excludes legacy count and foreign keys, and rejects empty cursor") {
    val result = pages[IO] {
      case "0"  => IO.pure(List("12", "txs:count"))
      case "12" => IO.pure(List("0", sampleKey, "lease:" + sampleKey))
    }.compile.toList.unsafeRunSync()
    assert(result == List(sampleKey))

    val missingCursor = pages[IO](_ => IO.pure(Nil)).compile.toList.attempt.unsafeRunSync()
    assert(missingCursor.isLeft)
  }

  test("decode classifies malformed JSON, invalid shapes, key-id mismatches, and decoder exceptions") {
    assert(decode(sampleKey, "{").left.toOption.contains("invalid-json"))
    assert(decode(sampleKey, "{}").left.toOption.contains("invalid-transaction"))

    val tx = sampleTransaction(1000000L)
    val raw =
      s"""{"inputs":[],"dataInputs":[],"outputs":[{"value":1000000,"creationHeight":1,
         |"ergoTree":"$tree","assets":[],"additionalRegisters":{}}]}""".stripMargin
    assert(decode(sampleKey, raw).left.toOption.contains("key-id-mismatch"))
    assert(decode(s"txs:${tx.id}", raw).map(_.id) == Right(tx.id))

    val throwingDecoder = Decoder.instance[ErgoLikeTransaction](_ => throw new IllegalArgumentException("boom"))
    assert(decode(s"txs:${tx.id}", raw, throwingDecoder).left.toOption.contains("invalid-transaction"))
  }

  test("Lua scripts use atomic SET NX PX, cursor SCAN, and lease-token fencing without KEYS or APPEND") {
    assert(enqueue.contains("SET") && enqueue.contains("'NX'") && enqueue.contains("'PX'"))
    assert(!enqueue.contains("APPEND"))
    assert(scanPage.contains("SCAN") && !scanPage.contains("KEYS "))
    assert(acquire.contains("GET") && acquire.contains("'NX'") && acquire.contains("'PX'"))
    assert(complete.contains("GET") && complete.contains("DEL"))
    assert(releaseLease.contains("GET") && releaseLease.contains("DEL"))
  }

  test("duplicate put preserves first payload and TTL, fences expired workers, and recovers a lease") {
    val redis = new InMemoryRedis(pageSize = 1)
    val log   = Slf4jLogger.create[IO].unsafeRunSync()
    val tx    = sampleTransaction(1000000L)
    val txKey = s"txs:${tx.id}"
    val lease = s"lease:$txKey"

    val repoShort = new Live[IO](UtxCacheSettings(5.seconds), redis.commands, log, ergoLikeTransactionDecoder)
    val repoLong  = new Live[IO](UtxCacheSettings(5.minutes), redis.commands, log, ergoLikeTransactionDecoder)

    repoLong.put(tx).unsafeRunSync()
    val initialPayload = redis.get(txKey).get
    val initialTtl     = redis.pttl(txKey)

    repoShort.put(tx).unsafeRunSync()
    assert(redis.get(txKey).contains(initialPayload))
    assert(redis.pttl(txKey) == initialTtl)

    val firstClaims = repoLong.claims.compile.toList.unsafeRunSync()
    assert(firstClaims.size == 1 && firstClaims.head.tx.id == tx.id)
    assert(redis.get(lease).isDefined)

    // Active 60s lease blocks concurrent claim acquisition
    assert(repoLong.claims.compile.toList.unsafeRunSync().isEmpty)

    // Expire first lease and acquire a fresh lease from a second worker
    redis.advance(60001L)
    val secondClaims = repoLong.claims.compile.toList.unsafeRunSync()
    assert(secondClaims.size == 1 && secondClaims.head.tx.id == tx.id)
    val activeToken = redis.get(lease).get

    // Stale worker's release and acknowledge are fenced off
    firstClaims.head.release.unsafeRunSync()
    assert(redis.get(lease).contains(activeToken))
    firstClaims.head.acknowledge.unsafeRunSync()
    assert(redis.get(txKey).contains(initialPayload))
    assert(redis.get(lease).contains(activeToken))

    // Active worker's acknowledge removes both payload and lease
    secondClaims.head.acknowledge.unsafeRunSync()
    assert(redis.get(txKey).isEmpty && redis.get(lease).isEmpty)
    assert(repoLong.count.unsafeRunSync() == 0)
  }

  test("a decoder exception on the first key still lets the next transaction acquire a lease") {
    val redis = new InMemoryRedis(pageSize = 1)
    redis.putRaw("txs:count", "99", 300000L)
    val txs = List(sampleTransaction(1000000L), sampleTransaction(2000000L))
    var reads = 0
    val decoder = Decoder.instance[ErgoLikeTransaction] { cursor =>
      reads += 1
      if (reads == 1) throw new IllegalArgumentException("fixture decoder failed")
      ergoLikeTransactionDecoder(cursor)
    }

    val log  = Slf4jLogger.create[IO].unsafeRunSync()
    val repo = new Live[IO](UtxCacheSettings(5.minutes), redis.commands, log, decoder)
    repo.put(txs.head).unsafeRunSync()
    repo.put(txs.last).unsafeRunSync()
    assert(repo.count.unsafeRunSync() == 2)

    val claims = repo.claims.compile.toList.unsafeRunSync()
    assert(reads == 2 && claims.size == 1 && txs.exists(_.id == claims.head.tx.id))
    claims.head.acknowledge.unsafeRunSync()
    assert(repo.count.unsafeRunSync() == 1)
  }
}
