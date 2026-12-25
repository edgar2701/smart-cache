# ADR-014: Nominative use of "Valkey" in artifacts
Status: Accepted
Date: 2026-12-10

## Context / question
DM-10 (PLAN §14) keeps the "Valkey" mark in the name of the artifact `smart-cache-valkey` and asks to confirm the usage policy in T-0.3 (V-15, marked [VERIFICAR]). The question is: what does the LF Projects policy allow for mentioning "Valkey" in the documentation and in the name of a third party's artifact?

## Alternatives evaluated (≥ 2) and criteria
Criteria: compliance with the published LF Projects policy, coherence with DM-10, cost of changing before 0.1.0 and clarity for the user.

A. **Keep `smart-cache-valkey` with a nominative description and a trademark notice.** Coherent with DM-10. According to the policy found, the mark must not be used as part of a product name: this option clashes with that rule, unless LF Projects confirms in writing that an artifact name with a suffix is nominative use.

B. **Rename the artifact to a name without the mark** (e.g. `smart-cache-l2` or `smart-cache-glide`, the alternatives of DM-10). Complies with the rule of not using the mark in the name. Cost: it changes the coordinates before any published version and forces reviewing PLAN §5 and the examples. The name `smart-cache-glide` has the same problem if Glide is a third-party mark; `smart-cache-l2` is generic.

C. **Keep the name and ask LF Projects for written confirmation** before deciding. Avoids changing without grounds, but leaves the project without a decision until there is an answer.

## Method
Date of the queries: 2026-12-10 (local date).

1. Web search "LF Projects trademark policy Valkey nominative use third party products" and "Valkey trademark usage guidelines LF Projects". They returned no usage guide specific to Valkey.
2. Reading of the trademark policy of LF Projects, LLC: https://lfprojects.org/policies/trademark-policy (queried on 2026-12-10). The rules below are our own summary; the original text is at that URL.
3. References found, not validated: notice "Valkey and the Valkey logo are trademarks of LF Projects, LLC" (Valkey site, according to a search result); a "VALKEY" registration of LF Projects, LLC cited by an unverified trademark aggregator (link removed; not used as a source).

## Result
Concrete rules found in the LF Projects policy (summary; the original text is at the URL of the Method):
- Use as an adjective followed by the generic name ("a trademark should be used only as an adjective followed by the generic name/noun"). Not in the plural or in the possessive.
- "A trademark should not be used as part of your product name." Rule that affects `smart-cache-valkey`.
- Compatibility: the form "<product> compatible with <mark>" is allowed if it is exact and creates no confusion. The use must not imply that LF Projects sponsors or endorses the product. The form "<mark> by <company>" is incorrect.
- Fair use of word marks "to make true factual statements"; the policy's term is "fair use", not "nominative".
- Notices: a trademark notice at the most prominent first appearance of each mark; the ® symbol after the first use of registered marks.
- There is no rule about "powered by" phrases.
- Inconsistency in the source: the page states "Last updated: 2026-12-02" and "Updated May 10, 2024"; it publishes no effective date.

Not found: a usage guide specific to Valkey, or a rule about the Valkey logo.

Conclusion of V-15: the product name rule contradicts the name `smart-cache-valkey` of DM-10. The text of the nominative description ("compatible with Valkey") does conform. The contradiction was submitted to the maintainer (PLAN §0.4).

## Decision and consequences (affected sections of PLAN.md)
**Decided by the maintainer (2026-12-10): alternative A.** `smart-cache-valkey` is kept (DM-10 unchanged). The risk that the product name rule of the LF Projects policy is not literally complied with is accepted. No written confirmation is requested from LF Projects at this time. Consequences:
1. The documentation uses "Valkey" only as an adjective and in the form "compatible with Valkey" (PLAN §12).
2. The trademark notice of PLAN §12 is published in the README (exact text).
3. No new product name will use "Valkey". The existing name is kept by this decision.
4. If LF Projects asks for a change, this ADR is reopened and, in that case, §5 (artifact name), §12 and DM-10 (B) are reviewed.

## Update note (2026-12-24)
The name `smart-cache-valkey` is no longer used: the project has a single artifact, `io.github.edgar2701:smart-cache`. This note does not change the decision above, which is kept as it was taken on 2026-12-10. The record of why the artifact was renamed is not in this ADR.
