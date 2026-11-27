# Architecture & Security Invariants — Ergo Social Recovery

## 1. `SocialRecoveryWallet` (`444 B`) — Time-Locked Key Rotation + Instant Veto

- **Zero Instant Guardian Theft (`mode == 1L`):** `atLeast(threshold, guardians.map(proveDlog))` can **only** transition `phase 0 -> 1` while enforcing `OUTPUTS(0).propositionBytes == SELF.propositionBytes`, `OUTPUTS(0).value >= SELF.value`, `OUTPUTS(0).tokens == SELF.tokens`, and `unlockHeight == HEIGHT + delayBlocks`. Even a colluding majority of guardians cannot extract a single nanoERG immediately.
- **1-Block Owner Veto (`mode == 0L | 2L`):** `proveDlog(ownerPk)` retains unconditional spending and veto power throughout the delay window, allowing the legitimate owner to cancel rogue recovery or rotate guardians in 1 block.
- **0-Sig Finalize (`mode == 3L`, default when `var 0` omitted):** At `HEIGHT >= unlockHeight`, anyone rotates `R4 = proposedNewOwnerPk` and resets `phase = 0` (`0 B` proof, `328` BlockCost = `0.03%`).

---

## 2. `DailyLimitVault` (`284 B`) — Bounded Hot-Device & AI-Agent Custody

- **Rolling Window Accounting (`mode == 0L`, `proveDlog(hotPk)`):**
  - `newWindow = HEIGHT >= windowStartH + windowBlocks`
  - `effSpent = newWindow ? spentNow : (spentInWindow + spentNow)`
  - Strictly enforces `spentNow > 0 && effSpent <= dailyLimitErg`, `succ.propositionBytes == SELF.propositionBytes`, `succ.tokens == SELF.tokens`, and `succ.R4..R5` unchanged! A compromised mobile wallet or autonomous AI agent can never exceed `dailyLimitErg` inside a 24h window.
- **Cold Master Override (`mode == 1L`, `proveDlog(coldPk)`):** Hardware/paper cold key can unconditionally sweep, freeze, or replace `hotPk`.
