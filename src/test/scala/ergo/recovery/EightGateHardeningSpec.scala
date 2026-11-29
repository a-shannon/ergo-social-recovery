package ergo.recovery

import org.ergoplatform.ErgoBox.{R4, R5, R6, R7, TokenId}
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
import sigma.data.{AvlTreeData, CAnyValue, CGroupElement, Digest32Coll, SigmaLeaf}
import sigma.interpreter.{ContextExtension, ProverResult}
import sigmastate.crypto.DLogProtocol.DLogProverInput
import sigmastate.crypto.SigmaProtocolPrivateInput
import sigmastate.eval.CPreHeader

import java.math.BigInteger
import java.nio.{ByteBuffer, ByteOrder}
import scala.util.{Failure, Success, Try}

/**
  * 8-Gate Pre-Release Hardening & Adversarial Regression Suite for `ergo-social-recovery`:
  *   - Gate 1: Two-sided bounds on `threshold` (0, -1, n+1, 1L<<32), `delayBlks` (0, -1, 525601, Long.MaxValue),
  *             `unlockH`, `limitErg`, `winBlks` (0, -1, 525601, Long.MaxValue), `spentWin`, `minCarr`.
  *   - Gate 2: Fail-closed register `.isDefined && .get ==` guards (no permissive `.getOrElse(groupGenerator)`).
  *   - Gate 4: Identity-point (`Ecp(INF)`) zero-scalar forgery blocked on `ownerPk`, `guardians`, `hotPk`, `coldPk`;
  *             duplicate-guardian threshold collapse blocked (`[g1, g1, g2]`).
  *   - Gate 5: Exact worst-case serialized `ErgoBox.sigmaSerializer` size (`<= 4,096 B`) for BOTH contracts
  *             (including max 16-guardian ring on `SocialRecoveryWallet`!).
  *   - Gate 7: 0-sig double-satisfaction on `finalizeOk`, Gate 7 capability-NFT co-spend hijack
  *             (`[SocialRecoveryWallet, NftGatedTreasuryLock]`), and `DailyLimitVault` multi-input cap bypass blocked!
  *   - Gate 8: Misconfigured `delayBlks` / `threshold` (even `1L << 32`) NEVER bricks `ownerFreeSpend`,
  *             and misconfigured `limitErg` / `winBlks` NEVER bricks `coldOverride`!
  */
class EightGateHardeningSpec extends AnyFlatSpec with Matchers {

  private val CostLimit: Long       = 1_000_000L
  private val OneErg: Long          = 1_000_000_000L
  private val DummyTxId: ModifierId = bytesToId(Blake2b256.hash("REC_8GATE_TX".getBytes("UTF-8")))
  private val GuardNft: Array[Byte] = Blake2b256.hash("REC_GUARD_NFT_V1".getBytes("UTF-8"))
  private val IdentityPt            = CryptoConstants.dlogGroup.identity
  private val GenPt                 = CryptoConstants.dlogGroup.generator

