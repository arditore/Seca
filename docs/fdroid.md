# Publishing Seca on F-Droid

Where each app stands, what this repository has to keep satisfying for F-Droid to rebuild it,
and what a new release has to do in what order.

| App | F-Droid | IzzyOnDroid |
|---|---|---|
| Seca Contacts | **published** ([!49024](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/49024)), reproducible | requested ([#922](https://codeberg.org/IzzyOnDroid/repodata/issues/922)) |
| Seca Phone | **published** ([!49025](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/49025)), reproducible | requested ([#923](https://codeberg.org/IzzyOnDroid/repodata/issues/923)) |
| Seca Messages | **published** ([!49106](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/49106)), reproducible, both native libraries built from source | requested ([#924](https://codeberg.org/IzzyOnDroid/repodata/issues/924)) |

The reproducible build is not a claim. For 0.1.0-beta14, the APK f-droid.org serves has the
same SHA-256 as the one attached to the GitHub release, for all three:

```text
8f8cd46ac5c907f4d019688e50d1b63193efb6a98149be6229fdadfaeaef0b3b  seca-contacts
ccdf23065277cfdf57b6b5abc908f3dc15235172467c78bf97a4ffd1a33e9b70  seca-phone
215b7d37d8206219428497a985bccde1337579f3969a5c4e15fa671ef24deabe  seca-messages
```

0.1.0-beta15 is published and waiting for their queue. These are the bytes attached to the
release here, which is what their rebuild has to match; nothing is claimed about it until it
has run:

```text
5e645c08e358340b74dd85e4f780cb7b6b80dc96df911c3dd02aa36dd77dbdb3  seca-contacts
9bba09fc74f00d9c4bba33d9ecc646010438e2f04f9ad1f085834686e37f7056  seca-phone
1d49b6df4090169ed66704278c861952824b046f683c34836a7af0cf73544e5e  seca-messages
```

Their server rebuilt each one from the tag, found the same bytes, and distributes ours with
this project's signature. It held for 0.1.0-beta10 and beta13 before this, and through a change to the
build itself in between, which is the interesting part: the property is maintained, not lucky.

All three follow new tags by themselves (`AutoUpdateMode: Version`), so a release here reaches
F-Droid without a merge request — as long as the APK published here stays reproducible, which
means building it the way their server does. Their queue means F-Droid trails the release here
by a few days, and `fdroid/metadata/` in this repository is a copy of what `fdroiddata` carries,
not the other way round.

## Decisions taken

- **Beta tags ship.** `UpdateCheckMode: Tags` follows every tag, so `v0.1.0-beta6` and the ones
  after it are published as updates. To publish only stable versions later, narrow it to
  `Tags ^v[0-9.]+$`.
- **Our signature everywhere.** F-Droid signs with its own key unless it can rebuild, byte for
  byte, the APK published here; then it distributes ours instead. That choice cannot be undone
  once an app is published, so it is made now: `Binaries` and `AllowedAPKSigningKeys` are in all
  three recipes, and the APKs attached to each GitHub release are built the way their server
  builds them. Anyone can therefore move between F-Droid and GitHub without reinstalling.

## What F-Droid asks for, and where it stands here

- **A FOSS license.** `LICENSE`, GPL-3.0-or-later. Seca Messages links libsignal (AGPL-3.0), so
  that binary is AGPL-3.0-or-later; its metadata says so.
- **Public source code, kept up to date.** github.com/arditore/Seca.
- **A git tag per release**, and the recipe points at the **full commit hash** of that tag, never
  at the tag name: a tag can be moved, a hash cannot.
- **Listing texts in the repository.** `apps/<app>/fastlane/metadata/android/en-US/` carries the
  title, the short description (under 80 characters), the full description, the icon, the
  screenshots and one changelog per versionCode (under 500 characters). French is there too.
- **No proprietary dependency.** The `verifyReleaseNoProprietaryDependencies` task fails the build
  if a Google artifact reaches an app's runtime classpath; it runs as part of `check`.
- **Dependencies built from source or taken from the repositories F-Droid allows** (Maven Central,
  Google Maven, Sonatype, JFrog, JitPack, Clojars). Seca Contacts and Seca Phone take everything
  from Maven Central and Google Maven. Seca Messages needs libsignal, which is neither: see below.
- **Nothing hidden from their scanner.** `scanignore` tells it to look away, and reviewers ask for
  it to be removed. Instead, `settings.gradle.kts` marks the block that names where libsignal
  comes from, and each recipe patches that block in `prebuild`, before the scan runs: Seca
  Contacts and Seca Phone delete it, Seca Messages replaces it with `mavenLocal()`.

## Seca Messages: libsignal built from source

`org.signal:libsignal-android` is published on Signal's own Maven repository, which F-Droid does
not take, and it ships prebuilt native libraries, which F-Droid does not accept either. So the
recipe in `fdroid/metadata/com.seca.messages.yml` compiles it:

1. `sudo` installs the build tools and **Debian's `rustup` package** — their reviewers do not want
   the upstream installer script downloaded and run.
2. `srclibs` checks out `libsignal@v0.102.2`, defined by `fdroid/srclibs/libsignal.yml`.
3. `prebuild` selects the Rust version libsignal pins (1.98.1), adds the two Android targets, and
   runs libsignal's own build for `android-aarch64` and `android-arm` — the two ABIs Seca Messages
   ships — then publishes `libsignal-android` and `libsignal-client` into the local Maven folder.
4. The patched `settings.gradle.kts` takes libsignal from there.

This repository is ready for it: `settings.gradle.kts` takes libsignal from wherever
`seca.libsignal.repo` points (a folder, or `mavenLocal`), and falls back to Signal's repository
when nothing is said. `apps/messages/build.gradle.kts` takes its NDK version from
`seca.ndkVersion` the same way, defaulting to the one F-Droid builds with.

**What has been proven, and where.** The recipe was run on Ubuntu 24.04, the family F-Droid builds
on. libsignal 0.102.2 compiled from its Rust sources for `arm64-v8a` and `armeabi-v7a`, both
artifacts published into the local Maven folder, and Seca Messages then built against them: a
23 MB APK, from sources all the way down. Their own build server did the same, in 31 minutes.

Getting there taught the recipe what it was missing: `protobuf-compiler` and `libprotobuf-dev`,
`cmake` with `ninja-build`, `clang` with `libclang-dev`, the flag that keeps libsignal to the two
ABIs this app ships (`-PandroidArchs=aarch64,arm`), and that publishing the Android artifact alone
is not enough — `libsignal-android` depends on `libsignal-client`, which must be published too.

## Building the APKs that get published

For F-Droid to rebuild what is published here, both builds have to be made the same way. The
release APKs are therefore built on Linux (WSL Ubuntu 24.04 here, Debian there), with the same
build tools 36.0.0 and the same NDK 28.0.13004108, and only signed on the machine that holds the
key — signatures are stripped before the two builds are compared, so signing where the key lives
changes nothing.

**Build the APKs from the commit the tag will point at, and no earlier one.** Not a convention: a
requirement with teeth. Android Gradle Plugin writes the commit it built from into every release
APK, as `META-INF/version-control-info.textproto`:

```text
repositories {
  system: GIT
  local_root_path: "$PROJECT_DIR"
  revision: "<the full hash of HEAD at build time>"
}
```

So an APK built from one commit and published against a tag pointing at the next one differs
from what F-Droid rebuilds, in those 120 bytes, even when not a line of code changed between the
two. A commit that only fixes a changelog typo is enough to break it. This was found the slow
way, by two builds whose APK hashes differed when only three changelog files had changed.

The folder the build runs in is not a problem, which is worth stating because it is the obvious
suspicion: AGP writes `$PROJECT_DIR` rather than the real path. Checked rather than assumed, by
building one commit twice in two different folders and comparing: byte for byte identical, all
three apps, and identical again to a third build of the same commit in a third folder.

Three more things had to be fixed, all found by comparing their build against ours:

1. **Signing must not touch the archive.** `apksigner` re-aligns an APK as it signs, which moves
   every entry and breaks the signature copy their verification does. `--alignment-preserved`
   leaves the archive exactly as the build produced it, so the signature is all that is added.
2. **BoringSSL writes absolute paths into libsignal's native library**, through the `__FILE__` of
   its assertions, and two machines never share that path. Both builds now compile it with
   `-ffile-prefix-map=<libsignal>=.`, which makes those paths relative.
3. **The GNU build id.** With the paths fixed, their library and ours still differed by exactly 8
   bytes in 8.9 MB: the id the linker computes from debug information that still names local
   folders, and which survives the stripping that removes that information. libsignal asks for it
   itself, in `rust/bridge/jni/build.rs`, after anything passed on the command line, so the recipe
   changes the request rather than the flags around it.

Proven twice over: libsignal built from scratch in two different folders gives byte-identical
libraries for both ABIs, and F-Droid's own server rebuilt all three published APKs and verified
them — `...successfully verified`. The whole procedure is: build in Linux, sign with the key kept
off the build machine, attach the APKs to the GitHub release, and only then push the tag.

## Seca Messages: what the second review asked for

A second reviewer went through 0.1.0-beta6 in detail on 3 October, and the merge request was
closed on 1 November for having had no answer in between. It was reopened with the three points
below answered, and merged: Seca Messages is published.

1. **The licence had to agree with itself.** The metadata said AGPL-3.0-or-later, because the app
   links libsignal, while the repository said GPL. Seca Messages now carries its own
   `apps/messages/LICENSE`, the AGPL, and the README says which app is under which.
2. **Picture messages are supported, both ways.** This was the reviewer's sharpest point. As the
   default SMS app, Seca Messages is the only app the phone hands a WAP push to, so for a while
   adopting it cost a user their picture messages without a word. They arrive and are shown
   since beta 10. Sending was built in beta 11 but no message reached anybody: the recipient's
   address was written the way the sender's is, so the carrier accepted every message and had
   nowhere to send it, while the sending phone showed it as sent. Fixed in beta 12, the first
   release where a picture, a video, a file, a contact card or a voice message actually arrives
   through the carrier. Beta 13 fixed the other half: a part that names its type in plain words,
   which is the form Seca's own composer writes, made the reader give up, so a picture sent by
   Seca was stored by Seca with no parts at all. Group conversations over MMS are still to come,
   and the listing says so rather than claiming otherwise.
3. **secp256k1 was a prebuilt binary, and is not any more.**
   `fr.acinq.secp256k1:secp256k1-kmp-jni-android` ships `libsecp256k1-jni.so`, which F-Droid does
   not accept any more than libsignal's. The recipe builds it from the `Secp256k1Kmp` srclib, the
   way `com.gorunjinian.metrovault` already does: the SDK's own cmake, the submodule checkout, and
   the same `-Wl,--build-id=none` the linker needs for the library to come out the same on two
   machines. The APK published here carries that same from-source library, built in WSL by
   `scratchpad/wsl-secp256k1.sh`, or their reproducibility check would fail.

   The patched repository block is an `exclusiveContent` naming `org.signal` and the module
   `fr.acinq.secp256k1:secp256k1-kmp-jni-android`, so Maven Central cannot answer for either and
   no prebuilt library can slip back in. It names that one module rather than the whole group on
   purpose: `secp256k1-kmp-jni-common` is a Kotlin wrapper with no binary in it, and it is not
   published locally. A bare `mavenLocal()` among the other repositories, as the first draft had,
   would have let Maven Central answer first and ship the prebuilt library after all — their
   reviewer caught that before the build did.

**The check that proves it, before publishing:** every native library in the APK, stripped of its
build id and of any absolute path. `strings -a` and `readelf -n` over `lib/*/*.so` must come back
empty for `/home/`, `/opt/`, `/builds/` and `Build ID` on the two libraries built here. The three
AndroidX libraries keep their build ids, which is harmless: both sides download the same file.

## Publishing a new version

### F-Droid

The three merge requests against <https://gitlab.com/fdroid/fdroiddata> are merged, so nothing
needs an account any more: their bot opens the merge request for each new tag by itself, and the
recipes in `fdroid/metadata/` are kept here only as a copy of what it maintains there.

**Attach the APKs to the GitHub release before pushing the tag, not after.** `Binaries:` points
at a file named after the tag, and their build runs as soon as the tag exists. Beta 11 was tagged
seventeen hours before its APKs went up, their build landed in that window with nothing to fetch,
and someone opened [issue #45](https://github.com/arditore/Seca/issues/45) about it.

A draft release does both halves in the right order: GitHub creates no tag for a draft, so the
APKs can be uploaded first and the tag appears, with the files already behind it, the moment the
release is published. The APKs must be built from the commit the draft targets, for the reason
above.

Should a recipe ever need changing by hand, the three fields that move are `versionName`,
`versionCode` and `commit` (the full hash, never the tag name), plus `CurrentVersion` and
`CurrentVersionCode`. While a merge request is waiting, a new release goes into that same merge
request rather than a new one: push the updated recipe to its branch. Their reviewer asked for
exactly that, and a recipe left pointing at an older commit would have them test a version
nobody runs any more.

### IzzyOnDroid, requested

One request per app, filed on 19 November 2026:

| App | Request |
|---|---|
| Seca Contacts | [#922](https://codeberg.org/IzzyOnDroid/repodata/issues/922) |
| Seca Phone | [#923](https://codeberg.org/IzzyOnDroid/repodata/issues/923) |
| Seca Messages | [#924](https://codeberg.org/IzzyOnDroid/repodata/issues/924) |

Requirements met before asking: APKs signed with the release key, attached to the latest GitHub
release, under 30 MB, no debuggable or testOnly flag, fastlane metadata in the repository.

This page has now said Codeberg, then GitLab, then Codeberg again, so it is worth writing down
why rather than quietly changing it a third time. `gitlab.com/IzzyOnDroid/repo` **is archived
and read-only**; the project moved to Codeberg and the maintenance tracker there is where
requests go. Checked rather than assumed: the GitLab page says archived, and
`apt.izzysoft.de/fdroid/index/info` names the Codeberg tracker.

Two notes for whoever files the next one. The template is a Forgejo form, so the web UI applies
the `app-request` and `needs/apk-scan` labels by itself; a request filed through the API carries
no labels, because only their maintainers may set them, and theirs get added on triage. And the
fastlane metadata is per app here, at `apps/<app>/fastlane/metadata/android/`, not at the root,
which their scanner has to be told.

Their template asks for the source link, the licence, categories, a summary, a description,
command-line build instructions, and, this one needing a decision rather than a form filled in,
**how far "AI" tools were used in development**, with a required level from None to Dominant and
a free-text explanation. It is a fair question and it is asked of everyone. The answer given was
*Substantial*, with the two accountability boxes ticked and three named bugs as evidence that the
level is checkable.

Expect a question about the permissions Seca asks for; the
answer is in each app's full description: SMS and call log are what a messaging app and a dialer
do, Seca Contacts and Seca Phone have no `INTERNET` permission at all, and Seca Messages uses it
only for Seca Link, which is off by default.
