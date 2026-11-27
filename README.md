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

### Verified Live On-Chain Ergo Testnet Execution (`ergo-6.0.8`)

| Contract | Live On-Chain Action | Proof / Cost | Ergo Testnet Explorer |
| :--- | :--- | :---: | :--- |
| **`DailyLimitVault` (`284 B`)** | Lock `0.10 tERG` (cap `0.05 tERG / 720 blks`) + live watcher box | `56 B` / `403` | [`f08c274b…`](https://testnet.ergoplatform.com/en/transactions/f08c274b70ab4e26b0ea3bf01632d78133faeb670750fab4ff0df9a9bcdce278) |
| **`DailyLimitVault` (`284 B`)** | **Bounded Hot Spend (`mode=0L`, `0.02 tERG`)** | `56 B` / `597` | [`67765438…`](https://testnet.ergoplatform.com/en/transactions/67765438682b7e8ec07b3ea332f0a447a9e5f3af8ae6478e82ba14974a7cde0e) |
| **`DailyLimitVault` (`284 B`)** | **Cold Master Key Unlimited Sweep (`mode=1L`)** | `56 B` / `469` | [`4e53e22c…`](https://testnet.ergoplatform.com/en/transactions/4e53e22c6c12bb76619a2b8e6c223687a075f2675d8c9b1c55aa996f8a389296) |
| **`SocialRecoveryWallet` (`444 B`)** | Lock `0.10 tERG` (`2-of-3` guardians, `2,160`-blk veto timelock) | `56 B` / `403` | [`8a74c5a6…`](https://testnet.ergoplatform.com/en/transactions/8a74c5a687da22ae6a7b95303f7fc442c402255ccee89c0432c508c736ec7a22) |
| **`SocialRecoveryWallet` (`444 B`)** | **2-of-3 Guardian Recovery Init (`mode=1L`)** | `144 B` / `1,536` | [`fd47ca3e…`](https://testnet.ergoplatform.com/en/transactions/fd47ca3e214d4859956e9b4a50f0fc284a50f66f69b736b0cd1c2ec03719d32c) |
| **`SocialRecoveryWallet` (`444 B`)** | **1-Block Owner Instant Veto (`mode=2L`)** | `56 B` / `588` | [`7e325d96…`](https://testnet.ergoplatform.com/en/transactions/7e325d96d11e9ba73ec263cb5ed9eff177a5d1cb461909714dfbc40d468e023b) |
| **`SocialRecoveryWallet` (`444 B`)** | **Normal Owner Spend (`mode=0L`)** | `56 B` / `587` | [`6a3dc77a…`](https://testnet.ergoplatform.com/en/transactions/6a3dc77a3e38cbdba41f91aea2b4094ca8f903857fe71e748d91a9d91313eb09) |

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
