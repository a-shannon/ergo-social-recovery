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
      |  // R4: GroupElement — active `ownerPk` (non-identity secp256k1 point)
      |  // R5: Coll[GroupElement] — trusted `guardians` ring (2..16 distinct non-identity points)
      |  // R6: GroupElement — `proposedNewOwnerPk` (set during recovery pending, else ownerPk)
      |  // R7: Coll(state, threshold, delayBlocks, unlockHeight)
      |  //     state: 0 = NORMAL, 1 = RECOVERY_PENDING
      |  val ownerPk    = SELF.R4[GroupElement].get
      |  val guardians  = SELF.R5[Coll[GroupElement]].get
      |  val proposedPk = SELF.R6[GroupElement].get
      |  val st         = SELF.R7[Coll[Long]].get
      |  val identityPt = groupGenerator.exp(0.toBigInt)
      |
      |  val stateOk    = guardians.size >= 2 && guardians.size <= 16 && st.size == 4 && OUTPUTS.size >= 1
      |  val phase      = if (stateOk) st(0) else -1L
      |  val threshLong = if (stateOk) st(1) else 0L
      |  val delayBlks  = if (stateOk) st(2) else 0L
      |  val unlockH    = if (stateOk) st(3) else 0L
      |
      |  val mode = getVar[Long](0).getOrElse(3L)
      |
      |  // Branch 0 / 2: Normal Owner Spend or 1-Block Owner Instant Veto & Guardian Rotation!
      |  // Independent of delayBlks/threshold bounds so misconfigured recovery params never brick owner custody.
      |  val ownerFreeSpend =
      |    sigmaProp(stateOk && ownerPk != identityPt && (mode == 0L || mode == 2L)) && proveDlog(ownerPk)
      |
      |  // Branch 1: k-of-n Guardians Initiate Time-Locked Recovery (100% of ERG & tokens MUST remain locked in wallet!)
      |  // Strict two-sided bounds: 1 <= threshold <= guardians.size, 1 <= delayBlks <= 525600, HEIGHT + delayBlks <= Int.MaxValue,
      |  // distinct non-identity guardians, and single-wallet-per-tx anti-double-satisfaction!
      |  val guardiansValid = guardians.forall({ (g: GroupElement) =>
      |    g != identityPt && guardians.filter({ (h: GroupElement) => h == g }).size == 1
      |  })
      |  val singleWalletInTx = INPUTS.filter({ (b: Box) => b.propositionBytes == SELF.propositionBytes }).size == 1
      |  val initiateStateOk = if (
      |    stateOk && singleWalletInTx && mode == 1L && phase == 0L &&
      |    guardiansValid &&
      |    threshLong >= 1L && threshLong <= guardians.size.toLong &&
      |    delayBlks >= 1L && delayBlks <= 525600L &&
      |    HEIGHT.toLong <= 2147483647L - delayBlks
      |  ) {
      |    val succ    = OUTPUTS(0)
      |    val nextNew = succ.R6[GroupElement].getOrElse(identityPt)
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= SELF.value &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].isDefined && succ.R4[GroupElement].get == ownerPk &&
      |    succ.R5[Coll[GroupElement]].isDefined && succ.R5[Coll[GroupElement]].get == guardians &&
      |    nextNew != identityPt && nextNew != ownerPk &&
      |    succ.R7[Coll[Long]].isDefined &&
      |    succ.R7[Coll[Long]].get == Coll(1L, threshLong, delayBlks, HEIGHT.toLong + delayBlks)
      |  } else false
      |
      |  val guardianProp =
      |    if (initiateStateOk) atLeast(threshLong.toInt, guardians.map({ (g: GroupElement) => proveDlog(g) }))
      |    else sigmaProp(false)
      |
      |  // Branch 3: Permissionless 0-Sig Finalize after timelock (owner had full delayBlocks to veto!)
      |  // Solo self-funded (INPUTS.size == 1 && OUTPUTS.size <= 2): blocks double-satisfaction AND Gate 7 capability-NFT co-spend hijack!
      |  val finalizeOk = if (
      |    stateOk && mode == 3L && phase == 1L &&
      |    unlockH > 0L && unlockH <= 2147483647L && HEIGHT.toLong >= unlockH &&
      |    proposedPk != identityPt &&
      |    SELF.value >= 3000000L &&
      |    INPUTS.size == 1 && OUTPUTS.size <= 2
      |  ) {
      |    val succ = OUTPUTS(0)
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= SELF.value - 2000000L &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].isDefined && succ.R4[GroupElement].get == proposedPk &&
      |    succ.R5[Coll[GroupElement]].isDefined && succ.R5[Coll[GroupElement]].get == guardians &&
      |    succ.R6[GroupElement].isDefined && succ.R6[GroupElement].get == proposedPk &&
      |    succ.R7[Coll[Long]].isDefined && succ.R7[Coll[Long]].get == Coll(0L, threshLong, delayBlks, 0L)
      |  } else false
      |
      |  ownerFreeSpend || guardianProp || sigmaProp(finalizeOk)
      |}""".stripMargin

  // =================================================================================================
  // 2. DAILY LIMIT VAULT (Capped Hot-Device / AI-Agent Spend + Cold-Key Master Override)
  // =================================================================================================
  val DailyLimitVaultScript: String =
    """{
      |  // R4: GroupElement — `hotDevicePk` (non-identity mobile wallet or AI agent key, strictly capped!)
      |  // R5: GroupElement — `coldMasterPk` (non-identity hardware/cold key — unlimited override, freeze, or rotation)
      |  // R6: Coll(dailyLimitErg, windowBlocks, windowStartH, spentInWindow, minCarrierErg)
      |  val hotPk      = SELF.R4[GroupElement].get
      |  val coldPk     = SELF.R5[GroupElement].get
      |  val cfg        = SELF.R6[Coll[Long]].get
      |  val identityPt = groupGenerator.exp(0.toBigInt)
      |  val cfgOk      = cfg.size == 5 && OUTPUTS.size >= 1
      |
      |  val limitErg   = if (cfgOk) cfg(0) else 0L
      |  val winBlks    = if (cfgOk) cfg(1) else 0L
      |  val winStart   = if (cfgOk) cfg(2) else 0L
      |  val spentWin   = if (cfgOk) cfg(3) else 0L
      |  val minCarr    = if (cfgOk) cfg(4) else 0L
      |
      |  val mode = getVar[Long](0).getOrElse(0L)
      |  val singleVaultInTx = INPUTS.filter({ (b: Box) => b.propositionBytes == SELF.propositionBytes }).size == 1
      |
      |  // Branch 0: Bounded Hot-Device Spend (auto-resets rolling window after winBlks; single-vault-per-tx!)
      |  val hotSpendStateOk = if (
      |    cfgOk && singleVaultInTx && mode == 0L &&
      |    hotPk != identityPt && coldPk != identityPt &&
      |    limitErg > 0L && limitErg <= 1000000000000000L &&
      |    winBlks >= 1L && winBlks <= 525600L &&
      |    winStart >= 0L && winStart <= 2147483647L &&
      |    spentWin >= 0L && spentWin <= limitErg &&
      |    minCarr >= 1000000L && minCarr <= 1000000000000000L
      |  ) {
      |    val succ       = OUTPUTS(0)
      |    val spentNow   = SELF.value - succ.value
      |    val newWindow  = HEIGHT.toLong >= winStart + winBlks
      |    val effStart   = if (newWindow) HEIGHT.toLong else winStart
      |    val effSpent   = if (newWindow) spentNow else spentWin + spentNow
      |    spentNow > 0L &&
      |    spentNow <= limitErg &&
      |    effSpent <= limitErg &&
      |    succ.propositionBytes == SELF.propositionBytes &&
      |    succ.value >= minCarr &&
      |    succ.tokens == SELF.tokens &&
      |    succ.R4[GroupElement].isDefined && succ.R4[GroupElement].get == hotPk &&
      |    succ.R5[GroupElement].isDefined && succ.R5[GroupElement].get == coldPk &&
      |    succ.R6[Coll[Long]].isDefined &&
      |    succ.R6[Coll[Long]].get == Coll(limitErg, winBlks, effStart, effSpent, minCarr)
      |  } else false
      |
      |  // Branch 1: Cold Master Key Override (unlimited sweep, emergency freeze, or hot-key rotation!)
      |  // Independent of limit/window bounds so cold key can always rescue funds.
      |  val coldOverride = sigmaProp(cfgOk && coldPk != identityPt && mode == 1L) && proveDlog(coldPk)
      |
      |  (sigmaProp(hotSpendStateOk) && proveDlog(hotPk)) || coldOverride
      |}""".stripMargin
}
