# Publishing: manual steps

Only Edgar publishes to Maven Central or to another repository, makes the repository public and creates tags. Edgar runs these steps, in this order. The command blocks can be pasted into `zsh` or `bash`, from the root of the repository. Words in capitals such as `FINGERPRINT_WITHOUT_SPACES` are replaced before pasting. Where a block ends in `STOP`, something failed: do not continue. What is published to Maven Central **cannot be deleted or changed** ([immutability](https://central.sonatype.org/publish/requirements/immutability/)): a fault is fixed with another version.

The guide has two parts. **Once** covers the account, the GPG key and the repository: it is done before the first publication. **For each version** is repeated for every version, from the date in the changelog to the tag.

## Once

### 1. Account on Central Portal

- Sign in to [central.sonatype.com](https://central.sonatype.com) with the GitHub account `edgar2701`.
- In *Namespaces*, check that `io.github.edgar2701` appears as verified. Central usually grants it just by signing in with GitHub ([namespaces](https://central.sonatype.org/register/namespace/)); if not, it is added and verified there. That is the group it is published with (`io.github.edgar2701:smart-cache`); the package of the code, `io.github.edgar2701.smartcache`, plays no part.
- In *Settings → Emails* of the GitHub account, *Keep my email addresses private*, so that the squash commits use the *noreply* address.

No Central *token* is needed: the upload is through the web. If the API is ever used, the *token* goes in `~/.gradle/gradle.properties` or in a secrets manager, never in the repository.

### 2. GPG key

Central does not accept signing with subkeys ([GPG requirements](https://central.sonatype.org/publish/requirements/gpg/)): the primary key signs.

- Create a key without a signing subkey, with a passphrase:

  ```
  gpg --quick-gen-key "Edgar <12528422+edgar2701@users.noreply.github.com>" rsa4096 sign,cert 2y
  gpg --fingerprint 12528422+edgar2701@users.noreply.github.com
  ```

- Store a copy of the private key and of the revocation certificate outside the machine (`gpg` leaves it in `openpgp-revocs.d`, inside its directory).
- Publish the key and check that it can be downloaded. `FPR` is the fingerprint without spaces:

  ```
  FPR=FINGERPRINT_WITHOUT_SPACES
  gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "$FPR"
  gpg --keyserver hkps://keyserver.ubuntu.com --recv-keys "$FPR"
  ```

Where the credentials go: the private key, only in the `gpg` keyring; the passphrase, in `gpg-agent` (it is asked for when used). `~/.gradle/gradle.properties` may contain `signing.gnupg.keyName=<fingerprint>!`, which is not secret. None of this goes in the repository.

### 3. Fingerprint in `SECURITY.md`

Before the first publication, the fingerprint goes into `SECURITY.md` on `develop`, through a branch and a PR to `develop`: replace `<PGP-FINGERPRINT-PENDING>` with it, and remove the paragraph that warns that it is a placeholder. It goes **before** the release PR to `main`, so that the tag contains the fingerprint and the fingerprint is public before the artifacts. It changes no artifact: `SECURITY.md` does not go into the JARs. The block of step 7 stops if the placeholder is still there.

### 4. Before making the repository public

**All** the branches, PRs, comments, history and Actions logs become visible.

- The email addresses in the history are *noreply* only: `git log --all --format='%ae %ce' | tr ' ' '\n' | sort -u`.
- Check that there are no secrets, local paths or personal data in branches, PRs and logs. `CLAUDE.md`, `PLAN.md` and the ADRs are left in view.
- The account has 2FA.

### 5. Make public and protect

No pauses between making it public and protecting the branches.

- *Settings → General → Change visibility → Public*.
- *Settings → Advanced Security* (or *Code security*): enable **Private vulnerability reporting** (`SECURITY.md` depends on it), *Secret scanning* and *Push protection*, *Dependabot alerts*. Do not enable the *default setup* of *code scanning*: CodeQL is already in `ci.yml`.
- *Settings → Actions → General*: *Workflow permissions* read-only; *Fork pull request workflows*: require approval for all external collaborators.
- *Settings → General → Pull Requests*: leave only *squash merging*.
- *Settings → Rules → Rulesets*, ruleset of `main`: require a PR (0 approvals), required checks `ci` and `DCO`, block *force push* and deletion, no *bypass*. The `DCO` check can be chosen once it has run one time.
- Ruleset of `v*` tags: restrict update and deletion, no *bypass*.
- Install the DCO2 app on the repository. Check how it treats *noreply* addresses (see `CONTRIBUTING.md`).
- Test PR to `main` (ADR-031, test 1): `ci` and `DCO` block until they pass and there is no *bypass*. It is closed without merging if it brings nothing useful.

`codeql` and `dependency-review` are skipped on private repositories. On the public repository they run, and `ci` depends on them. If they fail, they are fixed on `develop`. With dependency verification, Dependabot PRs for Gradle fail until the checksums are regenerated.

#### Checks (ADR-031)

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

- Note the result in ADR-031. Its mentions of ADR-006 and ADR-008 belong to the previous plan: those ADRs no longer exist.
- Update "Status of the DCO check" in `CONTRIBUTING.md`.

## For each version

Set the two variables first, in each new terminal, because every command below uses them. Replace `X.Y.Z` with the version to publish, and `vA.B.C` with the tag of the last published version. They are not kept between terminals.

```
VERSION=X.Y.Z
PREVIOUS=vA.B.C
```

### 6. Release to `main`

**Version and date on `develop`.** Through a PR to `develop`, as any other change:

- The date goes in the heading of the version in `CHANGELOG.md` (`## [X.Y.Z] - YYYY-MM-DD`).
- The version goes in `smartcache.version` in `gradle.properties` and in the README. `ReadmeTest` checks that the README matches.

**Release branch.** `main` receives `develop` through a release branch, not through a direct PR from `develop`. The branch starts at `main`, takes the exact content of `develop` in one commit signed off with `-s`, and its PR is merged with *squash*. No merge commit is used. The block stops if `main` has content that does not come from `develop`:

```
git fetch origin --tags &&
  test -z "$(git status --porcelain)" &&
  LEFT=$(git cherry origin/develop origin/main "$PREVIOUS") &&
  ! echo "$LEFT" | grep '^+' &&
  git switch -c "release/$VERSION" origin/main &&
  git read-tree -u --reset origin/develop &&
  git commit -s -m "chore(release): $VERSION" &&
  git diff --quiet HEAD origin/develop &&
  echo "BRANCH READY" || echo "STOP"
```

Once a PR to `main` is merged with *squash*, `main` and `develop` stop sharing the history of that version: a direct PR from `develop` to `main` would conflict in everything that is touched again. So the PR comes from a branch that starts at `main` and carries the exact content of `develop`. `read-tree` discards uncommitted changes, so the tree must be clean (first check).

`git cherry` lists the commits that `main` has since `PREVIOUS` and whose change is not in `develop`. A `-` means that `develop` already has the same change: that is accepted (as the README change of PR #72 since 0.1.0). A `+` stops the block: bring that change to `develop` first, and run the block again. The last `diff` checks that the branch has exactly the content of `develop`.

- Push `release/$VERSION`, open the PR to `main`, wait for `ci` and `DCO`, and merge with *squash*, leaving `Signed-off-by` in the message.

### 7. Build and sign the *bundle*

On `main`, with Docker running and JDK 21. The block stops if there are uncommitted changes, if `SECURITY.md` still has the fingerprint placeholder or if something fails:

```
git switch main && git pull --ff-only &&
  test -z "$(git status --porcelain)" &&
  ! grep -q PGP-FINGERPRINT-PENDING SECURITY.md &&
  git rev-parse HEAD &&
  ./gradlew --no-build-cache clean build checkKotlinAbi valkeyTest functionalTest "-Psigning.gnupg.keyName=" &&
  ./gradlew --no-build-cache :smart-cache:publishAllPublicationsToReleaseStagingRepository "-Psigning.gnupg.keyName=" &&
  release/consumer-check/run.sh "$VERSION" build/release/repository &&
  echo "READY TO SIGN" || echo "STOP"
```

- Note the *hash* that `git rev-parse` prints: it is the commit of the tag.

`--no-build-cache` forces what is published to be generated on this machine, without reusing outputs from the Gradle cache.

`-Psigning.gnupg.keyName=` (empty) leaves these steps unsigned even if the key is in `~/.gradle/gradle.properties`; otherwise they would try to sign before `gpg-agent` is unlocked.

Then sign. From Gradle, `gpg` cannot ask for the passphrase in the terminal, so it is unlocked first (or `pinentry-mac` is installed). If it fails with `Inappropriate ioctl for device`, the agent did not have the passphrase. The `!` in `KEY` forces signing with that exact key, the primary one.

```
FPR=FINGERPRINT_WITHOUT_SPACES
KEY="$FPR"'!'
export GPG_TTY=$(tty)
echo test | gpg --local-user "$KEY" --clearsign > /dev/null &&
  ./gradlew --no-build-cache releaseBundle "-Psigning.gnupg.keyName=$KEY" &&
  release/verify-signatures.sh "build/release/smart-cache-$VERSION-bundle.zip" &&
  unzip -l "build/release/smart-cache-$VERSION-bundle.zip" &&
  cp "build/release/smart-cache-$VERSION-bundle.zip" "$HOME/" &&
  echo "BUNDLE READY" || echo "STOP"
```

`release/verify-signatures.sh` checks that the five files of the *bundle* are signed with the primary key whose fingerprint `SECURITY.md` publishes. **Do not upload a ZIP that has not passed this check.**

The ZIP has 20 files in `io/github/edgar2701/smart-cache/<version>/`: `.pom`, `.module`, `.jar`, `-sources.jar` and `-javadoc.jar`, each with `.asc`, `.md5` and `.sha1`. Without `maven-metadata.xml`. The block leaves a copy in the home folder.

### 8. Upload and publish

- In [Deployments](https://central.sonatype.com/publishing/deployments), *Publish Component* and upload the ZIP ([upload through the web](https://central.sonatype.org/publish/publish-portal-upload/)).
- Wait for the status *Validated* and review coordinates, files and POM. If something is wrong, *Drop*: nothing is published yet.
- *Publish*. **It is irreversible.** It takes a while to appear on Maven Central.

### 9. Verify

When the version is on Maven Central. Download what was published into a temporary directory, check the signer and use the library from the external project:

```
D=$(mktemp -d)
B="https://repo1.maven.org/maven2/io/github/edgar2701/smart-cache/$VERSION"
( cd "$D" && for s in .pom .module .jar -sources.jar -javadoc.jar; do
    curl -fsSO "$B/smart-cache-$VERSION$s" && curl -fsSO "$B/smart-cache-$VERSION$s.asc" || exit 1
  done ) &&
  release/verify-signatures.sh "$D" &&
  release/consumer-check/run.sh "$VERSION" central &&
  echo "PUBLISHED AND VERIFIED" || echo "STOP"
```

### 10. Tag

`COMMIT` is the *hash* noted in step 7.

```
FPR=FINGERPRINT_WITHOUT_SPACES
KEY="$FPR"'!'
COMMIT=HASH_FROM_STEP_7
export GPG_TTY=$(tty)
git tag -s "v$VERSION" -u "$KEY" -m "smart-cache $VERSION" "$COMMIT" &&
  git verify-tag "v$VERSION" &&
  git push origin "v$VERSION"
```

- Create the GitHub *release* from the tag, with the `CHANGELOG.md` entry (optional).

If something fails before step 8, it is fixed on `develop`, it reaches `main` again through the release branch of step 6, and the steps are repeated from step 6 or 7. The tag is not created until the version is published and verified.

If the failed attempt left its release commit on `main`, that commit is the one `git cherry` shows with `+`, so the block of step 6 stops. Before repeating step 6 for that reason, check that this commit is the only `+` line, delete or rename the old local branch `release/$VERSION` (it already exists), delete the one on GitHub if it is still there (`git ls-remote --heads origin "release/$VERSION"` shows it; `git push origin --delete "release/$VERSION"` deletes it, once you have checked that it is the one of the failed attempt), and set `PREVIOUS` to the hash of that commit on `main`, instead of the tag.
