package ergo.recovery

import org.ergoplatform.ErgoBox.{R4, R5, R6, R7}
import org.ergoplatform._
import org.ergoplatform.validation.ValidationRules
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scorex.crypto.hash.Blake2b256
import scorex.util.{ModifierId, bytesToId}
import sigma.Extensions.ArrayOps
import sigma.{Colls, Header, VersionContext}
import sigma.ast._
import sigma.crypto.CryptoConstants
import sigma.data.{AvlTreeData, CGroupElement, SigmaLeaf}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigmastate.crypto.DLogProtocol.DLogProverInput
import sigmastate.crypto.SigmaProtocolPrivateInput
import sigmastate.eval.CPreHeader

import java.nio.{ByteBuffer, ByteOrder}
import scala.util.{Failure, Success, Try}

class SocialRecoverySpec extends AnyFlatSpec with Matchers {

  private val CostLimit: Long       = 1_000_000L
  private val OneErg: Long          = 1_000_000_000L
  private val DummyTxId: ModifierId = bytesToId(Blake2b256.hash("RECOVERY_DUMMY_TX".getBytes("UTF-8")))

  private def be64(v: Long): Array[Byte] = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

  private def geColl(pts: Seq[sigma.crypto.Platform.Ecp]): Constant[SCollection[SGroupElement.type]] =
    CollectionConstant[SGroupElement.type](Colls.fromArray(pts.map(p => CGroupElement(p): sigma.GroupElement).toArray), SGroupElement)

  private def preHeader(h: Int): CPreHeader =
    CPreHeader(
      version = 3.toByte,
      parentId = Blake2b256.hash(be64(h.toLong)).toColl,
      timestamp = 1765400000000L + h.toLong * 120_000L,
      nBits = 19857408L,
      height = h,
      minerPk = CGroupElement(CryptoConstants.dlogGroup.generator),
      votes = Array[Byte](0, 0, 0).toColl
    )

  private def p2pkTree(dlog: DLogProverInput): ErgoTree =
    ErgoTree.fromProposition(
      ErgoTree.defaultHeaderWithVersion(VersionContext.V6SoftForkVersion),
      dlog.publicImage
    )

  private def verifySpend(
      inputBox: ErgoBox,
      outputs: IndexedSeq[ErgoBoxCandidate],
      height: Int,
      ext: ContextExtension = ContextExtension.empty,
      secrets: Seq[SigmaProtocolPrivateInput[_ <: SigmaLeaf]] = Seq.empty
  ): Try[(Boolean, Long, Int)] = Try {
    VersionContext.withVersions(VersionContext.V6SoftForkVersion, VersionContext.V6SoftForkVersion) {
      val utx = new UnsignedErgoLikeTransaction(
        IndexedSeq(new UnsignedInput(inputBox.id, ext)),
        IndexedSeq.empty,
        outputs
      )
      def ctxFor(tx: ErgoLikeTransactionTemplate[_ <: UnsignedInput]) =
        new ErgoLikeContext(
          AvlTreeData.dummy,
          Colls.emptyColl[Header],
          preHeader(height),
          IndexedSeq.empty,
          IndexedSeq(inputBox),
          tx,
          0,
          ext,
          ValidationRules.currentSettings,
          CostLimit,
          0L,
          VersionContext.V6SoftForkVersion
        )
      val prover     = new SigmaPropProver(secrets)
      val verifier   = new SigmaPropVerifier() { override type CTX = ErgoLikeContext }
      val pres       = prover.prove(inputBox.ergoTree, ctxFor(utx), utx.messageToSign).get
      val pr         = ProverResult(pres.proof, ext)
      val stx        = utx.toSigned(IndexedSeq(pr))
      val (ok, cost) = verifier.verify(inputBox.ergoTree, ctxFor(stx), pr, stx.messageToSign).get
      (ok, cost, pres.proof.length)
    }
  }

  private def assertRejected(res: Try[(Boolean, Long, Int)], label: String): Unit = res match {
    case Success((true, cost, _)) => fail(s"SECURITY FAILURE [$label]: unexpectedly verified true (cost=$cost)")
    case Success((false, _, _))   => ()
    case Failure(_)               => ()
  }

