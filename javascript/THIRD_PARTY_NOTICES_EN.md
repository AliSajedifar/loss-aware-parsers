# Third-party notices and licensing

## Project license and scope

The owner has selected [Apache License 2.0](LICENSE) (`Apache-2.0`) for project-owned parser material. Existing third-party components, copied fixtures and their notices retain their own terms. This selection does not relicense independently owned third-party material. No affiliation with the Apache Software Foundation is claimed.

## Donor-derived support classes

The following Java support classes were copied or adapted from owner-controlled donor revision `4237f8b8a9e66555856f71f6597d8d8da07df40a`:

- `common/Hashing.java`
- `output/CanonicalJsonWriter.java`
- `identity/SemanticKey.java`
- `identity/IdentityService.java`
- `identity/StableId.java`
- `identity/IdentityKind.java`
- `identity/IdentityConflictException.java`
- `source/SourceDocument.java`
- `source/SourceCoordinateMap.java`
- `source/SourcePosition.java`
- `source/SourceSpan.java`
- `source/SourceDecodingException.java`

Paths above are relative to `src/main/java/org/jsparser/`. The retained owner authorization explicitly identifies the donor as the owner's own controlled Java code and authorizes reuse for this project. On that recorded authority, the owner's current Apache-2.0 selection covers these donor-derived contributions. This is not a claim of independently verified ownership of every contribution. Existing third-party rights and notices remain applicable.

`Hashing` and `CanonicalJsonWriter` were initially copied with package relocation; the other listed classes were adapted for the JavaScript parser. Current implementations may include later parser changes. The attribution preserves the donor revision rather than implying an unchanged copy of its entire module. No conflicting license, copyright or NOTICE text was identified in these twelve frozen donor source files; no separate donor license/NOTICE file was present at that revision. No rights holder name or copyright year has been invented.

## Dependencies

`THIRD_PARTY_NOTICES/` retains dependency license and notice texts. Exact dependency declarations are in `pom.xml` and `worker/package-lock.json`; dependencies and runtime binaries are installed separately and are not redistributed here. Retained texts may also cover transitive versions used by the locked packages. Keep existing upstream notices with the corresponding components.

## Bootstrap fixture

The copied [Bootstrap v3.3.1 transition fixture](src/test/resources/call-evidence-repair/transition.js) retains its original bytes and header. Its full version-specific [MIT license](THIRD_PARTY_NOTICES/bootstrap-3.3.1/LICENSE) is retained from the [official v3.3.1 source](https://raw.githubusercontent.com/twbs/bootstrap/v3.3.1/LICENSE), including the 2011-2014 Twitter, Inc copyright and permission notice. Its frozen hashes and expectations remain unchanged. These terms cover the Bootstrap fixture, not the parser itself.

Source distributions must retain `LICENSE`, this notice, and `THIRD_PARTY_NOTICES/`, including the version-specific Bootstrap text. No separate module `NOTICE` is added: the actual attribution is retained here, and this is not an ASF project.