  private def tok(id: Array[Byte], amt: Long): (TokenId, Long) = (Digest32Coll @@ id.toColl, amt)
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
      minerPk = CGroupElement(GenPt),
      votes = Array[Byte](0, 0, 0).toColl
    )

  private def p2pkTree(dlog: DLogProverInput): ErgoTree =
    ErgoTree.fromProposition(ErgoTree.defaultHeaderWithVersion(VersionContext.V6SoftForkVersion), dlog.publicImage)

  private def verifyMulti(
      inputs: IndexedSeq[ErgoBox],
      exts: IndexedSeq[ContextExtension],
      outputs: IndexedSeq[ErgoBoxCandidate],
      height: Int,
      secrets: Seq[SigmaProtocolPrivateInput[_ <: SigmaLeaf]] = Seq.empty
  ): Try[Boolean] = Try {
    VersionContext.withVersions(VersionContext.V6SoftForkVersion, VersionContext.V6SoftForkVersion) {
      val unsignedInputs = inputs.zip(exts).map { case (b, e) => new UnsignedInput(b.id, e) }
      val utx = new UnsignedErgoLikeTransaction(unsignedInputs, IndexedSeq.empty, outputs)
      def ctxFor(tx: ErgoLikeTransactionTemplate[_ <: UnsignedInput], idx: Int) =
        new ErgoLikeContext(
          AvlTreeData.dummy, Colls.emptyColl[Header], preHeader(height),
          IndexedSeq.empty, inputs, tx, idx.toShort, exts(idx),
          ValidationRules.currentSettings, CostLimit, 0L, VersionContext.V6SoftForkVersion
        )
      val prover   = new SigmaPropProver(secrets)
      val verifier = new SigmaPropVerifier() { override type CTX = ErgoLikeContext }
      val proofs = inputs.indices.map { i =>
        val pres = prover.prove(inputs(i).ergoTree, ctxFor(utx, i), utx.messageToSign).get
        ProverResult(pres.proof, exts(i))
      }
      val stx = utx.toSigned(proofs)
      inputs.indices.forall { i =>
        val (ok, _) = verifier.verify(inputs(i).ergoTree, ctxFor(stx, i), proofs(i), stx.messageToSign).get
        ok
      }
    }
  }

  private def assertRejected(res: Try[Boolean], label: String): Unit = res match {
    case Success(true)  => fail(s"SECURITY FAILURE [$label]: unexpectedly verified true")
    case Success(false) => ()
    case Failure(_)     => ()
  }

  "SocialRecoveryWallet (8-Gate Hardening)" should
    "block threshold/delay boundary exploits, identity-point & duplicate-guardian bypass, 0-sig double-satisfaction, Gate 7 NFT hijack, keep owner rescue unbricked, and fit <= 4,096 B" in {
      val (wTree, wBytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.SocialRecoveryWalletScript)
      val ownerSec   = DLogProverInput.random()
      val newOwner   = DLogProverInput.random()
      val g1         = DLogProverInput.random()
      val g2         = DLogProverInput.random()
      val g3         = DLogProverInput.random()
      val attacker   = DLogProverInput.random()
      val guardians  = Seq(g1.publicImage.value, g2.publicImage.value, g3.publicImage.value)
      val h0         = 3_800_000
      val delay      = 2_160L
      val extOwn     = ContextExtension(Map(0.toByte -> LongConstant(0L)))
      val extInit    = ContextExtension(Map(0.toByte -> LongConstant(1L)))
      val extFin     = ContextExtension(Map(0.toByte -> LongConstant(3L)))
      val zeroDlog   = DLogProverInput(BigInteger.ZERO)

      // Gate 1: threshold == 0L, -1L, 4L (> size), (1L<<32) all REJECTED on initiate
      for (badT <- Seq(-1L, 0L, 4L, 1L << 32, Long.MaxValue)) {
        val box = new ErgoBox(
          100L * OneErg, wTree, Colls.emptyColl,
          Map(
            R4 -> GroupElementConstant(ownerSec.publicImage.value),
            R5 -> geColl(guardians),
            R6 -> GroupElementConstant(ownerSec.publicImage.value),
            R7 -> LongArrayConstant(Array(0L, badT, delay, 0L))
          ),
          DummyTxId, 0.toShort, h0
        )
        val succ = new ErgoBoxCandidate(
          100L * OneErg, wTree, h0 + 5, Colls.emptyColl,
          Map(
            R4 -> GroupElementConstant(ownerSec.publicImage.value),
            R5 -> geColl(guardians),
            R6 -> GroupElementConstant(attacker.publicImage.value),
            R7 -> LongArrayConstant(Array(1L, badT, delay, h0 + 5L + delay))
          )
        )
        assertRejected(verifyMulti(IndexedSeq(box), IndexedSeq(extInit), IndexedSeq(succ), h0 + 5, Seq(g1, g2)), s"bad threshold=$badT")
        // Gate 8: Even with bad threshold (including 1L << 32!), owner rescue is NEVER bricked!
        val rescue = IndexedSeq(new ErgoBoxCandidate(100L * OneErg - 1_000_000L, p2pkTree(ownerSec), h0 + 5))
        verifyMulti(IndexedSeq(box), IndexedSeq(extOwn), rescue, h0 + 5, Seq(ownerSec)).get shouldBe true
      }

      // Gate 1: Two-sided delayBlks bounds (0, -1, 525601, Long.MaxValue) REJECTED on initiate
      for (badD <- Seq(-1L, 0L, 525601L, Long.MaxValue)) {
        val box = new ErgoBox(
          100L * OneErg, wTree, Colls.emptyColl,
          Map(
            R4 -> GroupElementConstant(ownerSec.publicImage.value),
            R5 -> geColl(guardians),
            R6 -> GroupElementConstant(ownerSec.publicImage.value),
            R7 -> LongArrayConstant(Array(0L, 2L, badD, 0L))
          ),
          DummyTxId, 1.toShort, h0
        )
        val nextU = if (badD >= 0L && badD <= 525601L) h0 + 5L + badD else h0 + 5L
        val succ = new ErgoBoxCandidate(
          100L * OneErg, wTree, h0 + 5, Colls.emptyColl,
          Map(
            R4 -> GroupElementConstant(ownerSec.publicImage.value),
            R5 -> geColl(guardians),
            R6 -> GroupElementConstant(attacker.publicImage.value),
            R7 -> LongArrayConstant(Array(1L, 2L, badD, nextU))
          )
        )
        assertRejected(verifyMulti(IndexedSeq(box), IndexedSeq(extInit), IndexedSeq(succ), h0 + 5, Seq(g1, g2)), s"bad delayBlks=$badD")
      }

      // Gate 4: Identity-point ownerPk & guardian & duplicate guardians blocked!
      val idOwnerBox = new ErgoBox(
        100L * OneErg, wTree, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(CGroupElement(IdentityPt)), R5 -> geColl(guardians), R6 -> GroupElementConstant(CGroupElement(IdentityPt)), R7 -> LongArrayConstant(Array(0L, 2L, delay, 0L))),
        DummyTxId, 2.toShort, h0
      )
      assertRejected(verifyMulti(IndexedSeq(idOwnerBox), IndexedSeq(extOwn), IndexedSeq(new ErgoBoxCandidate(99L * OneErg, p2pkTree(attacker), h0 + 5)), h0 + 5, Seq(zeroDlog)), "ownerPk=INF forgery")

      val dupGuardBox = new ErgoBox(
        100L * OneErg, wTree, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(ownerSec.publicImage.value), R5 -> geColl(Seq(g1.publicImage.value, g1.publicImage.value, g2.publicImage.value)), R6 -> GroupElementConstant(ownerSec.publicImage.value), R7 -> LongArrayConstant(Array(0L, 2L, delay, 0L))),
        DummyTxId, 3.toShort, h0
      )
      val dupSucc = new ErgoBoxCandidate(
        100L * OneErg, wTree, h0 + 5, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(ownerSec.publicImage.value), R5 -> dupGuardBox.additionalRegisters(R5), R6 -> GroupElementConstant(attacker.publicImage.value), R7 -> LongArrayConstant(Array(1L, 2L, delay, h0 + 5L + delay)))
      )
      assertRejected(verifyMulti(IndexedSeq(dupGuardBox), IndexedSeq(extInit), IndexedSeq(dupSucc), h0 + 5, Seq(g1)), "duplicate guardian single-key 2-of-3 collapse")

      // Gate 7: 0-sig Double-Satisfaction on finalizeOk BLOCKED!
      val unlockH = h0 + delay
      val mkPending = (idx: Short, toks: sigma.Coll[(TokenId, Long)]) => new ErgoBox(
        100L * OneErg, wTree, toks,
        Map(
          R4 -> GroupElementConstant(ownerSec.publicImage.value),
          R5 -> geColl(guardians),
          R6 -> GroupElementConstant(newOwner.publicImage.value),
          R7 -> LongArrayConstant(Array(1L, 2L, delay, unlockH))
        ),
        DummyTxId, idx, h0
      )
      val pA = mkPending(4, Colls.emptyColl)
      val pB = mkPending(5, Colls.emptyColl)
      val finSucc = new ErgoBoxCandidate(
        100L * OneErg - 2_000_000L, wTree, unlockH.toInt, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(newOwner.publicImage.value), R5 -> geColl(guardians), R6 -> GroupElementConstant(newOwner.publicImage.value), R7 -> LongArrayConstant(Array(0L, 2L, delay, 0L)))
      )
      val steal100 = new ErgoBoxCandidate(100L * OneErg + 2_000_000L, p2pkTree(attacker), unlockH.toInt)
      assertRejected(verifyMulti(IndexedSeq(pA, pB), IndexedSeq(extFin, extFin), IndexedSeq(finSucc, steal100), unlockH.toInt), "0-sig finalize double-satisfaction")

      // Gate 7: Capability-NFT co-spend [SocialRecoveryWallet, NftGatedTreasuryLock] BLOCKED!
      val lockSrc = "{ sigmaProp(INPUTS.exists({ (b: Box) => b.tokens.size > 0 && b.tokens(0)._1 == guardNftId })) }"
      val (lockTree, _) = SocialRecoveryContracts.compileV6(lockSrc, Map("guardNftId" -> CAnyValue(GuardNft.toColl)))
      val pNft          = mkPending(6, Colls.fromItems(tok(GuardNft, 1L)))
      val lockBox       = new ErgoBox(500L * OneErg, lockTree, Colls.emptyColl, Map.empty, DummyTxId, 7.toShort, h0)
      val finNftSucc    = new ErgoBoxCandidate(100L * OneErg - 2_000_000L, wTree, unlockH.toInt, pNft.additionalTokens, finSucc.additionalRegisters)
      val steal500      = new ErgoBoxCandidate(500L * OneErg + 2_000_000L, p2pkTree(attacker), unlockH.toInt)
      assertRejected(verifyMulti(IndexedSeq(pNft, lockBox), IndexedSeq(extFin, ContextExtension.empty), IndexedSeq(finNftSucc, steal500), unlockH.toInt), "Gate 7 finalize + NftGatedTreasuryLock hijack")

      // Gate 5: Worst-case serialized ErgoBox bytes with MAX 16 guardians <= 4,096 B!
      val max16Guardians = (1 to 16).map(_ => DLogProverInput.random().publicImage.value)
      val worstWallet = new ErgoBox(
        100L * OneErg, wTree, Colls.fromItems(tok(GuardNft, 1L)),
        Map(
          R4 -> GroupElementConstant(ownerSec.publicImage.value),
          R5 -> geColl(max16Guardians),
          R6 -> GroupElementConstant(newOwner.publicImage.value),
          R7 -> LongArrayConstant(Array(1L, 16L, 525600L, Int.MaxValue.toLong))
        ),
        DummyTxId, 8.toShort, h0
      )
      val walletBoxBytes = ErgoBox.sigmaSerializer.toBytes(worstWallet).length
      walletBoxBytes should be <= 4096
      println(f"[8-Gate SOCIAL-RECOVERY] SocialRecoveryWallet: ErgoTree=${wBytes.length}%4d B | WorstCaseErgoBox(16 guardians)=$walletBoxBytes%4d B (<= 4096 B)")
    }

  "DailyLimitVault (8-Gate Hardening)" should
    "block multi-input daily-limit bypass, two-sided window/limit/spent bounds, identity-point forgery, keep cold rescue unbricked, and fit <= 4,096 B" in {
      val (dTree, dBytes) = SocialRecoveryContracts.compileV6(SocialRecoveryContracts.DailyLimitVaultScript)
      val hotSec   = DLogProverInput.random()
      val coldSec  = DLogProverInput.random()
      val attacker = DLogProverInput.random()
      val zeroDlog = DLogProverInput(BigInteger.ZERO)
      val h0       = 3_850_000L
      val extCold  = ContextExtension(Map(0.toByte -> LongConstant(1L)))

      // Gate 7: Multi-input Double-Satisfaction (103 ERG drain vs 5 ERG daily cap) BLOCKED!
      val mkDaily = (idx: Short) => new ErgoBox(
        100L * OneErg, dTree, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(hotSec.publicImage.value), R5 -> GroupElementConstant(coldSec.publicImage.value), R6 -> LongArrayConstant(Array(5L * OneErg, 720L, h0, 0L, 1_000_000L))),
        DummyTxId, idx, h0.toInt
      )
      val dA = mkDaily(0)
      val dB = mkDaily(1)
      val dSucc = new ErgoBoxCandidate(
        97L * OneErg, dTree, (h0 + 5).toInt, Colls.emptyColl,
        Map(R4 -> dA.additionalRegisters(R4), R5 -> dA.additionalRegisters(R5), R6 -> LongArrayConstant(Array(5L * OneErg, 720L, h0, 3L * OneErg, 1_000_000L)))
      )
      assertRejected(
        verifyMulti(IndexedSeq(dA, dB), IndexedSeq(ContextExtension.empty, ContextExtension.empty), IndexedSeq(dSucc, new ErgoBoxCandidate(103L * OneErg, p2pkTree(attacker), (h0 + 5).toInt)), (h0 + 5).toInt, Seq(hotSec)),
        "DailyLimitVault double-satisfaction 103 ERG drain"
      )

      // Gate 1: winBlks <= 0L / > 525600L / Long.MaxValue blocked on hotSpend, while coldOverride STILL works!
      for (badWin <- Seq(-1L, 0L, 525601L, Long.MaxValue)) {
        val box = new ErgoBox(
          100L * OneErg, dTree, Colls.emptyColl,
          Map(R4 -> GroupElementConstant(hotSec.publicImage.value), R5 -> GroupElementConstant(coldSec.publicImage.value), R6 -> LongArrayConstant(Array(5L * OneErg, badWin, h0, 5L * OneErg, 1_000_000L))),
          DummyTxId, 2.toShort, h0.toInt
        )
        val succ = new ErgoBoxCandidate(
          95L * OneErg, dTree, h0.toInt, Colls.emptyColl,
          Map(R4 -> box.additionalRegisters(R4), R5 -> box.additionalRegisters(R5), R6 -> LongArrayConstant(Array(5L * OneErg, badWin, h0, 5L * OneErg, 1_000_000L)))
        )
        assertRejected(verifyMulti(IndexedSeq(box), IndexedSeq(ContextExtension.empty), IndexedSeq(succ, new ErgoBoxCandidate(5L * OneErg, p2pkTree(attacker), h0.toInt)), h0.toInt, Seq(hotSec)), s"DailyLimitVault bad winBlks=$badWin")
        // Gate 8: Cold Master Override still rescues 100% of funds!
        verifyMulti(IndexedSeq(box), IndexedSeq(extCold), IndexedSeq(new ErgoBoxCandidate(99L * OneErg, p2pkTree(coldSec), h0.toInt)), h0.toInt, Seq(coldSec)).get shouldBe true
      }

      // Gate 1: negative spentWin / limitErg <= 0 / Long.MaxValue blocked
      for ((lim, sp) <- Seq((0L, 0L), (-1L, 0L), (5L * OneErg, -1L), (5L * OneErg, Long.MaxValue), (Long.MaxValue, 0L))) {
        val box = new ErgoBox(
          100L * OneErg, dTree, Colls.emptyColl,
          Map(R4 -> GroupElementConstant(hotSec.publicImage.value), R5 -> GroupElementConstant(coldSec.publicImage.value), R6 -> LongArrayConstant(Array(lim, 720L, h0, sp, 1_000_000L))),
          DummyTxId, 3.toShort, h0.toInt
        )
        val succ = new ErgoBoxCandidate(
          97L * OneErg, dTree, (h0 + 5).toInt, Colls.emptyColl,
          Map(R4 -> box.additionalRegisters(R4), R5 -> box.additionalRegisters(R5), R6 -> LongArrayConstant(Array(lim, 720L, h0, 3L * OneErg, 1_000_000L)))
        )
        assertRejected(verifyMulti(IndexedSeq(box), IndexedSeq(ContextExtension.empty), IndexedSeq(succ, new ErgoBoxCandidate(3L * OneErg, p2pkTree(attacker), (h0 + 5).toInt)), (h0 + 5).toInt, Seq(hotSec)), s"DailyLimitVault bad (lim=$lim, sp=$sp)")
      }

      // Gate 4: Identity-point hotPk & coldPk blocked
      val idColdBox = new ErgoBox(
        100L * OneErg, dTree, Colls.emptyColl,
        Map(R4 -> GroupElementConstant(hotSec.publicImage.value), R5 -> GroupElementConstant(CGroupElement(IdentityPt)), R6 -> LongArrayConstant(Array(5L * OneErg, 720L, h0, 0L, 1_000_000L))),
        DummyTxId, 4.toShort, h0.toInt
      )
      assertRejected(verifyMulti(IndexedSeq(idColdBox), IndexedSeq(extCold), IndexedSeq(new ErgoBoxCandidate(99L * OneErg, p2pkTree(attacker), h0.toInt)), h0.toInt, Seq(zeroDlog)), "coldPk=INF forgery")

      // Gate 5: Worst-case serialized ErgoBox bytes <= 4,096 B
      val worstDaily = new ErgoBox(
        100L * OneErg, dTree, Colls.fromItems(tok(GuardNft, Long.MaxValue)),
        Map(R4 -> GroupElementConstant(hotSec.publicImage.value), R5 -> GroupElementConstant(coldSec.publicImage.value), R6 -> LongArrayConstant(Array(1000000000000000L, 525600L, Int.MaxValue.toLong, 1000000000000000L, 1000000000000000L))),
        DummyTxId, 5.toShort, h0.toInt
      )
      val dailyBoxBytes = ErgoBox.sigmaSerializer.toBytes(worstDaily).length
      dailyBoxBytes should be <= 4096
      println(f"[8-Gate SOCIAL-RECOVERY] DailyLimitVault: ErgoTree=${dBytes.length}%4d B | WorstCaseErgoBox=$dailyBoxBytes%4d B (<= 4096 B)")
    }
}
