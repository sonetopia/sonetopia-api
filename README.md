# Sonetopia API

Backend for Sonetopia, a personal music library: upload audio, import it from a URL (YouTube Music, YouTube, SoundCloud and anything else yt-dlp supports), attach lyrics, organise it into playlists, and stream it with signed URLs. Accounts are limited to a number of seats, with a waiting list.

- **Stack:** Java 25, Spring Boot 4, Spring Security (JWT), Spring Data JPA, Flyway, PostgreSQL
- **Audio import:** [yt-dlp](https://github.com/yt-dlp/yt-dlp) + [ffmpeg](https://ffmpeg.org/)
- **Responses** share one envelope: `{ "data": ..., "errors": ..., "code": ... }`. `errors` is an English message; `code` (see `ErrorCode`) is stable, so clients translate by it

## Contents

- [Requirements](#requirements)
- [Getting started](#getting-started)
- [Configuration](#configuration)
- [Tests](#tests)
- [API overview](#api-overview)
- [The waiting list](#the-waiting-list)
- [Lyrics](#lyrics)
- [Importing audio from a URL](#importing-audio-from-a-url)
- [Importing a playlist](#importing-a-playlist)
- [Admin commands](#admin-commands)
- [Deployment](#deployment)
- [Troubleshooting](#troubleshooting)

## Requirements

| Tool | Notes |
|---|---|
| JDK 25 | The Maven wrapper (`mvnw`) downloads Maven itself |
| PostgreSQL | Flyway creates and migrates the schema on startup |
| yt-dlp | Needed for search and URL import |
| ffmpeg | Needed by yt-dlp to store downloads as M4A, and to turn an audio into an MP3 when someone downloads it as one |

## Getting started

1. Create a database:

   ```bash
   createdb sonetopia
   ```

2. Set the environment variables. Copy `.env.example` to `.env` (it is git-ignored), edit it, and load it into your shell:

   ```bash
   cp .env.example .env
   set -a; source .env; set +a
   ```

   Or export the required ones by hand (see [Configuration](#configuration) for all of them):

   ```bash
   export DB_URL=jdbc:postgresql://localhost:5432/sonetopia
   export DB_USERNAME=postgres
   export DB_PASSWORD=password
   export AUDIO_STORAGE_PATH=./storage
   export SIGNED_URL_SECRET=change-me
   export JWT_SECRET=change-me-to-a-long-random-string
   export CORS_ALLOWED_ORIGINS=http://localhost:5173
   ```

   In PowerShell the equivalent is `$env:DB_URL = "jdbc:postgresql://localhost:5432/sonetopia"`, one line per variable.

3. Run the app:

   ```bash
   ./mvnw spring-boot:run
   ```

   On Windows use `mvnw.cmd`. The server listens on port 8080 unless `SERVER_PORT` is set.

4. Check it is up: `GET /health`. Swagger UI is at `/swagger-ui.html` and the OpenAPI document at `/v1/api-docs`.

5. Create your first admin user with the [admin commands](#admin-commands). Regular users sign up through `POST /api/auth/register`.

## Configuration

Everything is configured through environment variables (see `src/main/resources/application.properties`). Variables without a default are required. [`.env.example`](.env.example) lists all of them with their defaults; on the server the same file format is used as the systemd `EnvironmentFile` (`/etc/sonetopia-api.env`).

### Core

| Variable | Default | Description |
|---|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | – | PostgreSQL connection |
| `AUDIO_STORAGE_PATH` | – | Directory where audio and covers are stored |
| `SIGNED_URL_SECRET` | – | Secret for signed media URLs |
| `JWT_SECRET` | – | Secret for signing access tokens. Changing it invalidates every access token |
| `CORS_ALLOWED_ORIGINS` | – | Comma-separated list of explicit origins (credentials are enabled, so no wildcard) |
| `SERVER_PORT` | `8080` | HTTP port |
| `USER_STORAGE_QUOTA_BYTES` | `1073741824` | Storage quota per user in bytes (audio, covers and lyrics files). Admins are unlimited. `262144000` = 250 MB |
| `MAX_USERS` | `150` | Seats for registered users. `0` = no limit. A seat is taken by a **verified** user, and a verification email that is still valid reserves one, so abandoned sign-ups cost nothing. When there is no seat, sign-ups (password, Google, GitHub, Apple) are still saved but **wait**: no email is sent, and the API answers `403 "Registration is closed…"`. See [the waiting list](#the-waiting-list) |
| `TEMP_AUDIO_TTL_MINUTES` | `60` | How long a fetched-but-unsaved audio is kept |
| `MAX_FILE_SIZE` / `MAX_REQUEST_SIZE` | `100MB` / `105MB` | Upload limits (multipart uploads only, not URL import) |

### Authentication

| Variable | Default | Description |
|---|---|---|
| `JWT_EXPIRATION` | `3600000` | Access token lifetime in ms |
| `REFRESH_TOKEN_EXPIRATION` | `2592000000` | Refresh token lifetime in ms (30 days) |
| `REFRESH_COOKIE_SAME_SITE` | `Lax` | `SameSite` attribute of the refresh cookie |
| `EMAIL_VERIFICATION_EXPIRATION` | `86400000` | Verification link lifetime in ms |
| `GOOGLE_CLIENT_ID` | – | Google sign-in |
| `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `GITHUB_REDIRECT_URI` | – | GitHub sign-in |
| `APPLE_ENABLED`, `APPLE_CLIENT_ID` | `false`, – | Apple sign-in |

Access tokens are JWTs sent as `Authorization: Bearer ...`. The refresh token lives in an `HttpOnly` cookie named `refresh_token` (path `/api/auth`) and is rotated on every `POST /api/auth/refresh`. Presenting an already-rotated token revokes that whole token family, which forces a new login.

### Email

| Variable | Default | Description |
|---|---|---|
| `MAIL_ENABLED` | `true` | Set to `false` to skip sending mail |
| `BREVO_SMTP_HOST`, `BREVO_SMTP_PORT` | `smtp-relay.brevo.com`, `587` | SMTP relay |
| `BREVO_SMTP_USERNAME`, `BREVO_SMTP_PASSWORD` | – | SMTP credentials |
| `MAIL_FROM`, `MAIL_FROM_NAME`, `MAIL_LOGO_URL` | see properties | Sender details |
| `EMAIL_VERIFICATION_URL` | `http://localhost:8080/api/auth/verify-email` | Link target in verification mails |
| `PASSWORD_RESET_URL` | `http://localhost:5173/reset-password` | Page of the web app that asks for the new password; the reset mail links to it with `?token=` |
| `PASSWORD_RESET_EXPIRATION` | `3600000` | Reset link lifetime in ms |
| `EMAIL_VERIFICATION_RESEND_COOLDOWN_SECONDS` | `60` | Minimum gap between resends |

### yt-dlp

| Variable | Default | Description |
|---|---|---|
| `YT_DLP_PATH` | `yt-dlp` | Executable to run |
| `YT_DLP_COOKIES_PATH` | – | Cookies file, helps against YouTube bot checks |
| `YT_DLP_TIMEOUT_SECONDS` | `180` | Max time for one download. Keep the reverse proxy timeout above this |
| `YT_DLP_MAX_FILESIZE_MIB` | `100` | Max size, applied to the source stream and to the resulting file |
| `YT_DLP_MAX_DURATION_SECONDS` | `0` | Max duration, `0` means unlimited. Rejects long videos before downloading anything |
| `YT_DLP_PAUSE_SECONDS` | `5` | Pause between two videos of a playlist import or `--reformat-audio`: at least this long, at most twice as long |
| `PLAYLIST_IMPORT_MAX_SONGS` | `0` | New songs in one [playlist import](#importing-a-playlist). `0` or empty means as many as the playlist lists: up to 200 from YouTube, 100 from Spotify |

Imports are stored as M4A. YouTube already serves AAC, so the stream is kept as it is instead of being compressed a second time, at about 58 MB per hour of audio. A source that only has MP3 stays MP3, and anything else is converted to AAC at 192 kbps.

### ffmpeg

| Variable | Default | Description |
|---|---|---|
| `FFMPEG_PATH` | `ffmpeg` | Executable that converts an audio to MP3 for download |

yt-dlp finds ffmpeg on its own, through `PATH`. A conversion takes a few seconds per song, at most two run at a time, and the MP3 is not kept.

## Tests

The tests need a local PostgreSQL with a database named `sonetopia` and the credentials from `src/test/resources/application.properties` (`postgres` / `password`). They use their own schema, `sonetopia_test`, which Flyway creates and the tests wipe.

```bash
./mvnw test
```

The tests do **not** read `DB_URL`, `DB_USERNAME` or `DB_PASSWORD`, so loading your `.env` or the server's environment file changes nothing for them. If the database rejects those credentials, the whole Spring context fails to load and every `@SpringBootTest` fails with `password authentication failed for user "postgres"`, followed by many `ApplicationContext failure threshold (1) exceeded` errors. The first `Caused by:` in `target/surefire-reports/*.txt` shows the real reason.

To point the tests at another database, override the three Spring properties with environment variables (they win over the properties file):

```bash
SPRING_DATASOURCE_URL="jdbc:postgresql://localhost:5432/sonetopia_test?currentSchema=sonetopia_test" \
SPRING_DATASOURCE_USERNAME=sonetopia_test \
SPRING_DATASOURCE_PASSWORD=secret \
./mvnw test
```

Use a throwaway database of its own: the tests create and wipe the `sonetopia_test` schema, so do not point them at the production database.

### Running the tests on the server

The server has no `launch.json`, and `/etc/sonetopia-api.env` is root-only and uses other variable names (`DB_*`), so it cannot be reused. Give the tests their own database and a small file owned by `deploy`:

```bash
# once, as an admin
sudo -u postgres psql <<'SQL'
CREATE USER sonetopia_test WITH PASSWORD 'choose-a-password';
CREATE DATABASE sonetopia_test OWNER sonetopia_test;
SQL

# once, as deploy
cat > ~/test.env <<'ENV'
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/sonetopia_test?currentSchema=sonetopia_test
SPRING_DATASOURCE_USERNAME=sonetopia_test
SPRING_DATASOURCE_PASSWORD=choose-a-password
ENV
chmod 600 ~/test.env

# every time
cd /opt/sonetopia-api
set -a; source ~/test.env; set +a
./mvnw test
```

Tests that need yt-dlp itself mock it, so yt-dlp is not required to run the suite.

## API overview

Authentication is required everywhere except `/health`, `/api/auth/**`, `/api/v1/media/**` (protected by signed URLs instead) and the Swagger/OpenAPI documentation.

| Area | Endpoints |
|---|---|
| Auth | `POST /api/auth/register`, `login`, `google`, `github`, `apple`, `refresh`, `logout`; `GET /api/auth/verify-email`; `POST /api/auth/resend-verification`; `GET /api/auth/seats` (public: how many `users`, seats (`max` and `free`) and people `waiting` there are) |
| Password | `POST /api/auth/forgot-password` (`email`), `POST /api/auth/reset-password` (`token`, `password`). The reset link is valid for one hour (`PASSWORD_RESET_EXPIRATION`, ms), works once, and signing out everywhere follows a reset. `forgot-password` answers the same for unknown emails and rate-limits per address with the verification-resend cooldown |
| Me | `GET`, `PUT`, `DELETE /api/me`; `GET /api/me/storage` |
| Audio | `POST /api/v1/audio` (multipart upload with optional `lyricsFile`, or JSON to save a fetched audio); `GET /api/v1/audio`; `GET`, `PUT`, `DELETE /api/v1/audio/{id}`; `GET`, `DELETE /api/v1/audio/{id}/cover` |
| Lyrics | `PUT /api/v1/audio/{id}/lyrics` (pick an LRCLIB record, or "no lyrics"); `PUT` (multipart `lyricsFile`), `GET`, `DELETE /api/v1/audio/{id}/lyrics-file` (the user's own `.lrc` / `.txt`) |
| Import | `GET /api/v1/audio/search`; `POST /api/v1/audio/fetch` |
| Playlist import | `POST /api/v1/playlist-imports/preview` (`url`); `POST`, `GET /api/v1/playlist-imports`; `POST /api/v1/playlist-imports/{id}/retry`; `DELETE /api/v1/playlist-imports/{id}` |
| Playlists | `POST`, `GET /api/v1/playlists`; `GET`, `PUT`, `DELETE /api/v1/playlists/{id}`; `GET`, `PUT` (multipart `imageCover`, up to 1 MB), `DELETE /api/v1/playlists/{id}/cover`; `GET /api/v1/playlists/{id}/audio`; `POST`, `DELETE /api/v1/playlists/{id}/audio/{audioId}`; `PUT /api/v1/playlists/{id}/audio/{audioId}/position/{newPosition}` |
| Media | `GET /api/v1/media/audio`, `GET /api/v1/media/cover`, `GET /api/v1/media/playlist-cover` (signed URLs, returned as `signedUrl` by `GET /api/v1/audio/{id}`, `GET /api/v1/audio/{id}/cover` and `GET /api/v1/playlists/{id}/cover`). Add `&format=mp3` to an audio URL to get it converted to MP3 |
| Misc | `GET /health` |

The Swagger UI has the request and response schemas.

## The waiting list

With `MAX_USERS` set, verified users take the seats.

- **Seat available:** there are more free seats than people waiting. Sign-up works as before (verification email, then verified).
- **No seat, or only enough for the people waiting:** nobody jumps the queue. The account is saved without a verification email, and sign-up, sign-in and the Google/GitHub/Apple flows answer `403` with a message starting `Registration is closed`. The web app turns that into its support dialog. People on the list are the rows with `email_verified_at` and `email_verification_sent_at` both `NULL`.
- **Is it time to invite?** `curl https://sonetopia-api.luckyabdillah.com/api/auth/seats` answers `{"users": 102, "max": 200, "free": 98, "waiting": 0}` in `data`. Invite when both `free` and `waiting` are above zero. `free` leaves out the seats that a valid email reserves, and like `max` it is `null` without a limit.
- **Making room:** raise `MAX_USERS` (or let seats free up), then run `--invite-waitlist`. It sends the verification email to the oldest entries, one per free seat. A valid email reserves its seat for 24 hours (`EMAIL_VERIFICATION_EXPIRATION`), so running the command twice never over-invites.
- **Last check:** verifying re-checks the seats. If the seat was taken in the meantime, the person goes back on the list.

The check is not atomic, so simultaneous verifications on the very last seat can overshoot by one or two.

## Lyrics

An audio's lyrics come from one of two places, checked in this order:

1. **The user's own file** (`lyric_storage_key` on `audio`). A `.lrc` (synced, `[mm:ss.xx] text` per line) or `.txt` (plain) file, UTF-8, at most 256 KiB. It is stored as `users/{userId}/audio/{audioId}/lyrics.lrc`, counts toward the storage quota, and is deleted with the audio. `hasLyricsFile` and `lyricsFileVersion` in the audio response tell the client whether there is one and when it last changed.
2. **An LRCLIB record** (`lrclib_id`). `lyrics_pinned` says whether the user chose it (or chose "no lyrics") or the client matched it automatically.

The two are independent: removing the file brings back whatever `lrclib_id` says. The server never parses the lyrics; the client decides between synced and plain from the content.

## Importing audio from a URL

The flow has three steps, so the user can review the metadata before anything is saved:

1. **Search** (optional): `GET /api/v1/audio/search?q=...` returns URLs that can be fetched.
2. **Fetch**: `POST /api/v1/audio/fetch` with `{"url": "...", "with_thumbnail": true}` downloads the audio into a temporary folder and returns a `tempId` with the detected metadata. `with_thumbnail` is optional and defaults to `false`.
3. **Save**: `POST /api/v1/audio` with JSON `{"tempId": "...", "title": "...", "type": "music"}` moves the file into the library. Temporary files that are never saved are deleted after `TEMP_AUDIO_TTL_MINUTES`.

A link to a song on Spotify works as well. Only its title, artists and length come from Spotify, from the same public page as those of a playlist (see [Importing a playlist](#importing-a-playlist)). The audio is that of the same song on YouTube; `422` when it is not found there.

The canonical source URL is stored with the audio when it is saved. Different links to the same video (`music.youtube.com`, `youtube.com`, `youtu.be`, extra query parameters) count as the same source.

### Search

```
GET /api/v1/audio/search?q=coldplay&limit=10&offset=0&source=youtube_music
```

| Parameter | Default | Description |
|---|---|---|
| `q` | – | Search text, up to 200 characters |
| `limit` | `10` | Page size, 1 to 20 |
| `offset` | `0` | Where the page starts. Up to 50 results per query are available |
| `source` | – | `youtube_music`, `youtube` or `soundcloud` |

Without `source`, sources are tried in the order YouTube Music (songs only), YouTube, SoundCloud, and the first one with results wins. With `source`, only that source is used.

YouTube refuses the searches of a server now and then (`403`). YouTube Music or YouTube is then skipped for 10 minutes, so searches go on to the next source at once and YouTube gets fewer requests to refuse. Searches that are cached still work.

```json
{
  "data": {
    "source": "youtube_music",
    "offset": 0,
    "limit": 10,
    "hasMore": true,
    "results": [
      {
        "title": "Yellow",
        "url": "https://music.youtube.com/watch?v=9qnqYL0eNNI",
        "uploader": null,
        "duration": null,
        "thumbnail": "https://i.ytimg.com/vi/9qnqYL0eNNI/hqdefault.jpg",
        "source": "youtube_music",
        "inLibrary": true,
        "libraryAudioId": "0b8e9f0e-8a5e-4b52-9a8f-2f6a0c1d7e11"
      }
    ]
  },
  "errors": null
}
```

- **Load more:** while `hasMore` is `true`, request again with `offset` increased by `limit` and the `source` from the previous response. The first search fetches a window of 50 results and caches it for an hour, so later pages are instant and consistent (yt-dlp returns results in a different order on every call, so each page cannot be fetched on its own).
- **`inLibrary` / `libraryAudioId`** tell whether the user already imported that URL.
- **`uploader` and `duration` are usually `null` for YouTube Music.** yt-dlp's fast search mode does not return them for that source. The artist and duration become known once the audio is fetched.

## Importing a playlist

A link to a public YouTube, YouTube Music or Spotify playlist (or Spotify album) becomes a playlist in the library. A `watch?v=…&list=…` link is a song, not a playlist.

1. `POST /api/v1/playlist-imports/preview` lists the songs, each with `estimatedBytes` and `inLibrary`. Nothing is downloaded or saved.
2. `POST /api/v1/playlist-imports` takes the picked songs as the preview gave them. It answers at once with the new, still empty playlist. `400` for more new songs than `PLAYLIST_IMPORT_MAX_SONGS`, `409` while another import of the user is running, `507` when the estimate does not fit in the user's quota.
3. The server works through the songs in the background. `GET /api/v1/playlist-imports` tells how far each import is and which songs failed. `retry` queues the failed ones again. `DELETE` stops an import or clears a finished one; the playlist and its songs stay.

- **One song at a time, for all users together**, with a pause of `YT_DLP_PAUSE_SECONDS` to twice that in between, so YouTube has less reason to refuse the server. Users take turns song by song. 50 songs take roughly a quarter of an hour.
- **Refused by YouTube:** after three failures in a row the server checks whether YouTube still answers. If not, all imports pause for 30 minutes (`paused`) and the songs keep their place. When only searches are refused, just the Spotify songs wait, because they have to be looked up.
- **Nothing to set up.** The worker starts with the app; there is no cron job. The queue is in the database, so restarts are harmless: a song that was interrupted starts over.
- **No duplicates.** A song that the user has already is added to the new playlist without downloading it again: the same video, or the same recording from anywhere else, which means the same title and artist and at most 3 seconds difference in length. Live versions, covers and remixes count as other songs.
- **Sizes are estimates**, 17 kB per second plus the cover. The quota is checked again before every song; when it is full, the rest of the import fails with "Storage is full".
- **Spotify only provides the names.** They are read from the public embed page of the playlist, without an account or API key. Each song is then looked up on YouTube by title, artist and length (at most 5 seconds apart). Live versions, covers, remixes and the like are skipped unless the title asks for them. That page shows the first 100 songs, is not an official API, and its use is not something Spotify permits: it can change or be blocked at any time, and the preview then answers `502`.

## Admin commands

Admin commands are options passed to the application jar. They run once the app has started, and **the app keeps running afterwards, so stop it with `Ctrl+C`** when the command prints its result.

| Option | What it does |
|---|---|
| `--create-admin` | Prompts for name, username, email and password, then creates an admin user whose email is already verified |
| `--promote-admin` | Prompts for a username and makes that existing user an admin. Does nothing if they already are |
| `--sync-audio-urls` | Backfills the source URL of audios imported before it was stored (details below) |
| `--invite-waitlist` | Emails the people on the waiting list (oldest first), one per free seat, so they can verify and claim it. Run it after raising `MAX_USERS` or when seats open up |
| `--reformat-audio` | Replaces the MP3s of audios imported from YouTube with the original M4A, which is about half the size (details below) |
| `--fix-mp3-durations` | Corrects the length of MP3s that do not say how long they are, in the file and in the database (details below) |
| `--limit=N` | With `--invite-waitlist`: invite at most N people. With `--reformat-audio`: try at most N audios. With `--fix-mp3-durations`: correct at most N audios |
| `--cleanup-unverified-users` | Deletes users who were sent a verification email and never answered. Admins and people on the waiting list are never touched. Lists each user it deletes |
| `--older-than-days=N` | Only with `--cleanup-unverified-users`: minimum age of the account (default `7`) |
| `--dry-run` | With `--sync-audio-urls`, `--reformat-audio`, `--fix-mp3-durations`, `--cleanup-unverified-users` or `--invite-waitlist`: shows what would change without writing anything |

`--create-admin` and `--promote-admin` can be combined in one run. The password prompt is hidden when a real terminal is attached.

### Running a command locally

Bash:

```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments="--create-admin"
```

PowerShell splits an unquoted `-Dname.with.dots=...` at the first dot, which makes Maven fail with `Unknown lifecycle phase ".run.arguments=..."`. Quote the whole argument:

```powershell
./mvnw spring-boot:run "-Dspring-boot.run.arguments=--create-admin"
./mvnw spring-boot:run "-Dspring-boot.run.arguments=--sync-audio-urls --dry-run"
```

Or stop PowerShell from parsing the rest of the line with `--%`:

```powershell
./mvnw --% spring-boot:run -Dspring-boot.run.arguments="--sync-audio-urls --dry-run"
```

Both forms were checked to pass the arguments through intact.

#### Environment variables in a terminal

The whole application starts before the command runs, so it needs the same environment variables as a normal run. A plain terminal does not see the `env` block of `.vscode/launch.json`; that block is only applied when the app is started from VS Code. Without it the app fails on startup with `'url' must start with "jdbc"`, because Spring uses the unresolved text `${DB_URL}` as the database URL.

Load the `env` block of the launch configuration into the current PowerShell session first (it understands the comments and trailing commas that `launch.json` allows):

```powershell
$raw = (Get-Content .vscode/launch.json -Raw) -replace '(?m)^\s*//.*$', '' -replace ',(\s*[}\]])', '$1'
$cfg = ($raw | ConvertFrom-Json).configurations | Where-Object { $_.name -eq 'Spring Boot - SonetopiaApiApplication' }
$cfg.env.PSObject.Properties | ForEach-Object { Set-Item -Path "env:$($_.Name)" -Value $_.Value }
```

Then run the command in the same window:

```powershell
./mvnw spring-boot:run "-Dspring-boot.run.arguments=--server.port=0 --sync-audio-urls --dry-run"
```

- The variables only exist in that PowerShell window. In a new window, load them again.
- Check `echo $env:DB_URL` first. It must start with `jdbc:`; if it is empty the loader did not run in the same session.
- `--server.port=0` avoids a clash when the dev server is already running.
- Starting the app applies any pending Flyway migrations to the database in `DB_URL`.
- Use local values only. Do not load a copy of the production environment: its database user, storage path and secrets do not belong on a dev machine (they will not even match the local database).
- The app keeps running after the command prints its result. Stop it with `Ctrl+C`.

### Running a command on the server

The command needs the same environment as the service, and it must not use the service's port. Pass `--server.port=0` so it picks a free one.

The service's environment file (`/etc/sonetopia-api.env`) is readable by root only, so `deploy` cannot `source` it. Let systemd load it instead: `systemd-run` reads the file as root and starts the process as `deploy`, exactly like the service does. Do not wrap the command in `sudo bash -c`, which would run the app as root and leave root-owned files in the storage directory.

```bash
sudo systemd-run --pty --wait --collect --uid=deploy --working-directory=/opt/sonetopia-api \
  -p EnvironmentFile=/etc/sonetopia-api.env \
  java -jar releases/sonetopia-api.jar --server.port=0 --create-admin
```

- `--pty` attaches your terminal, so interactive prompts such as the ones of `--create-admin` work.
- Replace `--create-admin` with any other option from the table above.
- Find the environment file and the `java` used by the service with `systemctl cat sonetopia-api.service` (`EnvironmentFile=` and `ExecStart=`).
- The app keeps running after the command prints its result. Stop it with `Ctrl+C`. Do not disconnect with `^]` three times: that only detaches the terminal and leaves the temporary unit running. If that happens, stop it with `sudo systemctl stop run-uNNN.service` (the unit name is printed as `Running as unit:`).

**The jar must contain the command.** Unknown options are ignored silently, so an old jar starts normally and prints nothing. If you see no `Checking N audio(s)...` line, deploy the new version first. A quick check:

```bash
unzip -l /opt/sonetopia-api/releases/sonetopia-api.jar | grep -c SyncAudioUrlsRunner
```

`0` means the jar is too old. The startup log shows the same thing: the new version validates one more Flyway migration than the old one.

### Syncing source URLs of existing audios

New imports save their URL automatically. For audios imported earlier, `--sync-audio-urls` reads the URL that yt-dlp embedded in the file's tags (`purl`, falling back to `comment`) and stores it, so search can mark them as already in the library.

Use the `systemd-run` form from the previous section, with these options in place of `--create-admin`:

```bash
# 1. See what would change
... java -jar releases/sonetopia-api.jar --server.port=0 --sync-audio-urls --dry-run

# 2. Apply it
... java -jar releases/sonetopia-api.jar --server.port=0 --sync-audio-urls
```

Run it after a deploy that includes the command. Deploying applies the migration that adds `audio.source_url` on startup, and the command fills it in.

The output lists one line per audio:

| Prefix | Meaning |
|---|---|
| `+` | URL found, will be (or was) stored |
| `-` | No URL in the tags, for example a manual upload. It stays empty |
| `!` | The file could not be read |

It only touches audios that have no URL yet, so it is safe to run again. Only a tag that is exactly one URL is used; free-text comments on uploaded files are ignored.

### Correcting the length of MP3s

Some MP3s with a variable bitrate do not say how long they are. Browsers then guess: the seek bar is wrong, and seeking lands in the wrong place. The API used to guess too, so the library could show `0:18` for a song of a minute.

New uploads and imports are corrected when they are stored. For audios stored earlier, run `--fix-mp3-durations` once, after deploying the first version that has it.

Make a backup first, because the command replaces files. Fill in `DB` and `STORAGE` as in [Reformatting YouTube imports to M4A](#reformatting-youtube-imports-to-m4a). The hard links take no extra space, and keep the old files:

```bash
sudo -u postgres pg_dump -Fc "$DB" > ~/before-mp3-durations.dump
sudo cp -al "$STORAGE/users" "$STORAGE-before-mp3-durations"
```

Then use the `systemd-run` form from [Running a command on the server](#running-a-command-on-the-server), with these options in place of `--create-admin`:

```bash
# 1. See what would change
... java -jar releases/sonetopia-api.jar --server.port=0 --fix-mp3-durations --dry-run

# 2. Try three, then play them in the app
... java -jar releases/sonetopia-api.jar --server.port=0 --fix-mp3-durations --limit=3

# 3. Do the rest
... java -jar releases/sonetopia-api.jar --server.port=0 --fix-mp3-durations
```

The output lists one line per audio that needs it, with the old and the new length:

| Prefix | Meaning |
|---|---|
| `+` | The length was (or will be) written into the file. The database is corrected too if it was wrong |
| `~` | The file was fine, only the length in the database was wrong |
| `!` | The file could not be read or written. It stays as it was |

- It adds one silent frame of about 200 bytes at the start of the audio. The tags, the cover and the audio itself are copied byte for byte, and the old file is only replaced once the new one has been checked.
- The extra bytes are not charged to the user's quota.
- Pick a quiet moment: someone who is listening to an audio while its file is replaced may hear a short glitch.
- It is safe to run again: files that say how long they are are skipped.
- When everything has worked for a few days, remove the backup: `sudo rm -r "$STORAGE-before-mp3-durations" ~/before-mp3-durations.dump`. To go back instead, follow the last step of [Reformatting YouTube imports to M4A](#reformatting-youtube-imports-to-m4a) with these names.

### Reformatting YouTube imports to M4A

Imports used to be converted to MP3, which made them about twice as large without sounding better. `--reformat-audio` fetches the original M4A of each one from YouTube again and replaces the MP3 with it. Nothing is converted, so no quality is lost. Files people uploaded themselves and imports from other sites are never touched.

This has to be done once, after deploying the first version that stores M4A. Pick a quiet moment: someone who is listening to an audio while it is replaced may have to start it again.

**1. Back up.** The old MP3s are deleted, so keep a way back. Look up the database name and the storage directory first:

```bash
sudo grep -E '^(DB_URL|AUDIO_STORAGE_PATH)=' /etc/sonetopia-api.env
```

Then fill them in. `cp -al` makes hard links: it takes no extra space, and the MP3s stay in the backup after the command deletes them. The backup has to be on the same disk as the storage directory.

```bash
DB=<database name>
STORAGE=<storage directory, without a slash at the end>

sudo -u postgres pg_dump -Fc "$DB" > ~/before-m4a.dump
sudo cp -al "$STORAGE/users" "$STORAGE-before-m4a"
```

**2. Deploy the API, then the web app right after it.** See [Deploy a new version](#deploy-a-new-version). An older web app saves a downloaded M4A under a name that ends in `.mp3`.

**3. Define a shortcut** for the `systemd-run` form from [Running a command on the server](#running-a-command-on-the-server). It lasts until you close the terminal:

```bash
sonetopia() {
  sudo systemd-run --pty --wait --collect --uid=deploy --working-directory=/opt/sonetopia-api \
    -p EnvironmentFile=/etc/sonetopia-api.env \
    java -jar releases/sonetopia-api.jar --server.port=0 "$@"
}
```

**4. Run these in order.** Stop each one with `Ctrl+C` once it prints its result (`Updated ...` or `Done.`):

```bash
sonetopia --sync-audio-urls              # make sure older imports have their URL
sonetopia --reformat-audio --dry-run     # see what would be fetched
sonetopia --reformat-audio --limit=3     # try three, then play and download them in the app
sonetopia --reformat-audio               # do the rest
```

The output lists one line per audio:

| Prefix | Meaning |
|---|---|
| `+` | Replaced, with the old and the new size |
| `-` | Kept, because the original is not smaller |
| `x` | Kept, because its video is unavailable on YouTube. These are listed again at the end, with their link |
| `!` | Kept, because something else went wrong, such as a download with another length than the stored audio |

- The MP3 is only deleted once the new file is in place and the database points at it, so it is safe to stop the command and run it again. Audios that are already M4A are skipped.
- The saved space is given back to each user's quota. Titles, covers, lyrics and playlists stay as they are.
- It waits 5 to 10 seconds between two videos, so that YouTube does not start to refuse the server. 250 audios take about half an hour longer because of it.
- Audios whose video is unavailable stay MP3 and keep playing. After five of those in a row it checks a video that is known to exist: if YouTube answers, it goes on, and if not, it stops.
- It also stops after five other failures in a row. Update yt-dlp or its cookies, then run it again.

**5. Remove the backup** when everything has worked for a few days. The disk space only comes back at this point:

```bash
sudo rm -r "$STORAGE-before-m4a" ~/before-m4a.dump
```

**If it has to be undone**, restore both parts of the backup. Everything people saved after the backup is lost:

```bash
sudo systemctl stop sonetopia-api.service
sudo -u postgres pg_restore --clean --if-exists -d "$DB" < ~/before-m4a.dump
sudo cp -a "$STORAGE-before-m4a/." "$STORAGE/users/"
sudo systemctl start sonetopia-api.service
```

## Deployment

Production runs as the systemd service `sonetopia-api.service`, as user `deploy`, behind nginx (`127.0.0.1:8081`).

### Deploy a new version

```bash
sudo -iu deploy
cd /opt/sonetopia-api

git pull origin main
./mvnw clean package -DskipTests

# Optional: keep the running jar so a bad release can be rolled back
cp releases/sonetopia-api.jar releases/sonetopia-api.previous.jar

install -o deploy -g deploy -m 644 target/sonetopia-api-1.0.0.jar releases/sonetopia-api.jar
sudo systemctl restart sonetopia-api.service
```

Then check that it came up:

```bash
sudo systemctl status sonetopia-api.service
sudo journalctl -u sonetopia-api.service -n 100 --no-pager
curl -s https://sonetopia-api.luckyabdillah.com/health
```

### Notes

- **Run `./mvnw test` before deploying**, on your own machine or on the server with its own test database ([Running the tests on the server](#running-the-tests-on-the-server)). The deploy build skips tests (`-DskipTests`) because they need a PostgreSQL they can wipe.
- **Database migrations run on startup** (Flyway). The app refuses to start if the schema does not match the entities, so check the journal after every deploy that adds a migration.
- **Use `sudo` with `journalctl`.** Without it only your own user's messages are shown, so the service log looks empty.
- **Rolling back:** `install ... releases/sonetopia-api.previous.jar releases/sonetopia-api.jar`, then restart. Migrations are not reverted, so only roll back across releases that did not change the schema.
- **Environment variables** belong to the service. Find where with `systemctl cat sonetopia-api.service` (look for `EnvironmentFile=` or `Environment=`). After editing, run `sudo systemctl restart sonetopia-api.service`; if the unit file itself changed, run `sudo systemctl daemon-reload` first.
- **yt-dlp breaks when YouTube changes.** If search or import suddenly fails everywhere, update it. For the standalone binary: `sudo /usr/local/bin/yt-dlp -U`. Otherwise update it the same way it was installed. An expired cookies file (`YT_DLP_COOKIES_PATH`) causes the same symptoms.

### Values currently used on the VPS

For reference, so they do not have to be looked up again:

| Setting | Value |
|---|---|
| `YT_DLP_PATH` | `/usr/local/bin/yt-dlp` |
| `YT_DLP_COOKIES_PATH` | `/home/deploy/sonetopia/yt-dlp-cookies.txt` |
| `YT_DLP_TIMEOUT_SECONDS` | `900` |
| `YT_DLP_MAX_DURATION_SECONDS` | `14400` (4 hours) |
| `YT_DLP_MAX_FILESIZE_MIB` | `500` |
| `USER_STORAGE_QUOTA_BYTES` | `262144000` (250 MB) |
| `MAX_USERS` | `150` |
| `PASSWORD_RESET_URL` | `https://<web app>/reset-password` |
| nginx `proxy_read_timeout` | `960s` |
| nginx `client_max_body_size` | `105m` |

### nginx

The site config is `/etc/nginx/sites-available/sonetopia-api.luckyabdillah.com`.

- `client_max_body_size` only affects multipart uploads. Keep it at least as large as `MAX_REQUEST_SIZE`. URL import sends a tiny JSON body and is not affected.
- `proxy_read_timeout` must be larger than `YT_DLP_TIMEOUT_SECONDS`, otherwise nginx cuts a long import off with a 504 before the app can answer. The default is only 60 seconds.

```nginx
location / {
    proxy_pass http://127.0.0.1:8081;
    proxy_read_timeout 960s;
    # ...
}
```

```bash
sudo nginx -t && sudo systemctl reload nginx
```

After a reload, connections that are already open (for example a browser tab that has been open for a while) can keep using the old configuration. Reload the page, or run `sudo systemctl restart nginx`, before concluding that a change did not work.

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `504` with an HTML page from nginx | nginx gave up waiting. Raise `proxy_read_timeout` above `YT_DLP_TIMEOUT_SECONDS` (see above) |
| `504` with `"Audio fetch timed out"` | The app's own timeout. Raise `YT_DLP_TIMEOUT_SECONDS`, and keep nginx above it |
| `422` `"Audio file must not exceed N MiB"` | The audio is over `YT_DLP_MAX_FILESIZE_MIB` |
| `422` `"Audio duration must not exceed N minutes"` | The video is over `YT_DLP_MAX_DURATION_SECONDS` |
| `502` `"YouTube is refusing this server right now"` | YouTube answered `403`, `429` or a bot check. It usually passes by itself. If it does not, update yt-dlp, check that deno is installed, and renew the cookies |
| `422` `"This video is not available"` | The video is private, deleted or blocked in the country of the server |
| `422` `"This link is not supported"` | yt-dlp does not know the site, or its audio is copy-protected |
| `422` `"Unable to fetch from the provided URL"` | yt-dlp failed for another reason. Look for `yt-dlp failed for` or `yt-dlp produced no audio file` in `sudo journalctl -u sonetopia-api.service`. Common causes are an outdated yt-dlp or expired cookies |
| `502` `"Search is currently unavailable"` | Every search source failed. The reason is logged after `yt-dlp search via ... failed with exit code`. Search runs without cookies first (YouTube can answer `403` to searches that carry account cookies) and retries with cookies only if that fails. `YouTube refuses searches of this server` means that a source is skipped for 10 minutes |
| `Requested format is not available` in the log, with a `[jsc]` / `challenge solving failed` warning | yt-dlp's JS challenge solver does not work with the installed deno. Update yt-dlp (use the standalone `yt-dlp_linux` binary, not the Python zipapp) and deno |
| A song shows the wrong length, or seeking lands in the wrong place | An MP3 that does not say how long it is, stored before the API corrected those. Run `--fix-mp3-durations` (see [Correcting the length of MP3s](#correcting-the-length-of-mp3s)) |
| An admin command starts the app but prints nothing | The jar in `releases/` does not contain the command yet. Deploy first (see [Running a command on the server](#running-a-command-on-the-server)) |
| `Permission denied` when sourcing `/etc/sonetopia-api.env` | The file is root-only. Use `systemd-run` as described in [Running a command on the server](#running-a-command-on-the-server) |
| `413` from nginx | A multipart upload is larger than `client_max_body_size` |

To see the real error body of a failing request, use `curl -i` so the status line and body are both shown:

```bash
curl -i -X POST https://sonetopia-api.luckyabdillah.com/api/v1/audio/fetch \
  -H "Authorization: Bearer <access token>" \
  -H "Content-Type: application/json" \
  -d '{"url":"https://www.youtube.com/watch?v=..."}'
```

A JSON body comes from the app. An HTML body comes from nginx.
