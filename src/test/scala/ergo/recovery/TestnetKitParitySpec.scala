package ergo.recovery

import org.ergoplatform._
import org.ergoplatform.validation.ValidationRules
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scorex.crypto.hash.Blake2b256
import scorex.util.encode.Base16
import sigma.Extensions.ArrayOps
import sigma.ast._
import sigma.crypto.CryptoConstants
import sigma.data.{AvlTreeData, CGroupElement}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigma.serialization.{ErgoTreeSerializer, ValueSerializer}
import sigma.{Colls, Header, VersionContext}
import sigmastate.crypto.DLogProtocol.DLogProverInput
import sigmastate.eval.CPreHeader

import java.nio.file.{Files, Paths}
import scala.sys.process._

/**
  * End-to-End Node.js <-> Scala `sigma-state 6.0.3` Differential Parity & Spend-Tx Verification Spec
  * for `ergo-testnet-kit.js` v1.2.0!
  */
class TestnetKitParitySpec extends AnyFlatSpec with Matchers {

  private def preHeader(h: Int): CPreHeader =
    CPreHeader(
      version = 3.toByte,
      parentId = Blake2b256.hash(s"HDR_$h".getBytes("UTF-8")).toColl,
      timestamp = 1765400000000L + h.toLong * 120_000L,
      nBits = 19857408L,
      height = h,
      minerPk = CGroupElement(CryptoConstants.dlogGroup.generator),
      votes = Array[Byte](0, 0, 0).toColl
    )

  private def verifyJsSpend(
      box: ErgoBox,
      outputsSpec: Seq[(Long, String, Map[ErgoBox.NonMandatoryRegisterId, EvaluatedValue[_ <: SType]])],
      extMap: Map[Byte, EvaluatedValue[_ <: SType]],
      height: Int,
      signers: Seq[DLogProverInput]
  ): (Long, Int) = VersionContext.withVersions(VersionContext.V6SoftForkVersion, VersionContext.V6SoftForkVersion) {
    val ext = ContextExtension(extMap)
    val outs = outputsSpec.map { case (v, hexTree, regs) =>
      val ot = ErgoTreeSerializer.DefaultSerializer.deserializeErgoTree(Base16.decode(hexTree).get)
      new ErgoBoxCandidate(v, ot, height, Colls.emptyColl, regs)
    }.toIndexedSeq
    val utx = new UnsignedErgoLikeTransaction(IndexedSeq(new UnsignedInput(box.id, ext)), IndexedSeq.empty, outs)
    def ctxFor(tx: ErgoLikeTransactionTemplate[_ <: UnsignedInput]) =
      new ErgoLikeContext(
        AvlTreeData.dummy, Colls.emptyColl[Header], preHeader(height),
        IndexedSeq.empty, IndexedSeq(box), tx, 0, ext,
        ValidationRules.currentSettings, 1_000_000L, 0L, VersionContext.V6SoftForkVersion
      )
    val prover   = new SigmaPropProver(signers)
    val verifier = new SigmaPropVerifier() { override type CTX = ErgoLikeContext }
    val pres     = prover.prove(box.ergoTree, ctxFor(utx), utx.messageToSign).get
    val pr       = ProverResult(pres.proof, ext)
    val stx      = utx.toSigned(IndexedSeq(pr))
    val (ok, cost) = verifier.verify(box.ergoTree, ctxFor(stx), pr, stx.messageToSign).get
    ok shouldBe true
    (cost, pres.proof.length)
  }

  private def decodeRegMap(raw: Map[String, String]): Map[ErgoBox.NonMandatoryRegisterId, EvaluatedValue[_ <: SType]] = {
    val keyMap: Map[String, ErgoBox.NonMandatoryRegisterId] = Map(
      "R4" -> ErgoBox.R4, "R5" -> ErgoBox.R5, "R6" -> ErgoBox.R6,
      "R7" -> ErgoBox.R7, "R8" -> ErgoBox.R8, "R9" -> ErgoBox.R9
    )
    raw.map { case (k, hex) =>
      keyMap(k) -> ValueSerializer.deserialize(Base16.decode(hex).get).asInstanceOf[EvaluatedValue[_ <: SType]]
    }
  }

