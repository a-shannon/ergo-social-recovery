# Architecture & Security Invariants — Ergo Social Recovery

## 1. `SocialRecoveryWallet` (`677 B`) — Time-Locked Key Rotation + Instant Veto

- **Zero Instant Guardian Theft (`mode == 1L`):** `atLeast(threshold, guardians.map(proveDlog))` enforces strict two-sided bounds (`2 <= guardians.size <= 16`, `1 <= threshold <= guardians.size`, `1 <= delayBlocks <= 525,600`, `HEIGHT + delayBlocks <= Int.MaxValue`), distinct non-identity guardians, and single-wallet-per-tx execution. It can **only** transition `phase 0 -> 1` while keeping `OUTPUTS(0).propositionBytes == SELF.propositionBytes`, `OUTPUTS(0).value >= SELF.value`, and `OUTPUTS(0).tokens == SELF.tokens`.
- **1-Block Owner Veto (`mode == 0L | 2L`):** `ownerPk != identityPt && proveDlog(ownerPk)` retains unconditional spending and veto power throughout the delay window (independent of `delayBlocks`/`threshold` bounds so misconfigured recovery parameters never brick owner custody).
- **Solo 0-Sig Finalize (`mode == 3L`, default when `var 0` omitted):** At `HEIGHT >= unlockHeight`, strictly restricted to `INPUTS.size == 1 && OUTPUTS.size <= 2 && SELF.value >= 3,000,000L` (blocking both multi-wallet double-satisfaction and Gate 7 capability-NFT co-spend hijacks), rotating `R4 = proposedNewOwnerPk` and resetting `phase = 0` (`0 B` proof, `445` BlockCost = `0.04%`).

---

## 2. `DailyLimitVault` (`492 B`) — Bounded Hot-Device & AI-Agent Custody

- **Rolling Window Accounting (`mode == 0L`, `proveDlog(hotPk)`):**
  - Enforces single-vault-per-tx (`INPUTS.filter(b => b.propositionBytes == SELF.propositionBytes).size == 1`), non-identity keys, and two-sided bounds (`0 < limitErg <= 1e15`, `1 <= windowBlocks <= 525,600`, `0 <= windowStartH <= Int.MaxValue`, `0 <= spentInWindow <= limitErg`, `minCarrier >= 1,000,000L`).
  - `newWindow = HEIGHT >= windowStartH + windowBlocks`
  - `effSpent = newWindow ? spentNow : (spentInWindow + spentNow)`
  - Strictly enforces `0 < spentNow <= limitErg && effSpent <= limitErg`, `succ.propositionBytes == SELF.propositionBytes`, `succ.tokens == SELF.tokens`, and explicit `.isDefined && .get ==` register preservation on `R4..R6`.
- **Cold Master Override (`mode == 1L`, `coldPk != identityPt && proveDlog(coldPk)`):** Hardware/paper cold key can unconditionally sweep, freeze, or replace `hotPk` regardless of hot-window parameters.
