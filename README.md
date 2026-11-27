# Ergo Social Recovery — Seedless Smart Wallet & Daily-Limited Spending Vault (Sigma v6)

[![CI](https://github.com/a-shannon/ergo-social-recovery/actions/workflows/ci.yml/badge.svg)](https://github.com/a-shannon/ergo-social-recovery/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**Live Interactive Lab:** [https://a-shannon.github.io/ergo-social-recovery/](https://a-shannon.github.io/ergo-social-recovery/)

Two self-custody smart-wallet primitives solving seed-phrase loss and hot-wallet hacks natively on **Ergo Sigma v6 (`treeVersion = 3`)**:
1. **`SocialRecoveryWallet` (`444 B`)** — Seedless smart wallet where `2-of-3` trusted guardians (`atLeast(2, guardians.map(proveDlog))`) can initiate key recovery to a `proposedNewOwnerPk` — **WITHOUT being able to steal funds immediately!** All ERG and tokens stay locked inside the wallet for a mandatory `delayBlocks` timelock (`~3 days`), giving the real owner a **1-block Instant Veto (`0.06%`)** against rogue guardians before **0-signature key rotation finalization (`0.03%`)**!
2. **`DailyLimitVault` (`284 B`)** — Hot-device / AI-agent spending vault strictly capping hot-key spending to `dailyLimitErg` per rolling `windowBlocks` (`~24h`), while a cold master hardware/paper key retains instant unlimited override, freeze, or key rotation (`0.05%`)!

Both reference contracts are verified **100% byte-for-byte** against the official Ergo v6 reference node (`ergo-6.0.3.jar`), and the live web app connects directly to **Ergo Testnet** (`api-testnet.ergoplatform.com` / local node) + **Nautilus EIP-12** using our zero-dependency `docs/ergo-testnet-kit.js` (proven **14/14 byte-for-byte** against Scala `sigma-state 6.0.3` in `TestnetKitParitySpec`).

---

## Live Ergo Testnet + Nautilus EIP-12 Support

Open [the live lab](https://a-shannon.github.io/ergo-social-recovery/) to:
- Fetch live Ergo Testnet block height and watch real unspent boxes at both verified Testnet P2S addresses (a live `DailyLimitVault` demo box is permanently visible in the watcher!).
- Connect **Nautilus** (hard-guarded to Testnet only) for **1-click Lock, Hot Spend, Cold Master Sweep, 1-Block Owner Veto, and Owner Spend** — or export offline EIP-12 JSON without any wallet installed (all 1-click spend builders are verified end-to-end against Scala `SigmaPropVerifier 6.0.3` in `TestnetKitParitySpec`).

### Verified On-Chain Ergo Testnet Execution (Mined & Confirmed in Blocks `#669,944` & `#669,946`)

| Contract | Confirmed On-Chain Action | Block | Proof / Cost | Ergo Testnet Explorer |
| :--- | :--- | :---: | :---: | :--- |
| **Batch Lock** | Lock `DailyLimitVault` & `SocialRecoveryWallet` (`0.10 tERG` each) | **`#669,944`** | `56 B` / `403` | [`a1a0519d…`](https://testnet.ergoplatform.com/en/transactions/a1a0519ded94a61dd83ed962e86b536f2032878efd433137dc2a9807bb1f3828) |
| **`DailyLimitVault` (`284 B`)** | **Bounded Hot Spend (`mode=0L`, `0.02 tERG`)** | **`#669,944`** | `56 B` / `597` | [`1e5afc11…`](https://testnet.ergoplatform.com/en/transactions/1e5afc114c27530da4f5e0607c5627adc1d320a455f21f30c864a31e5e0ecd7c) |
| **`DailyLimitVault` (`284 B`)** | **Cold Master Key Unlimited Sweep (`mode=1L`)** | **`#669,944`** | `56 B` / `469` | [`5ae4958b…`](https://testnet.ergoplatform.com/en/transactions/5ae4958b2cc07ef546a19a7575d0119438ba98fff2630d5f0882fbb469fb5f04) |
| **`SocialRecoveryWallet` (`444 B`)** | **2-of-3 Guardian Recovery Init (`mode=1L`)** | **`#669,946`** | `144 B` / `1,536` | [`3ba500b6…`](https://testnet.ergoplatform.com/en/transactions/3ba500b60d1addbc43f5fb472752aa19e9ae1a2e13f6feeedeb8c8caf9c1c1c1) |
| **`SocialRecoveryWallet` (`444 B`)** | **1-Block Owner Instant Veto (`mode=2L`)** | **`#669,946`** | `56 B` / `588` | [`37d36d21…`](https://testnet.ergoplatform.com/en/transactions/37d36d21d4f0164ce30aa76206242c685f68674dc5699497bf952f7aae9ef24d) |
| **`SocialRecoveryWallet` (`444 B`)** | **Normal Owner Spend (`mode=0L`)** | **`#669,946`** | `56 B` / `587` | [`cd895d85…`](https://testnet.ergoplatform.com/en/transactions/cd895d8549fdff2975b8e203e08f7a2a06e2dafc4430d8632f1d9bae82ed4bcf) |

---

## Measured Benchmarks (`sigma-state 6.0.3` / `ergo-6.0.3.jar`)

| Contract | Action | ErgoTree Size | Measured Execution Cost (1M Block Limit) |
| :--- | :--- | :---: | :--- |
| **`SocialRecoveryWallet`** | 2-of-3 Guardian Recovery Initiation (3-day lock) | **444 B** | **1,536** (`0.15%`) |
| **`SocialRecoveryWallet`** | 1-Block Owner Instant Veto (Cancel Rogue Recovery) | **444 B** | **588** (`0.06%`) |
| **`SocialRecoveryWallet`** | Permissionless 0-Sig Key Rotation Finalize | **444 B** | **328** (`0.03%`, **0 B proof / 0 sigs!**) |
| **`DailyLimitVault`** | Bounded Hot-Device / AI-Agent Spend (`3 / 5 ERG`) | **284 B** | **598** (`0.06%`) |
| **`DailyLimitVault`** | Next-Day Rolling Window Reset (`5 ERG` fresh cap) | **284 B** | **592** (`0.06%`) |
| **`DailyLimitVault`** | Cold Master Key Unlimited Override (`97 ERG` sweep) | **284 B** | **469** (`0.05%`) |

---

## Quick Start

```bash
sbt "test" "run demo"
sbt "run node-parity http://127.0.0.1:9052"
```

See [DESIGN.md](DESIGN.md) for the state-machine diagram and rolling daily-cap invariants.

---

## Scope & Disclaimer

Open-source MIT reference implementation, executable `sigma-state 6.0.3` test suite, and educational simulator — not externally audited or deployed with live mainnet funds.
