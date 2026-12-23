# Security Policy

## 1. Supported versions

Only the latest minor release published to Maven Central receives security fixes. Before version 1.0, only the latest published version receives them.

## 2. Reporting a vulnerability

Use **Private vulnerability reporting** on the GitHub repository (the *Security* tab, then *Report a vulnerability*). Do not use any other channel, and do not open a public issue or pull request for a security problem.

## 3. Response times

- We acknowledge receipt within **7 calendar days**.
- We complete the initial assessment within **14 calendar days** of receipt.

## 4. Coordinated disclosure

- We publish a GitHub Security Advisory (GHSA). GitHub issues the CVE for it at our request.
- The embargo lasts until a corrected version is released, or for **90 days**, whichever happens first.
- We agree the disclosure date with the reporter when it is possible to do so.

## 5. Verifying releases

Releases are built and signed on the maintainer's own machine. There is **no build provenance attestation**: what you can verify is the GPG signature.

Every file of a release on Maven Central has a detached signature next to it (`.asc`), made with the release signing key of the project. Its fingerprint is:

```
<PGP-FINGERPRINT-PENDING>
```

**The line above is a placeholder:** the maintainer replaces it before the first release. Do not trust an artifact of this project while this file does not show a fingerprint.

To verify a file, download it and its `.asc` from the [page of the artifact on Maven Central](https://central.sonatype.com/artifact/io.github.edgar2701.smartcache/smart-cache), and then:

```
gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys <fingerprint>
gpg --verify smart-cache-<version>.jar.asc smart-cache-<version>.jar
```

`gpg` must report a good signature, and the *primary key fingerprint* it prints must be the one above. A warning that the key is not certified only means that you have not signed it yourself.

## 6. Scope

Security reports are assessed against the accepted risks in [PLAN.md](PLAN.md), section 3.4. The library does not protect against everything. For example, whoever can write to the keys or the channel of a `prefix` can forge values or invalidation messages, so that is not a vulnerability of the library. The operator's controls listed in that section (TLS and per-service ACLs) apply to those cases.

## 7. Review of the code

The maintainer's code has no external review. There is one maintainer and no required approvals on the protected branch (PLAN.md, section 3.4). Treat this as a known limitation, and report anything you find.
