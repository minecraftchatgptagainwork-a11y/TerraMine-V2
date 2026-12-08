# TerraMineCore 0.2.0

Paper plugin for Minecraft 1.20.1. Requires Java 17 or newer.

## Features
- Player registration and login with PBKDF2-HMAC-SHA256 password hashes and per-account random salts.
- Login attempt throttling and a five-minute authentication timeout.
- Command and interaction restrictions until the player authenticates.
- Moderation tools, reports, mute/unmute, and staff utilities.
- Separate `TerraMine` world with themed mining areas.

## Player commands
- `/register <password> <repeat>` — create an account (8–64 characters).
- `/login <password>` — authenticate.
- `/changepassword <new-password> <repeat>` — change your password while logged in.
- `/report <player> <reason>` — submit a report.

Administrative commands require the configured permission where applicable.

## Console password reset
Run from the server console only:

```
tmresetpassword <player> <new-password>
```

The account is located by its stored player name. The new password must contain 8–64 characters. If the player is online, they are disconnected and must log in again. Never share passwords or password hashes in logs or support requests.

## TerraMine world generation
- `/terramine build earth` — build the Earth mine.
- `/terramine build all` — build the spawn and all themed mines.

Generation runs in scheduled batches with a per-tick block limit and a short time budget to reduce server stalls. Large world builds still require server resources and may take time.

## Build
From the `TerraMineCore` directory:

```bash
mvn clean package
```

The plugin targets the Paper 1.20.1 API and compiles with Java 17 compatibility.