  // =================================================================================================
  // SUITE 1: SocialRecoveryWallet — 2-of-3 Time-Locked Recovery, 1-Block Owner Veto & 0-Sig Finalize
  // =================================================================================================
  "SocialRecoveryWallet (Seedless 2-of-3 Time-Locked Recovery + 1-Block Veto)" should
    "block instant guardian theft, initiate 3-day timelock on 2-of-3, allow 1-block owner veto, and finalize key rotation with 0 sigs after delay" in {
      println("\n=== 1. SOCIAL RECOVERY WALLET (2-of-3 Timelock + 1-Block Owner Veto + 0-Sig Finalize) ===")
      val (tree, bytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.SocialRecoveryWalletScript)
      bytes.length should be < 4096

      val ownerSec   = DLogProverInput.random()
      val newOwner   = DLogProverInput.random()
      val g1         = DLogProverInput.random()
      val g2         = DLogProverInput.random()
      val g3         = DLogProverInput.random()
      val guardians  = Seq(g1.publicImage.value, g2.publicImage.value, g3.publicImage.value)
      val h0         = 3_800_000
      val delayBlks  = 2_160L // ~3 days

      val wBox0 = new ErgoBox(
        100L * OneErg, tree, Colls.emptyColl,
        Map(
          R4 -> GroupElementConstant(ownerSec.publicImage.value),
          R5 -> geColl(guardians),
          R6 -> GroupElementConstant(ownerSec.publicImage.value),
          R7 -> LongArrayConstant(Array(0L, 2L, delayBlks, 0L))
        ),
        DummyTxId, 0.toShort, h0
      )

      // NEGATIVE 1: Rogue 2-of-3 guardians try to steal the 100 ERG directly to their own P2PK -> REJECTED!
      val theftOut = new ErgoBoxCandidate(100L * OneErg - 1_000_000L, p2pkTree(g1), h0 + 10)
      assertRejected(verifySpend(wBox0, IndexedSeq(theftOut), h0 + 10, ContextExtension(Map(0.toByte -> LongConstant(1L))), Seq(g1, g2)), "Instant guardian theft")

      // 1) Legitimate 2-of-3 Guardian Recovery Initiation -> locks 100 ERG for delayBlks!
      val pendingCand = new ErgoBoxCandidate(
        100L * OneErg, tree, h0 + 10, Colls.emptyColl,
        Map(
          R4 -> GroupElementConstant(ownerSec.publicImage.value),
          R5 -> geColl(guardians),
          R6 -> GroupElementConstant(newOwner.publicImage.value),
          R7 -> LongArrayConstant(Array(1L, 2L, delayBlks, h0 + 10L + delayBlks))
        )
      )
      val (okInit, costInit, _) = verifySpend(wBox0, IndexedSeq(pendingCand), h0 + 10, ContextExtension(Map(0.toByte -> LongConstant(1L))), Seq(g1, g3)).get
      okInit shouldBe true
      println(f"[SocialWallet 2-of-3 Init Recovery] ErgoTree=${bytes.length}%4d B | BlockCost=$costInit%4d (${costInit / 10000.0}%.2f%% of 1M)")

      val pendingBox = pendingCand.toBox(DummyTxId, 0.toShort)

      // 2) Owner 1-Block Instant Veto (if guardians were rogue, real owner cancels immediately!)
      val vetoCand = new ErgoBoxCandidate(
        100L * OneErg, tree, h0 + 11, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(ownerSec.publicImage.value), R5 -> geColl(guardians), R6 -> GroupElementConstant(ownerSec.publicImage.value), R7 -> LongArrayConstant(Array(0L, 2L, delayBlks, 0L)))
      )
      val (okVeto, costVeto, _) = verifySpend(pendingBox, IndexedSeq(vetoCand), h0 + 11, ContextExtension(Map(0.toByte -> LongConstant(2L))), Seq(ownerSec)).get
      okVeto shouldBe true
      println(f"[SocialWallet 1-Block Owner Veto]   BlockCost=$costVeto%4d (${costVeto / 10000.0}%.2f%% of 1M)")

