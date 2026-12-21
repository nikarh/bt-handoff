# Releasing

## How a release happens

1. Run the **Create a release PR** workflow (Actions → Create a release PR → patch / minor / major; `current` for the
   first release). It bumps the version in `linux/Cargo.toml`, which is also the app's (`android/app/build.gradle.kts`
   reads it), regenerates `CHANGELOG.md` with git-cliff from the conventional commits, and opens a pull request
   titled `Release vX.Y.Z` with the release notes as its body.
2. Review and merge it. The **Release** workflow tags the merge commit, creates the GitHub release with the notes,
   and runs Publish.
3. The **Publish** workflow publishes only a tag whose commit is on `main`. It builds:
   - the daemon for x86_64 and aarch64 with cargo-auditable, which embeds the list of crates in the binary: with zig,
     linked against glibc 2.28 and static with musl (TLS and AES-GCM by ring); and natively on Ubuntu 22.04 with
     the system's OpenSSL 3 (`--no-default-features --features openssl`). It checks that the glibc builds need no
     newer glibc (2.28; 2.35 for OpenSSL) and no library but glibc's own (and OpenSSL 3's and libgcc_s), that the
     musl builds are static, and that all carry their crates;
   - the app, unsigned, with Gradle. A job of its own, holding nothing but the Android keystore, signs it with the
     runner's `apksigner` (APK signature schemes v2 and v3) and checks the signature is the certificate in
     [`apk-signing-cert.sha256`](apk-signing-cert.sha256).

   It signs GitHub attestations of the provenance of every file and the SBOM of each archive, writes `SHA256SUMS`
   and its GPG signature, uploads everything to the release, then downloads it again as anyone would and verifies
   the signature, the checksums and the APK's certificate.

Every push to `main` also updates the `latest` pre-release (the **Latest** workflow): the tag moves to the new
commit, the notes list the unreleased changes, and Publish uploads the same files, signed the same way, with the
version marked as a build of main (`0.1.1-dev.205+abc1234`: the commits up to it, so it grows with every push, and
the commit; from `BT_HANDOFF_VERSION_SUFFIX`), in `bt-handoff --version` and the app's version name. The pre-release
is never marked as GitHub's latest release, so `releases/latest` keeps pointing at the newest `vX.Y.Z`.

The app's version code is the number of commits up to the build (`BT_HANDOFF_VERSION_CODE`): `main` is linear and
never rewritten, so it grows from a release to the builds of main after it and on to the next release, and either
installs over the other.

Asset names never change, so `https://github.com/nikarh/bt-handoff/releases/latest/download/<name>` always points at
the newest file:

| Asset | Contents |
| --- | --- |
| `bt-handoff-x86_64-linux-gnu.tar.gz`, `bt-handoff-aarch64-linux-gnu.tar.gz` | The daemon linked against glibc (2.28 or later: RHEL/Alma/Rocky 8, Debian 10, Ubuntu 18.10 and newer) |
| `bt-handoff-x86_64-linux-gnu-openssl.tar.gz`, `bt-handoff-aarch64-linux-gnu-openssl.tar.gz` | The daemon linked against glibc 2.35 and the system's OpenSSL 3 (Debian 12, Ubuntu 22.04, RHEL 9, Fedora and newer) |
| `bt-handoff-x86_64-linux-musl.tar.gz`, `bt-handoff-aarch64-linux-musl.tar.gz` | The static daemon (musl), for any Linux |
| `bt-handoff-<arch>-linux-<gnu\|gnu-openssl\|musl>.tar.gz.spdx.json` | The SBOM of each archive (SPDX 2.3 JSON, by Syft): the crates its binary is built from |
| `bt-handoff.apk` | The Android app (Android 12 or later), signed with the release key |
| `bt-handoff-mapping.txt.gz` | R8's map of the app's class names, to decode its stack traces (`retrace`) |
| `SHA256SUMS`, `SHA256SUMS.asc` | Checksums of all of the above and their detached GPG signature |

Each archive is flat: `bt-handoff` (mode 0755), `bt-handoff.service` (the systemd user unit, which runs
`~/.local/bin/bt-handoff daemon`), `README.md`, `CHANGELOG.md`, `LICENSE-MIT` and `LICENSE-APACHE`. Publish deletes
any file a release has that the new build doesn't, so older names go away from `latest` too.

