# GateFlow

Cross-Play Native Onboarding, Rules Quiz, and Role Selection Gateway for **Paper**, **Purpur**, and **Folia**.

## Features

- **Dual-Client Native UI**:
  - **Java Edition**: Rendered natively using Paper's Dialog API (`PaperDialogRenderer`).
  - **Bedrock Edition**: Rendered natively via Floodgate + Cumulus Forms (`FloodgateCumulusRenderer`) — `ModalForm` for Rules, `CustomForm` for the Quiz, and `SimpleForm` for Role Selection.
- **3-Stage Onboarding Pipeline**:
  1. **Rules Acceptance** — Versioned server rules (`rules-version`). Bumping the version prompts returning players to re-accept updated rules without allowing role or starter-kit duplication.
  2. **Rules Verification Quiz** — Draws random questions from `onboarding.yml` with shuffled options, configurable attempt limits, and `COOLDOWN` or `KICK` fail actions.
  3. **Playstyle Role & Starter Kit Selection** — Grants PDC-tagged starter kits, optional LuckPerms group assignment, custom console commands, and an optional first-time completion spawn warp.
- **Event-Only Quarantine**: Restricts unverified players from moving (while allowing camera rotation), chatting, running non-whitelisted commands, taking/dealing damage, breaking/placing blocks, interacting, dropping/picking up items, and opening inventories.
- **Async SQLite Storage**: WAL-mode SQLite persistence backed by HikariCP (`SqliteOnboardingRepository`), executing queries asynchronously on Paper/Folia's `AsyncScheduler`.
- **Integrations**:
  - **Floodgate** (optional): Automatic Bedrock client detection and Cumulus form rendering.
  - **LuckPerms** (optional): Automatic group assignment on role selection.
  - **PlaceholderAPI** (optional): `%gateflow_verified%`, `%gateflow_rules_version%`, `%gateflow_role%`, `%gateflow_platform%`.
  - **Discord Webhooks**: Non-blocking embed notifications for onboarding completion, rules decline, and quiz failures.

## Commands & Permissions

| Command | Description | Permission |
| --- | --- | --- |
| `/rules` | View the server rules (read-only) | — |
| `/onboarding` | Re-open your current onboarding screen | — |
| `/gate admin status <player>` | Inspect a player's onboarding record | `gateflow.admin` |
| `/gate admin reset <player> [keepKit]` | Reset a player's onboarding state | `gateflow.admin` |
| `/gate admin test <rules\|quiz\|roles>` | Preview an onboarding stage without mutating state | `gateflow.admin` |
| `/gate admin bumpversion` | Increment `rules-version` and prompt online players | `gateflow.admin` |
| `/gate admin reload` | Reload `config.yml` and `onboarding.yml` | `gateflow.admin` |

Bypass permission (configurable): `gateflow.bypass`

## Building

Requires **Java 25** and **Maven**:

```bash
mvn clean package
```

The shaded plugin JAR will be output to `target/gateflow-1.0.0.jar`.
