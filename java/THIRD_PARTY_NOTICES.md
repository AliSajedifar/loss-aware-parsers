# Third-party source notices

The owner has selected [Apache License 2.0](LICENSE) (SPDX: `Apache-2.0`) for the Java
parser's first-party implementation, documentation, tests and synthetic fixtures.
The notices below identify copied material and third-party components that retain their
own terms. The first-party license does not replace those licenses or attributions.

## Ecommerce annotation regression

- Shipped path: `parser-real-project-analyzer/src/test/resources/ecommerce-annotation/UserServiceImpl.java`.
- Source: [hoangtien2k3/ecommerce-microservices](https://github.com/hoangtien2k3/ecommerce-microservices/blob/138c63e3b04d007dc6aaf2e42cf4c7fac84bff7e/auth-service/src/main/java/com/ecommerce/authservice/service/UserServiceImpl.java),
  revision `138c63e3b04d007dc6aaf2e42cf4c7fac84bff7e`, same relative source path beneath the repository.
- [MIT license at that revision](https://github.com/hoangtien2k3/ecommerce-microservices/blob/138c63e3b04d007dc6aaf2e42cf4c7fac84bff7e/LICENSE),
  Copyright (c) 2026 Hoàng Anh Tiến; exact notice and permission text: [Ecommerce-MIT.txt](LICENSES/Ecommerce-MIT.txt).
- Upstream Git blob: `692f448a2d3568bddfbd2d98acc4242b33eb5059`.
  Shipped SHA-256: `b8c7b59ad6cebbb8bbc5ff7a88c0f790512b9a73ede748abbe400d09613e8794`.
  The shipped copy differs only by LF-to-CRLF conversion; no textual edits were found.
  Those CRLF bytes and source coordinates are pinned and must remain intact.

## OpenZipkin initializer regression

- Shipped path: `fixtures/pivotal-field-initializer-owner/ZipkinHttpCollector.java.txt`.
- Original: [OpenZipkin 2.10.4 source](https://github.com/openzipkin/zipkin/blob/2.10.4/zipkin-server/src/main/java/zipkin2/server/internal/ZipkinHttpCollector.java).
- Provenance chain: the identical source blob is present in
  [Tanzu-Solutions-Engineering/pivotal-bank-demo](https://github.com/Tanzu-Solutions-Engineering/pivotal-bank-demo/blob/bff73e0a5463c91c3903d7e3b61eea788deebe41/zipkin-server/src/main/java/zipkin2/server/internal/ZipkinHttpCollector.java),
  revision `bff73e0a5463c91c3903d7e3b61eea788deebe41`; its module POM names Zipkin parent 2.10.4.
  Both upstream files have Git blob `0055c7baf4475fce13339f9020fa7a53c94a36de`.
- Copyright 2015-2018 The OpenZipkin Authors. The Apache-2.0 header remains in the fixture;
  [Apache-2.0.txt](LICENSES/Apache-2.0.txt) supplies the full license.
  [The original release license](https://github.com/openzipkin/zipkin/blob/2.10.4/LICENSE) agrees.
  No root or copied-module NOTICE was found at these revisions.
- Shipped SHA-256: `12ae06cd28ae60a877bca034c0f9e2569dcc77bd406af4caae87590f454074a0`.
  Only LF-to-CRLF conversion and the resource filename suffix differ; source text is unchanged.
  The directory name identifies a regression context, not a copyright holder.

## Apache Maven Wrapper 3.3.4

`mvnw`, `mvnw.cmd` and `.mvn/wrapper/maven-wrapper.properties` use the script-only wrapper.
The [3.3.4 distribution templates](https://github.com/apache/maven-wrapper/tree/maven-wrapper-3.3.4/maven-wrapper-distribution/src/resources)
are the source of the scripts. Release substitution replaces `@@project.version@@` with `3.3.4`.
The shell script otherwise matches. The Windows script also has a local fix for a regular Maven
user-home directory with no link target; that modification is marked in the file.
The properties select the Maven 3.9.12 distribution and contain no wrapper JAR.

Original headers are retained. Full license: [Apache-2.0.txt](LICENSES/Apache-2.0.txt).
Exact upstream attribution: [Maven-Wrapper-NOTICE.txt](LICENSES/Maven-Wrapper-NOTICE.txt),
including the Apache Software Foundation and original Gradle Wrapper attribution.

## Eclipse JDT standalone compatibility

`frontends/frontend-jdt/jdt-standalone` contains a modified Eclipse JDT Core 3.46.0
`ASTParser.java`, copyright IBM Corporation and others, under EPL-2.0. The original header
and contributors are retained. [Compatibility provenance and maintenance](frontends/frontend-jdt/jdt-standalone/README.md)
identify the exact source revision, original hashes and narrow local modification.
[Full EPL-2.0 text](LICENSES/EPL-2.0.txt) is copied from that upstream revision.
The resulting compatibility JAR carries the full EPL text, original embedded notices and
`META-INF/JDT-STANDALONE-NOTICE.txt`. It contains the source-built ASTParser modification
and its generated companion, with otherwise unchanged upstream core and ECJ 3.46.0 class bytes.
The two upstream about.html notices are preserved separately in the provider JAR. The invalidated upstream signature
metadata is intentionally removed; no Eclipse signature is claimed for this derivative.
EPL-2.0 covers this scoped derivative; the parser's first-party material is separately
licensed under [Apache-2.0](LICENSE).

## Synthetic fixtures and build dependencies

The small B01-B06/D04 sources and the ten source files in the `public-oracle` subset are
controlled synthetic parser fixtures. Their frozen review records and hash pins establish
integrity and expected facts. These first-party materials are included in the owner's
[Apache-2.0 license](LICENSE). No additional copied donor was
identified in that source selection. The D04 canonical bundle is retained regression data.

Maven resolves external dependencies under their own licenses; the parser's first-party
license is supplied separately in [LICENSE](LICENSE). The 8 November 2026 installation audit recorded POM license declarations and embedded
LICENSE/NOTICE entries for 27 external runtime JARs. The selected-release repair replaces the original JDT Core runtime JAR with the
source-built compatibility module described above; ECJ remains 3.46.0. Notable licenses include Apache-2.0 (Jackson/networknt), EPL-2.0 (Eclipse/JDT),
and JNA's stated alternatives; consult each artifact's own POM and embedded notices.

The real analyzer's `target/lib` copies retain external dependency JAR bytes and notices.
The explicitly rebuilt JDT compatibility JAR is described above.
Locally generated shaded `*-all.jar` files are a different distribution surface: shade can
collapse duplicate resource names. The first-party license does not replace the dependency
licenses or ensure that a shaded bundle preserves their notices. Review each intended
binary's full dependency/notice contents before distributing it.
