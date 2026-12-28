# Third-party code notice

The source code in this module is vendored from the
[Thunderbird for Android](https://github.com/thunderbird/thunderbird-android)
project (formerly K-9 Mail), specifically the `mail/common` and
`mail/protocols/imap` modules, plus small compatibility shims replacing the
upstream `core/common`, `legacy/logging`, and `feature/mail/folder/api`
dependencies (`net.thunderbird.*` packages).

Thunderbird for Android is licensed under the Apache License, Version 2.0.
The original license text is available in the repository root `LICENSE` file
and at <https://www.apache.org/licenses/LICENSE-2.0>.

This project is not affiliated with or endorsed by MZLA Technologies
Corporation or the Mozilla Foundation. "Thunderbird" is a trademark of the
Mozilla Foundation; it is used here only to credit the origin of the code.

Local modifications are limited to the compatibility shims noted above and the
following patches, each marked with a `Wren patch:` comment at the site:

- `com/fsck/k9/mail/store/imap/RealImapStore.kt` — `permanentFlagsIndex` is a
  `ConcurrentHashMap.newKeySet()` rather than a `mutableSetOf()` (it is written
  by `RealImapFolder` on every folder open and during FETCH flag parsing), and
  `_combinedPrefix` is `@Volatile`. Wren's `MailService` runs IMAP operations
  concurrently on one store, which upstream's callers do not. `pathPrefix`,
  `pathDelimiter` and `combinedPrefix` remain unsynchronized while the first
  connection opens; `MailService` therefore warms each store with a single
  INBOX probe, under its lock, before running operations concurrently.
- `com/fsck/k9/mail/ssl/LocalKeyStore.kt` — `getCertificates()` added, a
  read-only enumeration of the stored trust exceptions for Wren's
  trusted-certificates screen. Upstream has no listing API.
- `com/fsck/k9/mail/store/imap/FolderListItem.kt` and `RealImapStore.kt` —
  `FolderListItem` carries the raw LIST attributes. Upstream folds `\Archive`
  and `\All` into `FolderType.ARCHIVE`, and Wren's archive action has to
  prefer `\Archive`.
- `com/fsck/k9/mail/store/imap/ImapStore.kt` and `RealImapStore.kt` —
  `hasCapability()` added. Wren only archives to `\All` on Gmail, which it
  recognises by the `X-GM-EXT-1` capability.

The vendored sources are otherwise unmodified from upstream.
