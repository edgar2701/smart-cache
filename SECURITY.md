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

Release artifacts are signed with the project GPG key, whose fingerprint is `<huella-PGP>`. This placeholder is replaced when the signing key is published (task T-11.1).

Each release also has a build provenance attestation. Verify it with:

```
gh attestation verify <artifact> --repo <owner>/smart-cache
```

Check the GPG signature of the artifact against the fingerprint above.

## 6. Scope

Security reports are assessed against the threat model in [PLAN.md](PLAN.md), section 7.4. The library does not protect against everything. For example, an authorized service that writes to L2 is outside the library's protection, so poisoning values that such a service writes is not a vulnerability of the library. The operator's controls listed in that section apply to those cases.

## 7. Review of the code

The maintainer's code has no external review. There is one maintainer and no required approvals on the protected branch (decision DM-1, risk R-8). Treat this as a known limitation, and report anything you find.
