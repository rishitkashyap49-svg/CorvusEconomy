# CorvusEconomy

Paper 1.21.11 / Java 21 plugin source. Uses Vault economy (EssentialsX Economy provider).

## Build the JAR (GitHub Actions)
1. Create a new GitHub repository and upload the contents of this folder to its root.
2. Open **Actions** → **Build CorvusEconomy** → **Run workflow**.
3. When the run succeeds, open it and download the **CorvusEconomy-1.0.0** artifact.
4. Extract the ZIP; put `CorvusEconomy-1.0.0.jar` in the server's `plugins` folder.

## Commands
- `/shop` — shop categories. Left-click buys; right-click sells; shift-click trades up to 64.
- `/ah` — browse auction listings.
- `/ah sell <price>` — list the held stack.
- `/ah mine` — view your listings; click one to cancel.
- `/ce reload` — reload shop configs (OP).

Requires Vault/VaultUnlocked and an economy provider such as EssentialsX Economy. Remove/disable any other plugin that owns `/shop` or `/ah` to avoid command conflicts.

**Testing status:** source bundle only; not yet compiled or tested on a live server. Test purchases, sales, AH listing/buy/cancel, restart persistence, and offline seller payout before production use.
