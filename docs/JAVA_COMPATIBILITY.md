# Java 21 and Java 25

ForgeTDM builds and runs on JDK 21 and JDK 25. Keep `<java.version>17</java.version>`:
this is the compilation/API floor, not a requirement to install Java 17. A JDK 25
build must not emit Java 25-only bytecode or use preview features, so the same
artifact remains usable on JDK 21. `JAVA_HOME` selects the JDK used by Maven.

## Dependency baseline

| Component | Version |
| --- | --- |
| Spring Boot | 3.5.16 |
| Springdoc OpenAPI | 2.8.17 |
| Byte Buddy (Boot-managed) | 1.17.8 |
| Mockito (Boot-managed) | 5.17.0 |
| Oracle JDBC | ojdbc17 23.26.3.0.0 |
| SQL Server JDBC | 13.4.0.jre11 |
| DB2 JCC | 12.1.4.0 |
| PostgreSQL JDBC | 42.7.13 (existing CDC fix retained) |

The `ojdbc17` and `jre11` artifact names identify their minimum runtime families,
not the only JVMs on which they run. Do not swap drivers merely because the
application runs on JDK 25.

## Build

Install either JDK, set `JAVA_HOME` and add its `bin` directory to the current
shell's PATH. Check `java -version` and `mvn -version`, then run `mvn package`.
Maven 3.9 is recommended. To avoid overwriting a running development backend's
classes, use `mvn -Dforge.build.directory=target-java21 package` or `target-java25`.
Do not run two builds against the same output directory concurrently.

Docker defaults to Java 21; `docker build --build-arg JAVA_VERSION=25 -t forgetdm:java25 .`
selects Java 25 for both build and runtime. Docker images were not built in the local
compatibility verification; the actual JVM/JAR checks are separate evidence.

## Verification and boundaries

The dual-JDK GitHub Actions workflow compiles the backend and runs a focused suite
covering Flow/Agent Studio, self-service requirements, entity architecture/delivery,
masking/generation and authentication. `JavaRuntimeCompatibilityTest` checks the
bytecode floor and instantiates all seven registered JDBC driver types without
opening external connections. It is not a certification of every database server,
TLS configuration, native loader, OCI client or authentication method.

Local validation uses Temurin 21.0.11 and 25.0.4.1, separate Maven output directories,
and no preview or Byte Buddy experimental flags. Mockito currently emits a dynamic
agent attachment warning; tests pass, but the warning is not a promise of support
for future JDK versions. Some existing `@MockBean` uses are deprecated by Spring;
they remain functional in this Spring Boot 3.5 baseline.

`scripts/verify-java-smoke.ps1` launches a packaged artifact on temporary ports,
checks health and the OpenAPI document, and stops only its own process. It requires
a separately created local `forgetdm_java_compat_<digits>` PostgreSQL database.
Supply database credentials through environment variables. Never use your live
metadata database for a second smoke-test backend.

See `docs/testing/JAVA_21_25_VERIFICATION.md` for actual run results. The frontend
remains Next.js/Node.js; exported agent workflows remain Python and do not require
changing their runtime when you switch the Forge backend JDK.

## Official compatibility references

- [Spring Boot 3.5 requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html)
- [Springdoc compatibility](https://springdoc.org/index.html#what-is-the-compatibility-matrix-of-springdoc-openapi-with-spring-boot)
- [Byte Buddy class-version support](https://github.com/raphw/byte-buddy)
- [Oracle JDBC downloads](https://www.oracle.com/database/technologies/appdev/jdbc-downloads.html)
- [Microsoft JDBC release notes](https://learn.microsoft.com/en-us/sql/connect/jdbc/release-notes-for-the-jdbc-driver)
- [IBM DB2 12.1.4 release information](https://www.ibm.com/support/pages/node/7266363)
