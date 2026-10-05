# 0005. No backend in v1: bring your own cloud

- Status: Accepted
- Date: 2026-10-05
- Related: PRD §8 Scope and §14 Roadmap, ARD §13 Send-To & destinations

## Context
Running servers means accounts, data custody, privacy obligations, uptime and money. Our positioning is
private and offline-first, the project is open source, and v1 scope is already large. Some features
inherently need a server: signature requests to third parties, expiring share links, high-fidelity
Office→PDF conversion, cross-device sync and push.

## Decision
- v1 ships with **no OpenScanner backend and no OpenScanner accounts.**
- Storage and sync go to **the user's own cloud and servers** through a destination plugin SPI: Google
  Drive, OneDrive, Dropbox, Box, WebDAV/Nextcloud, SFTP, SMB, S3-compatible, and SAF for anything that
  provides documents.
- The only network calls are to services the user configured or explicitly triggered: uploads, OAuth,
  timestamp servers (TSA), OCSP/CRL, model downloads, opt-in cloud LLMs. Each one is recorded in the
  egress log.
- Server-dependent features stay **P2**. If they are built later, they must be optional, stateless where
  possible, self-hostable, and covered by a new ADR.

## Consequences
- + Zero server cost; nothing to breach; simple privacy story; no account friction.
- + Self-hosters are first-class (WebDAV, SFTP, SMB, S3, Paperless-style endpoints).
- − No cross-device sync in v1 (library backup/restore to a destination is the workaround).
- − No "request signature" or "share link" features in v1.
- − OAuth client registration and verification (Google, Microsoft, Dropbox) is still needed for the
  public app. Restricted-scope verification is avoided by using the `drive.file` scope.

## Alternatives considered
- **Light serverless backend** (conversions, LLM proxy, links): useful, but adds cost and custody; deferred.
- **Full backend with accounts and E2EE sync:** large scope; revisit after v1.x.
