# ADR-000: Project name and known collisions
Status: Accepted
Date: 2026-12-10

## Context / question
The project is called `smart-cache`. There are other projects with the same or a very similar name, and R-14 (PLAN §10) asks to decide how to avoid confusion and a technical collision of coordinates. The question is: is the name kept, and with which publication coordinates?

## Alternatives evaluated (≥ 2) and criteria
Criteria: technical collision (Maven Central coordinates and GitHub scope), confusion for the user, cost of changing before the first version and compliance with DM-10 and R-14.

A. **Keep `smart-cache` with coordinates `io.github.<github-user>`.** No collision of coordinates. Risk of confusion by name, mitigated by the notice in the README (T-10.1). Zero cost of change: there is no published version yet.

B. **Change the name before 0.1.0** (for example, a prefix or a new name). Reduces confusion with the existing projects. Cost: redoing identifiers, documentation and the decision already taken in DM-10 and R-14.

C. **Publish as `org.smart4j:smart-cache`.** Discarded: it is someone else's artifact from 2014 and does not belong to the project.

## Method
Read-only queries made on 2026-12-10 (local date). The starting data are those of PLAN §3, V-16, measured on 2026-11-23; this ADR repeats them to record the date of the check:

```
curl -s "https://search.maven.org/solrsearch/select?q=a:smart-cache&rows=5&wt=json"
gh search repos "smart-cache in:name" --limit 10 --json fullName,description
```

Environment: macOS, the system's `curl` and the `gh` CLI authenticated in read mode. The GitHub search returns the first 10 results by name; it is not a complete census. The package index of other ecosystems was not queried.

## Result
- Maven Central: `org.smart4j:smart-cache` exists (group `org.smart4j`, latest version 2.2, first published in 2014). No `io.github.*` coordinate appears with that artifact.
- GitHub: `redis-field-engineering/redis-smart-cache` (transparent SQL cache for Redis) and `fikisipi/SmartCache` (library for Retrofit responses) appear, along with other generic repositories with the same name.
- Coordinates `io.github.<github-user>`: there is no technical collision with the artifacts above.

## Decision and consequences (affected sections of PLAN.md)
1. The name `smart-cache` is kept, according to DM-10 and R-14 (the maintainer's decision).
2. Publication uses coordinates `io.github.<github-user>` (PLAN §3, V-14). Nothing is published under `org.smart4j`.
3. The README clarifies that it is not affiliated with the projects with a similar name (R-14, T-10.1).
4. If a project appears that uses the same coordinates, a new ADR is opened.
5. Affected sections of PLAN: §3 (V-16), §10 (R-14), §14 (DM-10).