  "ergo-testnet-kit.js v1.2.1" should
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
           |const cLong = kit.Sigma.encodeLongArray([0n, 2n, 2160n, 3800000n, -7n]);
           |const out = {
           |  blake2b: kit.toHex(kit.blake2b256('ERGO_TESTNET_KIT_HASH_1')),
           |  sByte: kit.Sigma.encodeByte(42),
           |  sInt: kit.Sigma.encodeInt(-123456),
           |  sLong: kit.Sigma.encodeLong(5000000000n),
           |  sGe: kit.Sigma.encodeGroupElement('$pk1Hex'),
           |  cByte: kit.Sigma.encodeByteArray('${Base16.encode(h1)}'),
           |  cLong: cLong,
           |  cGe: kit.Sigma.encodeGroupElementArray(['$pk1Hex', '$pk2Hex', '$pk3Hex']),
           |  cCollB: kit.Sigma.encodeByteArrayColl(['${Base16.encode(h1)}', '${Base16.encode(h2)}']),
           |  p2sTestWallet: kit.encodeP2S('${Base16.encode(walletBytes)}', 'testnet'),
           |  p2sMainWallet: kit.encodeP2S('${Base16.encode(walletBytes)}', 'mainnet'),
           |  p2sTestLimit: kit.encodeP2S('${Base16.encode(limitBytes)}', 'testnet'),
           |  p2pkTest: kit.encodeP2PK('$pk1Hex', 'testnet'),
           |  p2pkMain: kit.encodeP2PK('$pk1Hex', 'mainnet'),
           |  roundtripP2PK: kit.decodeAddress(kit.encodeP2PK('$pk1Hex', 'testnet')).pubKeyHex,
           |  roundtripP2S: kit.decodeAddress(kit.encodeP2S('${Base16.encode(walletBytes)}', 'testnet')).ergoTreeHex,
           |  decLongArr: kit.Sigma.decodeLongArray(cLong).map(x => x.toString()).join(',')
           |};
           |console.log(JSON.stringify(out));
           |""".stripMargin

      val stdout = Seq("node", "-e", jsCode, kitPath.toString).!!.trim
      expectedScala.foreach { case (k, expVal) =>
        val pat = s""""$k":"([^"]+)"""".r
        val got = pat.findFirstMatchIn(stdout).getOrElse(fail(s"Missing key $k in Node output: $stdout")).group(1)
        withClue(s"JS vs Scala mismatch for [$k]: ") { got shouldBe expVal }
      }
      stdout should include(s""""roundtripP2PK":"$pk1Hex"""")
      stdout should include(s""""roundtripP2S":"${Base16.encode(walletBytes)}"""")
      stdout should include(""""decLongArr":"0,2,2160,3800000,-7"""")
      println(s"[TestnetKitParity] ALL ${expectedScala.size} Pure-JS Sigma & Base58Check encodings + decoders matched Scala sigma-state 6.0.3 100% BYTE-FOR-BYTE!")
    }

  it should "build 1-click DailyLimitVault (Hot Spend + Cold Sweep) & SocialRecoveryWallet (1-Block Veto + 0-Sig Finalize) EIP-12 txs verified by Scala SigmaPropVerifier 6.0.3" in {
    val kitPath = Paths.get("docs", "ergo-testnet-kit.js").toAbsolutePath
    assume(Files.exists(kitPath), s"Skipping Node.js spend verifier test: $kitPath not present")

    val (walletTree, walletBytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.SocialRecoveryWalletScript)
    val (limitTree, limitBytes)   = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.DailyLimitVaultScript)
    val hotSec  = DLogProverInput.random()
    val coldSec = DLogProverInput.random()
    val g2Sec   = DLogProverInput.random()
    val g3Sec   = DLogProverInput.random()
    val hotPk   = Base16.encode(CGroupElement(hotSec.publicImage.value).getEncoded.toArray)
    val coldPk  = Base16.encode(CGroupElement(coldSec.publicImage.value).getEncoded.toArray)
    val g2Pk    = Base16.encode(CGroupElement(g2Sec.publicImage.value).getEncoded.toArray)
    val g3Pk    = Base16.encode(CGroupElement(g3Sec.publicImage.value).getEncoded.toArray)
    val recipAddr = P2PKAddress(coldSec.publicImage)(ErgoAddressEncoder(ErgoAddressEncoder.TestnetNetworkPrefix)).toString

    val startH = 666500
    val spendH = 666510
    val finH   = startH + 2160

    val dailyBox = new ErgoBox(
      value = 100_000_000L,
      ergoTree = limitTree,
      additionalTokens = Colls.emptyColl,
      additionalRegisters = Map(
        ErgoBox.R4 -> GroupElementConstant(hotSec.publicImage.value),
        ErgoBox.R5 -> GroupElementConstant(coldSec.publicImage.value),
        ErgoBox.R6 -> LongArrayConstant(Array(50_000_000L, 720L, startH.toLong, 0L, 1_000_000L))
      ),
      transactionId = scorex.util.ModifierId @@ ("11" * 32),
      index = 0.toShort,
      creationHeight = startH
    )

    val jsSpendCode =
      s"""const kit = require(process.argv[1]);
         |const dailyBox = {
         |  boxId: '${Base16.encode(dailyBox.id)}', transactionId: '${"11" * 32}', index: 0,
         |  ergoTree: '${Base16.encode(limitBytes)}', creationHeight: $startH, value: '100000000', assets: [],
         |  additionalRegisters: {
         |    R4: { serializedValue: kit.Sigma.encodeGroupElement('$hotPk') },
         |    R5: { serializedValue: kit.Sigma.encodeGroupElement('$coldPk') },
         |    R6: { serializedValue: kit.Sigma.encodeLongArray([50000000n, 720n, ${startH}n, 0n, 1000000n]) }
         |  }
         |};
         |const hotTx = kit.buildEip12DailyHotSpendTx({ vaultBox: dailyBox, spendNanoErg: 20000000n, recipientAddress: '$recipAddr', creationHeight: $spendH });
         |const coldTx = kit.buildEip12DailyColdSweepTx({ vaultBox: dailyBox, recipientAddress: '$recipAddr', creationHeight: $spendH });
         |const socialBox = {
         |  boxId: '${"22" * 32}', transactionId: '${"22" * 32}', index: 0,
         |  ergoTree: '${Base16.encode(walletBytes)}', creationHeight: $startH, value: '100000000', assets: [],
         |  additionalRegisters: {
         |    R4: kit.Sigma.encodeGroupElement('$hotPk'),
         |    R5: kit.Sigma.encodeGroupElementArray(['$coldPk', '$g2Pk', '$g3Pk']),
         |    R6: kit.Sigma.encodeGroupElement('$g2Pk'),
         |    R7: kit.Sigma.encodeLongArray([1n, 2n, 2160n, ${finH}n])
         |  }
         |};
         |const vetoTx = kit.buildEip12SocialOwnerTx({ walletBox: socialBox, recipientAddress: '$recipAddr', creationHeight: $spendH, vetoMode: true });
         |const finTx  = kit.buildEip12SocialFinalizeTx({ walletBox: socialBox, creationHeight: $finH });
         |console.log(JSON.stringify({
         |  kitVer: kit.VERSION,
         |  pubNode: kit.DEFAULT_PUBLIC_NODE,
         |  hasByTok: String(typeof kit.fetchUnspentByTokenId === 'function'),
         |  hotExt0: hotTx.inputs[0].extension['0'],
         |  hotOut0Val: hotTx.outputs[0].value,
         |  hotOut0R6: hotTx.outputs[0].additionalRegisters.R6,
         |  hotOut1Val: hotTx.outputs[1].value,
         |  hotOut1Tree: hotTx.outputs[1].ergoTree,
         |  hotOut2Val: hotTx.outputs[2].value,
         |  hotOut2Tree: hotTx.outputs[2].ergoTree,
         |  coldExt0: coldTx.inputs[0].extension['0'],
         |  coldOut0Val: coldTx.outputs[0].value,
         |  coldOut0Tree: coldTx.outputs[0].ergoTree,
         |  vetoExt0: vetoTx.inputs[0].extension['0'],
         |  vetoOut0Val: vetoTx.outputs[0].value,
         |  vetoOut0R6: vetoTx.outputs[0].additionalRegisters.R6,
         |  vetoOut0R7: vetoTx.outputs[0].additionalRegisters.R7,
         |  finExt0: finTx.inputs[0].extension['0'],
         |  finOut0Val: finTx.outputs[0].value,
         |  finOut0R4: finTx.outputs[0].additionalRegisters.R4,
         |  finOut0R6: finTx.outputs[0].additionalRegisters.R6,
         |  finOut0R7: finTx.outputs[0].additionalRegisters.R7
         |}));""".stripMargin

    val jsOut = Seq("node", "-e", jsSpendCode, kitPath.toString).!!.trim
    def field(k: String): String = s""""$k":"([^"]+)"""".r.findFirstMatchIn(jsOut).get.group(1)
    field("kitVer") shouldBe "1.2.1"
    field("pubNode") shouldBe "http://176.9.15.237:9052"
    field("hasByTok") shouldBe "true"

    val (cHot, _) = verifyJsSpend(
      box = dailyBox,
      outputsSpec = Seq(
        (field("hotOut0Val").toLong, Base16.encode(limitBytes), decodeRegMap(Map(
          "R4" -> Base16.encode(ValueSerializer.serialize(GroupElementConstant(hotSec.publicImage.value))),
          "R5" -> Base16.encode(ValueSerializer.serialize(GroupElementConstant(coldSec.publicImage.value))),
          "R6" -> field("hotOut0R6")
        ))),
        (field("hotOut1Val").toLong, field("hotOut1Tree"), Map.empty),
        (field("hotOut2Val").toLong, field("hotOut2Tree"), Map.empty)
      ),
      extMap = Map(0.toByte -> ValueSerializer.deserialize(Base16.decode(field("hotExt0")).get).asInstanceOf[EvaluatedValue[_ <: SType]]),
      height = spendH,
      signers = Seq(hotSec)
    )

    val (cCold, _) = verifyJsSpend(
      box = dailyBox,
      outputsSpec = Seq(
        (field("coldOut0Val").toLong, field("coldOut0Tree"), Map.empty),
        (field("hotOut2Val").toLong, field("hotOut2Tree"), Map.empty)
      ),
      extMap = Map(0.toByte -> ValueSerializer.deserialize(Base16.decode(field("coldExt0")).get).asInstanceOf[EvaluatedValue[_ <: SType]]),
      height = spendH,
      signers = Seq(coldSec)
    )

    val socialBox = new ErgoBox(
      value = 100_000_000L,
      ergoTree = walletTree,
      additionalTokens = Colls.emptyColl,
      additionalRegisters = Map(
        ErgoBox.R4 -> GroupElementConstant(hotSec.publicImage.value),
        ErgoBox.R5 -> CollectionConstant[SGroupElement.type](
          Colls.fromArray(Array[sigma.GroupElement](CGroupElement(coldSec.publicImage.value), CGroupElement(g2Sec.publicImage.value), CGroupElement(g3Sec.publicImage.value))),
          SGroupElement
        ),
        ErgoBox.R6 -> GroupElementConstant(g2Sec.publicImage.value),
        ErgoBox.R7 -> LongArrayConstant(Array(1L, 2L, 2160L, finH.toLong))
      ),
      transactionId = scorex.util.ModifierId @@ ("22" * 32),
      index = 0.toShort,
      creationHeight = startH
    )
    val (cVeto, _) = verifyJsSpend(
      box = socialBox,
      outputsSpec = Seq(
        (field("vetoOut0Val").toLong, Base16.encode(walletBytes), decodeRegMap(Map(
          "R4" -> Base16.encode(ValueSerializer.serialize(GroupElementConstant(hotSec.publicImage.value))),
          "R5" -> Base16.encode(ValueSerializer.serialize(socialBox.additionalRegisters(ErgoBox.R5))),
          "R6" -> field("vetoOut0R6"),
          "R7" -> field("vetoOut0R7")
        ))),
        (field("hotOut2Val").toLong, field("hotOut2Tree"), Map.empty)
      ),
      extMap = Map(0.toByte -> ValueSerializer.deserialize(Base16.decode(field("vetoExt0")).get).asInstanceOf[EvaluatedValue[_ <: SType]]),
      height = spendH,
      signers = Seq(hotSec)
    )

    val (cFin, finProofLen) = verifyJsSpend(
      box = socialBox,
      outputsSpec = Seq(
        (field("finOut0Val").toLong, Base16.encode(walletBytes), decodeRegMap(Map(
          "R4" -> field("finOut0R4"),
          "R5" -> Base16.encode(ValueSerializer.serialize(socialBox.additionalRegisters(ErgoBox.R5))),
          "R6" -> field("finOut0R6"),
          "R7" -> field("finOut0R7")
        ))),
        (field("hotOut2Val").toLong, field("hotOut2Tree"), Map.empty)
      ),
      extMap = Map(0.toByte -> ValueSerializer.deserialize(Base16.decode(field("finExt0")).get).asInstanceOf[EvaluatedValue[_ <: SType]]),
      height = finH,
      signers = Seq.empty
    )
    finProofLen shouldBe 0
    println(s"[TestnetKitSpendParity] ALL 4 JS-built EIP-12 P2S txs PASSED Scala SigmaPropVerifier 6.0.3! (HotSpend=$cHot, ColdSweep=$cCold, 1-BlockVeto=$cVeto, 0-SigFinalize=$cFin [proof=${finProofLen}B])")
  }
}
