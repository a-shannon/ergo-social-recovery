package ergo.recovery

import org.ergoplatform.{ErgoAddressEncoder, P2PKAddress}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scorex.crypto.hash.Blake2b256
import scorex.util.encode.Base16
import sigma.Extensions.ArrayOps
import sigma.Colls
import sigma.ast._
import sigma.data.CGroupElement
import sigma.serialization.ValueSerializer
import sigmastate.crypto.DLogProtocol.DLogProverInput

import java.nio.file.{Files, Paths}
import scala.sys.process._

/**
  * End-to-End Node.js <-> Scala `sigma-state 6.0.3` Differential Parity Spec for `ergo-testnet-kit.js`!
  *
  * Proves that EVERY pure-JS Sigma constant encoder (`SByte`, `SInt`, `SLong`, `SGroupElement`,
  * `Coll[Byte]`, `Coll[Long]`, `Coll[GroupElement]`, `Coll[Coll[Byte]]`) AND Base58Check Ergo
  * address encoder/decoder (P2PK + P2S Testnet & Mainnet) matches official Scala `sigma-state 6.0.3`
  * 100% BYTE-FOR-BYTE!
  */
class TestnetKitParitySpec extends AnyFlatSpec with Matchers {

  "ergo-testnet-kit.js (Zero-Dependency Pure-JS Sigma & Address SDK)" should
    "match official Scala sigma-state 6.0.3 ValueSerializer & ErgoAddressEncoder 100% byte-for-byte via Node.js" in {
      val kitPath = Paths.get("docs", "ergo-testnet-kit.js").toAbsolutePath
      assume(Files.exists(kitPath), s"Skipping Node.js parity test: $kitPath not present")

      val (walletTree, walletBytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.SocialRecoveryWalletScript)
      val (limitTree, limitBytes)   = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.DailyLimitVaultScript)

      val d1 = DLogProverInput.random()
      val d2 = DLogProverInput.random()
      val d3 = DLogProverInput.random()
      val pk1Hex = Base16.encode(CGroupElement(d1.publicImage.value).getEncoded.toArray)
      val pk2Hex = Base16.encode(CGroupElement(d2.publicImage.value).getEncoded.toArray)
      val pk3Hex = Base16.encode(CGroupElement(d3.publicImage.value).getEncoded.toArray)

      val h1 = Blake2b256.hash("ERGO_TESTNET_KIT_HASH_1".getBytes("UTF-8"))
      val h2 = Blake2b256.hash("ERGO_TESTNET_KIT_HASH_2".getBytes("UTF-8"))

      val expectedScala = Map(
        "blake2b" -> Base16.encode(h1),
        "sByte"   -> Base16.encode(ValueSerializer.serialize(ByteConstant(42.toByte))),
        "sInt"    -> Base16.encode(ValueSerializer.serialize(IntConstant(-123456))),
        "sLong"   -> Base16.encode(ValueSerializer.serialize(LongConstant(5_000_000_000L))),
        "sGe"     -> Base16.encode(ValueSerializer.serialize(GroupElementConstant(d1.publicImage.value))),
        "cByte"   -> Base16.encode(ValueSerializer.serialize(ByteArrayConstant(h1))),
        "cLong"   -> Base16.encode(ValueSerializer.serialize(LongArrayConstant(Array(0L, 2L, 2160L, 3_800_000L, -7L)))),
        "cGe"     -> Base16.encode(ValueSerializer.serialize(
          CollectionConstant[SGroupElement.type](
            Colls.fromArray(Array[sigma.GroupElement](CGroupElement(d1.publicImage.value), CGroupElement(d2.publicImage.value), CGroupElement(d3.publicImage.value))),
            SGroupElement
          )
        )),
        "cCollB"  -> Base16.encode(ValueSerializer.serialize(
          CollectionConstant[SCollection[SByte.type]](
            Colls.fromArray(Array(h1.toColl, h2.toColl)),
            SCollection(SByte)
          )
        )),
        "p2sTestWallet" -> SocialRecoveryContracts.p2sAddress(walletTree, mainnet = false),
        "p2sMainWallet" -> SocialRecoveryContracts.p2sAddress(walletTree, mainnet = true),
        "p2sTestLimit"  -> SocialRecoveryContracts.p2sAddress(limitTree, mainnet = false),
        "p2pkTest"      -> P2PKAddress(d1.publicImage)(ErgoAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)).toString,
        "p2pkMain"      -> P2PKAddress(d1.publicImage)(ErgoAddressEncoder(ErgoAddressEncoder.MainnetNetworkPrefix)).toString
      )

      val jsCode =
        s"""const kit = require(process.argv[1]);
           |const out = {
           |  blake2b: kit.toHex(kit.blake2b256('ERGO_TESTNET_KIT_HASH_1')),
           |  sByte: kit.Sigma.encodeByte(42),
           |  sInt: kit.Sigma.encodeInt(-123456),
           |  sLong: kit.Sigma.encodeLong(5000000000n),
           |  sGe: kit.Sigma.encodeGroupElement('$pk1Hex'),
           |  cByte: kit.Sigma.encodeByteArray('${Base16.encode(h1)}'),
           |  cLong: kit.Sigma.encodeLongArray([0n, 2n, 2160n, 3800000n, -7n]),
           |  cGe: kit.Sigma.encodeGroupElementArray(['$pk1Hex', '$pk2Hex', '$pk3Hex']),
           |  cCollB: kit.Sigma.encodeByteArrayColl(['${Base16.encode(h1)}', '${Base16.encode(h2)}']),
           |  p2sTestWallet: kit.encodeP2S('${Base16.encode(walletBytes)}', 'testnet'),
           |  p2sMainWallet: kit.encodeP2S('${Base16.encode(walletBytes)}', 'mainnet'),
           |  p2sTestLimit: kit.encodeP2S('${Base16.encode(limitBytes)}', 'testnet'),
           |  p2pkTest: kit.encodeP2PK('$pk1Hex', 'testnet'),
           |  p2pkMain: kit.encodeP2PK('$pk1Hex', 'mainnet'),
           |  roundtripP2PK: kit.decodeAddress(kit.encodeP2PK('$pk1Hex', 'testnet')).pubKeyHex,
           |  roundtripP2S: kit.decodeAddress(kit.encodeP2S('${Base16.encode(walletBytes)}', 'testnet')).ergoTreeHex
           |};
           |console.log(JSON.stringify(out));
           |""".stripMargin

      val stdout = Seq("node", "-e", jsCode, kitPath.toString).!!.trim
      expectedScala.foreach { case (k, expVal) =>
        val pat = s""""$k":"([^"]+)"""".r
        val got = pat.findFirstMatchIn(stdout).getOrElse(fail(s"Missing key $k in Node output: $stdout")).group(1)
        withClue(s"JS vs Scala mismatch for [$k]: ") {
          got shouldBe expVal
        }
      }
      stdout should include(s""""roundtripP2PK":"$pk1Hex"""")
      stdout should include(s""""roundtripP2S":"${Base16.encode(walletBytes)}"""")
      println(s"[TestnetKitParity] ALL ${expectedScala.size} Pure-JS Sigma & Base58Check encodings matched Scala sigma-state 6.0.3 100% BYTE-FOR-BYTE!")
    }
}