Dependabot proposes an update only once it is a week old, and its pull requests are merged by the **Auto-merge**
workflow once every required check is green, except updates of GitHub Actions, which are merged by hand.

### Credentials

The workflows act with their own `GITHUB_TOKEN`, which is good for one repository and one run: no credential outlives
a run or reaches another repository. Its events start no workflows, so each workflow starts the next itself: Release
and Latest call Publish, and Create a release PR approves the checks of the pull request it opens (GitHub holds them
for approval, as an outside contributor's).

Publish keeps the tools apart from the credentials, one per job: the builds (cargo, zig, syft, Gradle and its
plugins) run with a read-only token and no secrets; the APK signing (the Android keystore and no token at all,
`apksigner` only), the attestations (GitHub's OIDC token, `actions/attest` only), the checksum signing (the GPG key
and no token at all, `scripts/sign-release.sh`) and the upload (`contents: write`, gh) each get only what they need,
and run nothing else.

## Verifying a download

```sh
base=https://github.com/nikarh/bt-handoff/releases/latest/download
curl -fLO "$base/SHA256SUMS" -fLO "$base/SHA256SUMS.asc" -fLO "$base/bt-handoff-x86_64-linux-musl.tar.gz"
curl -fsSL https://raw.githubusercontent.com/nikarh/bt-handoff/main/docs/signing-key.asc | gpg --import
gpg --verify SHA256SUMS.asc SHA256SUMS      # Good signature from "bt-handoff releases", key 75E43ADF…72B977F6
sha256sum --check --ignore-missing SHA256SUMS
gh attestation verify bt-handoff-x86_64-linux-musl.tar.gz --repo nikarh/bt-handoff   # built by this repository
```

The APK's signing certificate, for `apksigner verify --print-certs bt-handoff.apk` or
[AppVerifier](https://github.com/soupslurpr/AppVerifier):

```
dev.nikarh.bthandoff
04:32:0D:D3:35:D2:DA:98:41:B0:67:22:C9:84:00:93:27:60:73:46:3F:FF:18:36:25:D6:96:A7:6D:4A:29:56
```

## One-time setup

### The `release` environment

The `release` environment (Settings → Environments) only allows the `main` branch and `v*` tags, and holds the keys,
each used by one job of Publish alone:

| Secret | Value | Used by |
| --- | --- | --- |
| `GPG_PRIVATE_KEY` | ASCII armored private key that signs `SHA256SUMS` | Sign |
| `GPG_PASSPHRASE` | Its passphrase | Sign |
| `ANDROID_KEYSTORE` | The app's release keystore (PKCS12), base64 | Sign the APK |
| `ANDROID_KEYSTORE_PASSWORD` | Its password (the store's and the key's) | Sign the APK |

### GPG signing key

"bt-handoff releases" (`75E43ADFF50B72174D705E31DDE3924572B977F6`, ed25519, until 2029-12-20) is in the maintainer's
GPG keyring, its passphrase in the desktop keyring (`secret-tool lookup service bt-handoff-release-gpg`). The public
key is [`signing-key.asc`](signing-key.asc).

### APK signing key

The keystore (PKCS12, key `bt-handoff`, RSA 4096, `CN=bt-handoff`, valid until 2056-12-21) exists only in the
maintainer's desktop keyring, base64 (`secret-tool lookup service bt-handoff-android-keystore`), with its password
(`secret-tool lookup service bt-handoff-android-keystore-password`). Its certificate's SHA-256 is in
[`apk-signing-cert.sha256`](apk-signing-cert.sha256); Publish refuses an APK signed with any other. Android installs an
update only if it is signed with the same key, so losing it means users reinstall the app.

To set the secrets again:

```sh
R=nikarh/bt-handoff
secret-tool lookup service bt-handoff-release-gpg | gh secret set GPG_PASSPHRASE --env release --repo $R
secret-tool lookup service bt-handoff-release-gpg \
  | gpg --batch --pinentry-mode loopback --passphrase-fd 0 --armor \
    --export-secret-keys 75E43ADFF50B72174D705E31DDE3924572B977F6 \
  | gh secret set GPG_PRIVATE_KEY --env release --repo $R
secret-tool lookup service bt-handoff-android-keystore | gh secret set ANDROID_KEYSTORE --env release --repo $R
secret-tool lookup service bt-handoff-android-keystore-password \
  | gh secret set ANDROID_KEYSTORE_PASSWORD --env release --repo $R
```
