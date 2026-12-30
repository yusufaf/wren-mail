# Changelog

## [0.3.0](https://github.com/yusufaf/wren-mail/compare/v0.2.1...v0.3.0) (2026-12-30)


### Features

* **archive:** discover the archive folder through IMAP SPECIAL-USE ([#47](https://github.com/yusufaf/wren-mail/issues/47)) ([375acb5](https://github.com/yusufaf/wren-mail/commit/375acb544730369674c9830e42c1c77e406d8f37))


### Bug Fixes

* **message:** report a message the server no longer has ([#61](https://github.com/yusufaf/wren-mail/issues/61)) ([4eeeeb3](https://github.com/yusufaf/wren-mail/commit/4eeeeb38f094291bc68d15f7d9e009753587a08b))
* **sync:** clear queued actions and the cached inbox when the account changes ([#68](https://github.com/yusufaf/wren-mail/issues/68)) ([18c9e04](https://github.com/yusufaf/wren-mail/commit/18c9e04fb8f5c98244a4a254a43ebd145cf2fe38))
* **sync:** keep actions sent during an inbox refresh applied ([#73](https://github.com/yusufaf/wren-mail/issues/73)) ([1a24769](https://github.com/yusufaf/wren-mail/commit/1a247693a8fab8c1b01b8522ea4f764235320eca))
* **sync:** keep other queued actions when an archive is undone ([#69](https://github.com/yusufaf/wren-mail/issues/69)) ([dfa3130](https://github.com/yusufaf/wren-mail/commit/dfa3130b697ef631e9e7c2999bf406df3bafa4be))
* **sync:** keep the newer inbox when two fetches overlap ([#76](https://github.com/yusufaf/wren-mail/issues/76)) ([4f97ea6](https://github.com/yusufaf/wren-mail/commit/4f97ea6a0781191894982d6199a2baad0e3a92fe))
* **sync:** park and surface an action the server keeps rejecting ([#62](https://github.com/yusufaf/wren-mail/issues/62)) ([401c1cd](https://github.com/yusufaf/wren-mail/commit/401c1cd01d52f81ab74a86493603ef9cb34ee38d))

## [0.2.1](https://github.com/yusufaf/wren-mail/compare/v0.2.0...v0.2.1) (2026-12-22)


### Bug Fixes

* **message:** show the body when the server sends headers last ([#59](https://github.com/yusufaf/wren-mail/issues/59)) ([31ddb98](https://github.com/yusufaf/wren-mail/commit/31ddb98d174627a38679b3e491b40f28fc9f5fa4))

## [0.2.0](https://github.com/yusufaf/wren-mail/compare/v0.1.0...v0.2.0) (2026-12-21)


### Features

* **account:** encrypt the stored IMAP password with a Keystore key ([#44](https://github.com/yusufaf/wren-mail/issues/44)) ([7c3de4a](https://github.com/yusufaf/wren-mail/commit/7c3de4a744e6a1981495b6ec2f62f053f485e1cc)), closes [#41](https://github.com/yusufaf/wren-mail/issues/41)
* **search:** search the inbox on the server ([#57](https://github.com/yusufaf/wren-mail/issues/57)) ([d696a91](https://github.com/yusufaf/wren-mail/commit/d696a91c355149a2ec8f7c2d4a5460cbd91b097e))


### Bug Fixes

* **inbox:** list the newest message first ([#58](https://github.com/yusufaf/wren-mail/issues/58)) ([0bf5c7f](https://github.com/yusufaf/wren-mail/commit/0bf5c7fb33c1e88924e29b53be39dbceb4a79962))
* **sync:** keep a rejected pending op from blocking the queue and the refresh ([#50](https://github.com/yusufaf/wren-mail/issues/50)) ([f21e4a3](https://github.com/yusufaf/wren-mail/commit/f21e4a3edafe331d9912eb05622a8de40e1374ba))

## 0.1.0 (2026-10-15)

First release of Wren, a standalone email client for Wear OS that reads and triages IMAP mail directly on the watch.

What it does:

* Account setup on the watch: server, port, SSL/TLS or STARTTLS, username and app password, with a prompt to trust a self-signed or mismatched certificate (trust exceptions can be revoked)
* Inbox with sender, subject, time and unread state, cached with Room and synced about every 15 minutes
* Plain-text message reading, with HTML-only mail converted to text
* Archive, delete, flag and mark read/unread, from the message or by swiping or long-pressing an inbox row; actions that fail offline are queued and retried
* A minified release build signed with the release key. See "Verify the download" in the README.

Not in this release: compose and reply, HTML rendering, attachments, push (IMAP IDLE) and OAuth.


### Features

* **ui:** accept and revoke certificate trust exceptions ([#18](https://github.com/yusufaf/wren-mail/issues/18)) ([1f3b071](https://github.com/yusufaf/wren-mail/commit/1f3b071844777171ab4f5681ca2490c7908ad660)), closes [#16](https://github.com/yusufaf/wren-mail/issues/16) [#17](https://github.com/yusufaf/wren-mail/issues/17)
* **ui:** explain an IP host that the certificate names only as its common name ([#28](https://github.com/yusufaf/wren-mail/issues/28)) ([5876834](https://github.com/yusufaf/wren-mail/commit/5876834f1ab4a89b6d49590f386971f774726f48)), closes [#25](https://github.com/yusufaf/wren-mail/issues/25)
* **ui:** explain why a server certificate failed validation in the trust prompt ([#20](https://github.com/yusufaf/wren-mail/issues/20)) ([a785691](https://github.com/yusufaf/wren-mail/commit/a785691210730d52a2f13224a5a56212ac9febd9)), closes [#19](https://github.com/yusufaf/wren-mail/issues/19)


### Bug Fixes

* **mailkit:** evict cached TLS context when trust exceptions change ([#15](https://github.com/yusufaf/wren-mail/issues/15)) ([fcce2f0](https://github.com/yusufaf/wren-mail/commit/fcce2f060d3df44db635fc39fff7448dc1eafad7)), closes [#13](https://github.com/yusufaf/wren-mail/issues/13)
* **mailkit:** scope the archive folder check and the store lock ([#14](https://github.com/yusufaf/wren-mail/issues/14)) ([2d07159](https://github.com/yusufaf/wren-mail/commit/2d07159eaa145f2ff4b5ab57f94ef9ea24ee9d41)), closes [#11](https://github.com/yusufaf/wren-mail/issues/11) [#12](https://github.com/yusufaf/wren-mail/issues/12)
* **security:** keep account data out of backups and device transfer ([#36](https://github.com/yusufaf/wren-mail/issues/36)) ([cee3178](https://github.com/yusufaf/wren-mail/commit/cee3178ca3bcd6e37b31b9c3f9e9ae8461edeec6))
* **ui:** ignore a fast second tap on the hostname-mismatch trust confirmation ([#26](https://github.com/yusufaf/wren-mail/issues/26)) ([b5f8f07](https://github.com/yusufaf/wren-mail/commit/b5f8f07d1c32c12089b2d9a497df08468dbf1b6c)), closes [#21](https://github.com/yusufaf/wren-mail/issues/21)
