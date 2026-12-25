# ADR-032: Acceptance of io.valkey:valkey-glide 2.6.0 in the dependency verification
Status: Accepted. Decision of the maintainer, 2026-12-16 (GLIDE is accepted without waiting for an official source of its key). Since 2026-12-21 (decision D of PLAN.md §4, ADR-027) GLIDE is verified only by its SHA-256 checksum; the identity of its key is not cross-checked with an official source and the maintainer accepted that risk again for 0.1.0 on 2026-12-23.
Date: 2026-12-16

## Context / question
The module `smart-cache` (the only one, decision C of PLAN.md §4) needs `io.valkey:valkey-glide` 2.6.0. ADR-027 and R-65 had no entry for Glide, and its verification had been delayed to T-6.4, which left the code that uses it unable to compile.

The question: is Glide 2.6.0 accepted with the same policy as kotlinx and lz4-java (signature verified, identity not cross-checked) or do we keep waiting for an official source of the key?

## Alternatives evaluated (≥ 2) and criteria
1. **Accept with the policy of kotlinx and lz4-java** (chosen). Criterion: the signature of the artifact verifies with a specific key; the identity is recorded as an accepted risk until T-11.1.
2. **Defer the acceptance to T-6.4.** Criterion: do not accept identities without an official source. Cost: the code that uses Glide does not compile until then.
3. **Wait for an official source of the key**. Criterion: full cross-check. Cost: a time frame the project cannot control.

## Method
- Download from Maven Central: `valkey-glide-2.6.0.pom`, `.pom.asc`, `.jar` and `.jar.asc` (all with HTTP 200). There is no published `.sha256`.
- Verification of the signature of the JAR with the key whose primary fingerprint is `35C59615F524874F10D96CD487F51A88C7361DE5` (long ID `87F51A88C7361DE5`). The key was obtained from a public key server.
- Search for the fingerprint in the official repository `valkey-io/valkey-glide` (code, no results) and check of the absence of `SECURITY.md`.
- Transitive dependency `commons-lang3` (signed with `2DB4F1EF0FA761ECC4EA935C86FDC7E2A11262CB`): that key appears in the official KEYS file of Apache Commons, which does cross-check its identity.
- Metadata regenerated with Gradle in a new `GRADLE_USER_HOME` and narrowed with `scripts/expand-gradle-trust.sh`. The diff only adds entries.

## Result (measured data, not opinions)
- Signature of the Glide JAR: valid with the key `87F51A88C7361DE5`. The UID of the key is "Glide for Redis"; gpg marks it as not certified.
- Identity of the Glide key: **not cross-checked** (no official source of Valkey or Amazon publishes the fingerprint).
- Identity of the Apache Commons key: **cross-checked** in the official KEYS file of the project.
- Strict Gradle verification with a new `GRADLE_USER_HOME`: passes. AT-OS13 (`check-gradle-verification.sh`): OK.

## Decision and consequences (affected sections of PLAN.md)
- `io.valkey:valkey-glide` 2.6.0 is accepted with the same policy as kotlinx and lz4-java: **signature verified, identity not cross-checked**, risk accepted until T-11.1 (R-65). Before the first publication, the maintainer must cross-check the key with an official source or confirm the risk again: they confirmed it for 0.1.0 on 2026-12-23.
- The Apache Commons key is accepted as a transitive dependency of Glide (`commons-lang3`, `commons-parent`), with cross-checked identity.
- The verification of Glide no longer waits for T-6.4: this ADR replaces it.
- Consequences in the plan: V-1 and R-65 keep their text; §15 records the status.
- Changing this decision (for example, removing Glide or requiring its official source) requires a new ADR (§0.6).

## Entries added to the metadata (review of 2026-12-16)

Besides `io.valkey:valkey-glide:2.6.0` (key `87F51A88C7361DE5`), the regeneration adds entries for artifacts whose
signers were already in the keyring: `org.junit:junit-bom:5.13.4` (key `FF6E2C…`) and `org.apache:apache:35` (key `84789D24…`,
already present in the keyring of HEAD). None of these keys is new.

## Cross-check of the signers of the runtime dependencies (2026-12-23, task 9)

The decision above does not change (see the end). Measured: `.asc` signature from Maven Central of each dependency of `runtimeClasspath`, verified with `gpg --verify` in a temporary `GNUPGHOME`; the primary fingerprint of the table is compared with the one the source publishes.

| Dependency | Primary fingerprint | Source of the fingerprint | Result |
|---|---|---|---|
| `kotlin-stdlib` 2.3.21 | `2FBA29D08D2E25EE84C132C30729A0AFF8999A87` | [Kotlin security](https://kotlinlang.org/docs/security.html) | Cross-checked |
| `kotlinx-coroutines-core-jvm` 1.11.0 and `kotlinx-serialization` 1.11.0 (`core`, `protobuf`, `bom`) | `BC900CD2FC9A9D906ECBA48BE3822B59020A349D` | [Kotlin security](https://kotlinlang.org/docs/security.html) | Cross-checked |
| `org.jetbrains:annotations` 23.0.0 | `B46DC71E03FEEB7F89D1F2491F7A8F87B9D8F501` | [`KEYS` of java-annotations](https://github.com/JetBrains/java-annotations/blob/master/KEYS) | Cross-checked |
| `commons-lang3` 3.20.0 | `2DB4F1EF0FA761ECC4EA935C86FDC7E2A11262CB` | [`KEYS` of Apache Commons](https://downloads.apache.org/commons/KEYS) | Cross-checked |
| `error_prone_annotations` 2.50.0 | `EE0CA873074092F806F59B65D364ABAA39A47320` | [`KEYS.txt` of Error Prone](https://github.com/google/error-prone/blob/master/KEYS.txt) | Cross-checked |
| `caffeine` 3.3.1 | `635EE627345F3C1DD422B2E207D3516820BCF6B1` | Keys of the [author's GitHub account](https://github.com/ben-manes.gpg) | Matches; the source is the author's personal account, not a document of the project |
| `jspecify` 1.0.1 | `41CD49B4EF5876F9E9F691DABAC30622339994C4` | Keys of the [GitHub account](https://github.com/cpovirk.gpg) of the signer | Matches; the source is a personal account, not a document of the project |
| `valkey-glide` 2.6.0 | `35C59615F524874F10D96CD487F51A88C7361DE5` | No official publication of Valkey or Amazon | **Not cross-checked** |

About GLIDE, the only thing measured besides the valid signature:
- [keys.openpgp.org](https://keys.openpgp.org) returns this key when searching by the address of its identity, `glide-for-redis` at the Amazon domain. That server only associates an address with a key after whoever receives its mail confirms it. It is a clue, not a fingerprint published by the project.
- The JAR and the POM of 2.6.0, and the JAR of 2.7.0, are signed with the same key.
- The search for the fingerprint on GitHub and on the web gave no official publication. The key is not on the Ubuntu key server.

**Decision of the maintainer (2026-12-23):** the identity not cross-checked of the key of GLIDE 2.6.0 is accepted again, for 0.1.0. Besides, the GLIDE maintainers will be asked to publish the fingerprint in an official source: the request, a public *issue*, is drafted and **not yet published**. The publication of 0.1.0 does not wait for the answer.