      // NEGATIVE 2: Premature 0-sig finalize 1 block before unlockHeight -> REJECTED!
      val finCand = new ErgoBoxCandidate(
        100L * OneErg - 2_000_000L, tree, (h0 + 10L + delayBlks).toInt, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(newOwner.publicImage.value), R5 -> geColl(guardians), R6 -> GroupElementConstant(newOwner.publicImage.value), R7 -> LongArrayConstant(Array(0L, 2L, delayBlks, 0L)))
      )
      assertRejected(verifySpend(pendingBox, IndexedSeq(finCand), (h0 + 10L + delayBlks - 1L).toInt), "Premature recovery finalize")

      // 3) Permissionless 0-Sig Finalize at unlockHeight -> newOwner now controls the 100 ERG wallet!
      val (okFin, costFin, pfFin) = verifySpend(pendingBox, IndexedSeq(finCand), (h0 + 10L + delayBlks).toInt).get
      okFin shouldBe true
      pfFin shouldBe 0
      println(f"[SocialWallet 0-Sig Key Rotation]   Proof=${pfFin}%2d B | BlockCost=$costFin%4d (${costFin / 10000.0}%.2f%% of 1M)")
    }

  // =================================================================================================
  // SUITE 2: DailyLimitVault — Bounded Hot-Device / AI-Agent Spend + Cold Master Override
  // =================================================================================================
  "DailyLimitVault (Capped Hot-Device / AI-Agent Spend + Cold Master Override)" should
    "allow bounded daily spends, block hacked hot-key drain over limit, reset cleanly after 24h window, and allow unlimited cold override" in {
      println("\n=== 2. DAILY LIMIT VAULT (Bounded Hot-Device / AI-Agent Spend + Cold Override) ===")
      val (tree, bytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.DailyLimitVaultScript)
      bytes.length should be < 4096

      val hotSec     = DLogProverInput.random()
      val coldSec    = DLogProverInput.random()
      val h0         = 3_850_000L
      val dailyLimit = 5L * OneErg
      val winBlks    = 720L // ~24h
      val minCarr    = 1_000_000L

      val dBox0 = new ErgoBox(
        100L * OneErg, tree, Colls.emptyColl,
        Map(
          R4 -> GroupElementConstant(hotSec.publicImage.value),
          R5 -> GroupElementConstant(coldSec.publicImage.value),
          R6 -> LongArrayConstant(Array(dailyLimit, winBlks, h0, 0L, minCarr))
        ),
        DummyTxId, 0.toShort, h0.toInt
      )

      // 1) Hot device spends 3 ERG (<= 5 ERG daily limit) -> ALLOWED!
      val succ1 = new ErgoBoxCandidate(
        97L * OneErg, tree, (h0 + 10L).toInt, Colls.emptyColl,
        Map(R4 -> dBox0.additionalRegisters(R4), R5 -> dBox0.additionalRegisters(R5), R6 -> LongArrayConstant(Array(dailyLimit, winBlks, h0, 3L * OneErg, minCarr)))
      )
      val pay1 = new ErgoBoxCandidate(3L * OneErg - 1_000_000L, p2pkTree(DLogProverInput.random()), (h0 + 10L).toInt)
      val (ok1, cost1, _) = verifySpend(dBox0, IndexedSeq(succ1, pay1), (h0 + 10L).toInt, secrets = Seq(hotSec)).get
      ok1 shouldBe true
      println(f"[DailyLimitVault 3/5 ERG Hot Spend] ErgoTree=${bytes.length}%4d B | BlockCost=$cost1%4d (${cost1 / 10000.0}%.2f%% of 1M)")

      val dBox1 = succ1.toBox(DummyTxId, 0.toShort)

      // NEGATIVE 1: Hacked hot device tries to spend another 3 ERG same day (total 6 > 5 ERG limit!) -> REJECTED!
      val badSucc = new ErgoBoxCandidate(
        94L * OneErg, tree, (h0 + 20L).toInt, Colls.emptyColl,
        Map(R4 -> dBox1.additionalRegisters(R4), R5 -> dBox1.additionalRegisters(R5), R6 -> LongArrayConstant(Array(dailyLimit, winBlks, h0, 6L * OneErg, minCarr)))
      )
      assertRejected(verifySpend(dBox1, IndexedSeq(badSucc, pay1), (h0 + 20L).toInt, secrets = Seq(hotSec)), "Exceeding 5 ERG daily hot-key limit")

      // 2) Next day (h0 + 720): rolling window resets automatically -> fresh 5 ERG spend ALLOWED!
      val nextDayH = h0 + winBlks
      val succ2 = new ErgoBoxCandidate(
        92L * OneErg, tree, nextDayH.toInt, Colls.emptyColl,
        Map(R4 -> dBox1.additionalRegisters(R4), R5 -> dBox1.additionalRegisters(R5), R6 -> LongArrayConstant(Array(dailyLimit, winBlks, nextDayH, 5L * OneErg, minCarr)))
      )
      val pay2 = new ErgoBoxCandidate(5L * OneErg - 1_000_000L, p2pkTree(DLogProverInput.random()), nextDayH.toInt)
      val (ok2, cost2, _) = verifySpend(dBox1, IndexedSeq(succ2, pay2), nextDayH.toInt, secrets = Seq(hotSec)).get
      ok2 shouldBe true
      println(f"[DailyLimitVault Next-Day Reset]    5 ERG Fresh Window | BlockCost=$cost2%4d (${cost2 / 10000.0}%.2f%% of 1M)")

      // 3) Cold Master Key sweeps full 97 ERG instantaneously (mode == 1L) -> ALLOWED!
      val coldSweep = new ErgoBoxCandidate(97L * OneErg - 1_000_000L, p2pkTree(coldSec), (h0 + 25L).toInt)
      val (okCold, costCold, _) = verifySpend(dBox1, IndexedSeq(coldSweep), (h0 + 25L).toInt, ContextExtension(Map(0.toByte -> LongConstant(1L))), Seq(coldSec)).get
      okCold shouldBe true
      println(f"[DailyLimitVault Cold Override]     Full 97 ERG Sweep | BlockCost=$costCold%4d (${costCold / 10000.0}%.2f%% of 1M)")
    }
}
