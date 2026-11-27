package ergo.recovery

import org.ergoplatform.ErgoAddressEncoder
import sigma.VersionContext
import sigma.ast.ErgoTree
import sigma.ast.syntax._
import sigma.compiler.SigmaCompiler
import sigma.compiler.ir.CompiletimeIRContext
import sigma.serialization.ErgoTreeSerializer
import sigmastate.interpreter.Interpreter.ScriptEnv

/**
  * Seedless Smart Wallet with Time-Locked 2-of-3 Social Recovery, 1-Block Owner Veto & Daily Spending Limits on Ergo Sigma v6.
  *
  * Two plain-purpose smart-wallet primitives:
  *   1. `SocialRecoveryWalletScript`:
  *        - Normal Spend (`mode == 0L`, `proveDlog(ownerPk)`): owner spends freely with 1 signature.
  *        - 2-of-3 Guardian Recovery Proposal (`mode == 1L`, `atLeast(threshold, guardians.map(proveDlog))`):
  *          initiates a recovery to `proposedNewOwnerPk` while locking 100% of ERG & tokens inside the wallet for
  *          a mandatory `delayBlocks` timelock (`state = 1L`). Colluding guardians CANNOT steal funds immediately!
  *        - 1-Block Owner Instant Veto (`mode == 2L`, `proveDlog(ownerPk)`): real owner cancels any malicious
  *          recovery in 1 block (and can rotate guardians in the same tx!).
  *        - Permissionless 0-Sig Recovery Finalize (`mode == 3L`, `HEIGHT >= unlockHeight`): rotates `R4` to
  *          `proposedNewOwnerPk` and restores full control to the recovered owner!
  *   2. `DailyLimitVaultScript`:
  *        - Bounded Hot-Device / AI-Agent Spend (`mode == 0L`, `proveDlog(hotPk)`): strictly caps spending to
  *          `dailyLimitErg` per `windowBlocks` (rolling window reset), preventing total treasury drain if a
  *          phone or autonomous AI agent key is compromised!
  *        - Cold Master Override (`mode == 1L`, `proveDlog(coldMasterPk)`): unrestricted sweep, freeze, or key rotation.
  */
object SocialRecoveryContracts {

  def compileV6(source: String, env: ScriptEnv = Map.empty): (ErgoTree, Array[Byte]) = this.synchronized {
    VersionContext.withVersions(VersionContext.V6SoftForkVersion, VersionContext.V6SoftForkVersion) {
      implicit val IR: CompiletimeIRContext = new CompiletimeIRContext
      val compiler = SigmaCompiler(ErgoAddressEncoder.MainnetNetworkPrefix)
      val compiled = compiler.compile(env, source)
      val prop     = compiled.buildTree.asSigmaProp
      val header   = ErgoTree.headerWithVersion(ErgoTree.ConstantSegregationHeader, VersionContext.V6SoftForkVersion)
      val tree     = ErgoTree.fromProposition(header, prop)
      val bytes    = ErgoTreeSerializer.DefaultSerializer.serializeErgoTree(tree)
      (tree, bytes)
    }
  }

  def p2sAddress(tree: ErgoTree, mainnet: Boolean): String = {
    val prefix = if (mainnet) ErgoAddressEncoder.MainnetNetworkPrefix else ErgoAddressEncoder.TestnetNetworkPrefix
    ErgoAddressEncoder(prefix).fromProposition(tree).get.toString
  }

