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
- Fetch live Ergo Testnet block height and watch real unspent boxes at both verified Testnet P2S addresses.
- Connect **Nautilus** (hard-guarded to Testnet only) to build, sign, and broadcast real `DailyLimitVault` or `SocialRecoveryWallet` lock transactions with exact Sigma v6 registers — or export offline EIP-12 JSON without any wallet installed.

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
