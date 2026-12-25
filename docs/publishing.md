# Publishing 0.1.0: manual steps

Edgar runs this list, in this order. The command blocks can be pasted into `zsh` or `bash`, from the root of the repository. Words in capitals such as `FINGERPRINT_WITHOUT_SPACES` are replaced before pasting. Where a block ends in `STOP`, something failed: do not continue. What is published to Maven Central **cannot be deleted or changed** ([immutability](https://central.sonatype.org/publish/requirements/immutability/)): a fault is fixed with another version.

Starting state (2026-12-24): the repository is public, `main` is the default branch and is protected (ADR-031), and it already has the merge of `develop` for 0.1.0 (PR #58, with a merge commit, before the protection). Steps 0 to 5 have been carried out, as far as the repository shows; step 6 is pending. The boxes that the repository cannot show (steps 1, 2 and 4, the test PR of step 5 and the email setting of step 6) are for Edgar to tick. `main` does not yet have the commits that `develop` has and `main` lacks (`git log origin/main..origin/develop`: `57f96cf` from PR #59, `192ef63` and `8c198a3` from tasks 9.2 and 9.3, and `279edd2` from PR #64); they reach `main` through the release of step 6, which carries the exact content of `develop`, and that release must be merged before step 7.

## 0. Before starting

- [x] Task 9.1 (PLAN.md §7) is merged into `develop`. **Nothing is published without it.**
- [ ] Publish in the GLIDE repository the request that they publish the fingerprint of their key, already drafted ([ADR-032](adr/032-acceptance-valkey-glide-2-6-0.md)). It does not block the publication.

## 1. Account on Central Portal

- [ ] Sign in to [central.sonatype.com](https://central.sonatype.com) with the GitHub account `edgar2701`.
- [ ] In *Namespaces*, check that `io.github.edgar2701` appears as verified. Central usually grants it just by signing in with GitHub ([namespaces](https://central.sonatype.org/register/namespace/)); if not, it is added and verified there. That is the group it is published with (`io.github.edgar2701:smart-cache`); the package of the code, `io.github.edgar2701.smartcache`, plays no part.

No Central *token* is needed: the upload is through the web. If the API is ever used, the *token* goes in `~/.gradle/gradle.properties` or in a secrets manager, never in the repository.

## 2. GPG key

Central does not accept signing with subkeys ([GPG requirements](https://central.sonatype.org/publish/requirements/gpg/)): the primary key signs.

- [ ] Create a key without a signing subkey, with a passphrase:

  ```
  gpg --quick-gen-key "Edgar <12528422+edgar2701@users.noreply.github.com>" rsa4096 sign,cert 2y
  gpg --fingerprint 12528422+edgar2701@users.noreply.github.com
  ```

- [ ] Store a copy of the private key and of the revocation certificate outside the machine (`gpg` leaves it in `openpgp-revocs.d`, inside its directory).
- [ ] Publish the key and check that it can be downloaded. `FPR` is the fingerprint without spaces:

  ```
  FPR=FINGERPRINT_WITHOUT_SPACES
  gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "$FPR"
  gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys "$FPR"
  ```

Where the credentials go: the private key, only in the `gpg` keyring; the passphrase, in `gpg-agent` (it is asked for when used). `~/.gradle/gradle.properties` may contain `signing.gnupg.keyName=<fingerprint>!`, which is not secret. None of this goes in the repository.

## 3. Fingerprint and date, on `develop`

They go **before** the PR to `main`: that way the tag `v0.1.0` contains the fingerprint, the fingerprint is public before the artifacts and `main` receives a single PR. It changes no artifact: `SECURITY.md` does not go into the JARs.

- [x] Merge the branch of task 9 into `develop`.
- [x] On a new branch: replace `<PGP-FINGERPRINT-PENDING>` in `SECURITY.md` with the fingerprint, remove the paragraph that warns that it is a placeholder and put the date in `## [0.1.0]` of `CHANGELOG.md` (`## [0.1.0] - YYYY-MM-DD`). PR to `develop`.

## 4. Before making the repository public

**All** the branches, PRs, comments, history and Actions logs become visible.

- [ ] The email addresses in the history are *noreply* only: `git log --all --format='%ae %ce' | tr ' ' '\n' | sort -u`.
- [ ] Check that there are no secrets, local paths or personal data in branches, PRs and logs. `CLAUDE.md`, `PLAN.md` and the ADRs are left in view.
- [ ] The account has 2FA.

## 5. Make public and protect

No pauses between making it public and protecting the branches.

- [x] *Settings → General → Change visibility → Public*.
- [x] *Settings → Advanced Security* (or *Code security*): enable **Private vulnerability reporting** (`SECURITY.md` depends on it), *Secret scanning* and *Push protection*, *Dependabot alerts*. Do not enable the *default setup* of *code scanning*: CodeQL is already in `ci.yml`.
- [x] *Settings → Actions → General*: *Workflow permissions* read-only; *Fork pull request workflows*: require approval for all external collaborators.
- [x] *Settings → General → Pull Requests*: leave *squash merging* and *merge commits*, and remove *rebase merging*. *Merge commits* were removed after step 6.
- [x] *Settings → Rules → Rulesets*, ruleset of `main`: require a PR (0 approvals), required checks `ci` and `DCO`, block *force push* and deletion, no *bypass*. `DCO` can be chosen once it has run one time (next step).
- [x] Ruleset of `v*` tags: restrict update and deletion, no *bypass*.
- [x] Install the DCO2 app on the repository. Check how it treats *noreply* addresses (see `CONTRIBUTING.md`).
- [ ] Test PR to `main` (ADR-031, test 1): `ci` and `DCO` block until they pass and there is no *bypass*. It is closed without merging if it brings nothing useful.

`codeql` and `dependency-review` are skipped on private repositories. On the public repository they run, and `ci` depends on them: `codeql` passed on `develop` on 2026-12-24. If they fail, they are fixed on `develop`. With dependency verification, Dependabot PRs for Gradle fail until the checksums are regenerated.

### Checks (ADR-031)

These checks replace `scripts/verify-repo-protection.sh`, which does not exist (ADR-031):

```
R=repos/edgar2701/smart-cache
gh api $R --jq '{visibility, security_and_analysis, allow_squash_merge, allow_merge_commit, allow_rebase_merge}'
gh api $R/rulesets --jq '.[] | {id, name, target, enforcement}'
gh api $R/private-vulnerability-reporting
gh api -i $R/vulnerability-alerts
gh api $R/actions/permissions/workflow
gh api $R/actions/permissions/fork-pr-contributor-approval
```

Expected: `private-vulnerability-reporting` gives `enabled` as `true`; `vulnerability-alerts` answers 204; `workflow` gives `default_workflow_permissions` as `read`. Then, once for each ruleset `id`, to see rules, references and that `bypass_actors` is empty:

```
RULESET_ID=RULESET_NUMBER
gh api repos/edgar2701/smart-cache/rulesets/$RULESET_ID
```

- [x] Note the result in ADR-031. Its mentions of ADR-006 and ADR-008 belong to the previous plan: those ADRs no longer exist.
- [x] Update "Status of the DCO check" in `CONTRIBUTING.md`.

## 6. Release to `main`

`main` receives `develop` through a release branch, not through a direct PR from `develop`. The branch starts at `main`, takes the exact content of `develop` in one commit signed off with `-s`, and its PR is merged with *squash*. No merge commit is used. The block stops if `main` has content that does not come from `develop`.

PR #58 is history: `develop` was merged into `main` with a *merge commit*, before the protection of `main`. That procedure is not repeated.

- [ ] In *Settings → Emails* of the account, *Keep my email addresses private*, so that the squash commit uses the *noreply* address.
- [x] *Settings → General → Pull Requests*: remove *merge commits*.
- [ ] Create the release branch, with `main` as base and the exact content of `develop`:

  ```
  git fetch origin --tags &&
    test -z "$(git status --porcelain)" &&
    git log --format=%T origin/develop | grep -qx "$(git rev-parse "origin/main^{tree}")" &&
    git switch -c release/0.1.0 origin/main &&
    git read-tree -u --reset origin/develop &&
    git commit -s -m "chore(release): 0.1.0" &&
    git diff --quiet HEAD origin/develop &&
    echo "BRANCH READY" || echo "STOP"
  ```

  The `grep` checks that the tree of `main` is the tree of a commit of `develop`. There is no tag to compare with yet, so this is the check for 0.1.0; from 0.2.0 on, the check of "The next version" applies. The last `diff` checks that the branch has exactly the content of `develop`.

- [ ] Push `release/0.1.0`, open the PR to `main`, wait for `ci` and `DCO`, and merge with *squash*, leaving `Signed-off-by` in the message.

## 7. Build and sign the *bundle*

On `main`, with Docker running and JDK 21. The block stops if there are uncommitted changes, if `SECURITY.md` still has the fingerprint placeholder or if something fails:

```
git switch main && git pull --ff-only &&
  test -z "$(git status --porcelain)" &&
  ! grep -q PGP-FINGERPRINT-PENDING SECURITY.md &&
  git rev-parse HEAD &&
  ./gradlew --no-build-cache clean build checkKotlinAbi valkeyTest functionalTest "-Psigning.gnupg.keyName=" &&
  ./gradlew --no-build-cache :smart-cache:publishAllPublicationsToReleaseStagingRepository "-Psigning.gnupg.keyName=" &&
  release/consumer-check/run.sh 0.1.0 build/release/repository &&
  echo "READY TO SIGN" || echo "STOP"
```

- [ ] Note the *hash* that `git rev-parse` prints: it is the commit of the tag.

`--no-build-cache` forces what is published to be generated on this machine, without reusing outputs from the Gradle cache.

`-Psigning.gnupg.keyName=` (empty) leaves these steps unsigned even if the key is in `~/.gradle/gradle.properties`; otherwise they would try to sign before `gpg-agent` is unlocked.

Then sign. From Gradle, `gpg` cannot ask for the passphrase in the terminal, so it is unlocked first (or `pinentry-mac` is installed). If it fails with `Inappropriate ioctl for device`, the agent did not have the passphrase. The `!` in `KEY` forces signing with that exact key, the primary one.

```
FPR=FINGERPRINT_WITHOUT_SPACES
KEY="$FPR"'!'
export GPG_TTY=$(tty)
echo test | gpg --local-user "$KEY" --clearsign > /dev/null &&
  ./gradlew --no-build-cache releaseBundle "-Psigning.gnupg.keyName=$KEY" &&
  release/verify-signatures.sh build/release/smart-cache-0.1.0-bundle.zip &&
  unzip -l build/release/smart-cache-0.1.0-bundle.zip &&
  cp build/release/smart-cache-0.1.0-bundle.zip "$HOME/" &&
  echo "BUNDLE READY" || echo "STOP"
```

`release/verify-signatures.sh` checks that the five files of the *bundle* are signed with the primary key whose fingerprint `SECURITY.md` publishes. **Do not upload a ZIP that has not passed this check.**

The ZIP has 20 files in `io/github/edgar2701/smart-cache/0.1.0/`: `.pom`, `.module`, `.jar`, `-sources.jar` and `-javadoc.jar`, each with `.asc`, `.md5` and `.sha1`. Without `maven-metadata.xml`. The block leaves a copy in the home folder.

## 8. Upload and publish

- [ ] In [Deployments](https://central.sonatype.com/publishing/deployments), *Publish Component* and upload the ZIP ([upload through the web](https://central.sonatype.org/publish/publish-portal-upload/)).
- [ ] Wait for the status *Validated* and review coordinates, files and POM. If something is wrong, *Drop*: nothing is published yet.
- [ ] *Publish*. **It is irreversible.** It takes a while to appear on Maven Central.

## 9. Verify

When the version is on Maven Central. Download what was published into a temporary directory, check the signer and use the library from the external project:

```
D=$(mktemp -d)
B=https://repo1.maven.org/maven2/io/github/edgar2701/smart-cache/0.1.0
( cd "$D" && for s in .pom .module .jar -sources.jar -javadoc.jar; do
    curl -fsSO "$B/smart-cache-0.1.0$s" && curl -fsSO "$B/smart-cache-0.1.0$s.asc" || exit 1
  done ) &&
  release/verify-signatures.sh "$D" &&
  release/consumer-check/run.sh 0.1.0 central &&
  echo "PUBLISHED AND VERIFIED" || echo "STOP"
```

## 10. Tag

`COMMIT` is the *hash* noted in step 7.

```
FPR=FINGERPRINT_WITHOUT_SPACES
KEY="$FPR"'!'
COMMIT=HASH_FROM_STEP_7
export GPG_TTY=$(tty)
git tag -s v0.1.0 -u "$KEY" -m "smart-cache 0.1.0" "$COMMIT" &&
  git verify-tag v0.1.0 &&
  git push origin v0.1.0
```

- [ ] Create the GitHub *release* from the tag, with the `CHANGELOG.md` entry (optional).

If something fails before step 8, it is fixed on `develop`, it reaches `main` again through the release branch of step 6, and the steps are repeated from step 6 or 7. The tag is not created until the version is published and verified.

## The next version: release branch from `main`

Once a PR to `main` is merged with *squash*, `main` and `develop` stop sharing the history of that version: the next direct PR from `develop` to `main` gives conflicts in everything that is touched again. The PR is opened from a branch that starts at `main` and carries the exact content of `develop`.

This holds while every change that reaches `main` is a *squash* commit, as the release commit of step 6 is. If `main` has something else (for example, a Dependabot PR merged there), the block stops: that change is first brought to `develop` and compared by hand. With a clean tree, because `read-tree` discards uncommitted changes:

```
git fetch origin --tags &&
  test -z "$(git status --porcelain)" &&
  git diff --quiet v0.1.0 origin/main &&
  git switch -c release/0.2.0 origin/main &&
  git read-tree -u --reset origin/develop &&
  git commit -s -m "chore(release): 0.2.0" &&
  git diff --quiet HEAD origin/develop &&
  echo "BRANCH READY" || echo "STOP"
```

Then, PR from `release/0.2.0` to `main`, as in step 6.