  // =================================================================================================
  // 1. SOCIAL RECOVERY WALLET (2-of-3 Time-Locked Guardian Recovery + 1-Block Owner Veto)
  // =================================================================================================
  val SocialRecoveryWalletScript: String =
    """{
      |  // R4: GroupElement — active `ownerPk`
      |  // R5: Coll[GroupElement] — trusted `guardians` ring
      |  // R6: GroupElement — `proposedNewOwnerPk` (set during recovery pending, else ownerPk)
      |  // R7: Coll(state, threshold, delayBlocks, unlockHeight)
      |  //     state: 0 = NORMAL, 1 = RECOVERY_PENDING
      |  val ownerPk    = SELF.R4[GroupElement].get
      |  val guardians  = SELF.R5[Coll[GroupElement]].get
      |  val proposedPk = SELF.R6[GroupElement].get
      |  val st         = SELF.R7[Coll[Long]].get
      |  val identityPt = groupGenerator.exp(0.toBigInt)
      |
      |  val stateOk    = guardians.size >= 2 && st.size == 4 && OUTPUTS.size >= 1
      |  val phase      = st(0)
      |  val threshold  = st(1).toInt
      |  val delayBlks  = st(2)
      |  val unlockH    = st(3)
      |
      |  val mode = getVar[Long](0).getOrElse(3L)
      |
      |  // Branch 0: Normal Owner Spend (or Owner Instant Veto & Guardian Rotation in 1 block!)
      |  val ownerFreeSpend = sigmaProp(stateOk && (mode == 0L || mode == 2L)) && proveDlog(ownerPk)
      |
      |  // Branch 1: k-of-n Guardians Initiate Time-Locked Recovery (100% of ERG & tokens MUST remain locked in wallet!)
      |  val initiateStateOk = if (stateOk && mode == 1L && phase == 0L) {
      |    val succ    = OUTPUTS(0)
      |    val nextNew = succ.R6[GroupElement].getOrElse(identityPt)
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= SELF.value &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].getOrElse(identityPt) == ownerPk &&
      |    succ.R5[Coll[GroupElement]].getOrElse(Coll[GroupElement]()) == guardians &&
      |    nextNew != identityPt && nextNew != ownerPk &&
      |    succ.R7[Coll[Long]].getOrElse(Coll[Long]()) == Coll(1L, st(1), delayBlks, HEIGHT.toLong + delayBlks)
      |  } else false
      |
      |  val guardianProp =
      |    if (initiateStateOk) atLeast(threshold, guardians.map({ (g: GroupElement) => proveDlog(g) }))
      |    else sigmaProp(false)
      |
      |  // Branch 3: Permissionless 0-Sig Finalize after timelock (owner had full delayBlocks to veto!)
      |  val finalizeOk = if (stateOk && mode == 3L && phase == 1L && HEIGHT.toLong >= unlockH && proposedPk != identityPt) {
      |    val succ = OUTPUTS(0)
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= SELF.value - 2000000L &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].getOrElse(identityPt) == proposedPk &&
      |    succ.R5[Coll[GroupElement]].getOrElse(Coll[GroupElement]()) == guardians &&
      |    succ.R6[GroupElement].getOrElse(identityPt) == proposedPk &&
      |    succ.R7[Coll[Long]].getOrElse(Coll[Long]()) == Coll(0L, st(1), delayBlks, 0L)
      |  } else false
      |
      |  ownerFreeSpend || guardianProp || sigmaProp(finalizeOk)
      |}""".stripMargin

  // =================================================================================================
  // 2. DAILY LIMIT VAULT (Capped Hot-Device / AI-Agent Spend + Cold-Key Master Override)
  // =================================================================================================
  val DailyLimitVaultScript: String =
    """{
      |  // R4: GroupElement — `hotDevicePk` (mobile wallet or autonomous AI agent key, strictly capped!)
      |  // R5: GroupElement — `coldMasterPk` (hardware/cold key — unlimited override, freeze, or rotation)
      |  // R6: Coll(dailyLimitErg, windowBlocks, windowStartH, spentInWindow, minCarrierErg)
      |  val hotPk    = SELF.R4[GroupElement].get
      |  val coldPk   = SELF.R5[GroupElement].get
      |  val cfg      = SELF.R6[Coll[Long]].get
      |  val cfgOk    = cfg.size == 5 && OUTPUTS.size >= 1
      |
      |  val limitErg = cfg(0)
      |  val winBlks  = cfg(1)
      |  val winStart = cfg(2)
      |  val spentWin = cfg(3)
      |  val minCarr  = cfg(4)
      |
      |  val mode = getVar[Long](0).getOrElse(0L)
      |
      |  // Branch 0: Bounded Hot-Device Spend (auto-resets rolling window after winBlks!)
      |  val hotSpendStateOk = if (cfgOk && mode == 0L) {
      |    val succ       = OUTPUTS(0)
      |    val spentNow   = SELF.value - succ.value
      |    val newWindow  = HEIGHT.toLong >= winStart + winBlks
      |    val effStart   = if (newWindow) HEIGHT.toLong else winStart
      |    val effSpent   = if (newWindow) spentNow else spentWin + spentNow
      |    spentNow > 0L &&
      |    effSpent <= limitErg &&
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= minCarr &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].getOrElse(groupGenerator) == hotPk &&
      |    succ.R5[GroupElement].getOrElse(groupGenerator) == coldPk &&
      |    succ.R6[Coll[Long]].getOrElse(Coll[Long]()) == Coll(limitErg, winBlks, effStart, effSpent, minCarr)
      |  } else false
      |
      |  // Branch 1: Cold Master Key Override (unlimited sweep, emergency freeze, or hot-key rotation!)
      |  val coldOverride = sigmaProp(cfgOk && mode == 1L) && proveDlog(coldPk)
      |
      |  (sigmaProp(hotSpendStateOk) && proveDlog(hotPk)) || coldOverride
      |}""".stripMargin
}
