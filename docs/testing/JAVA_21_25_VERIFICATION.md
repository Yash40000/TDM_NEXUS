# Java 21 / 25 verification — 2026-09-09

Local Windows verification against the current source snapshot:

| Check | Java 21.0.11 | Java 25.0.4.1 |
| --- | --- | --- |
| Maven compilation and packaged Spring Boot JAR | PASS | PASS |
| Focused backend suite | 330 passed, none failed/skipped | 330 passed, none failed/skipped |
| Start the Java 25-built JAR | PASS | PASS |
| Actuator health | UP | UP |
| Generated OpenAPI document | 3.1.0 | 3.1.0 |

Builds used Maven 3.9.16, Spring Boot 3.5.16 and separate `target-java21` /
`target-java25` output directories. Compilation retains the Java 17 API/bytecode
floor. No preview features or experimental Byte Buddy flags were enabled.

The focused suite selected:

```text
JavaRuntimeCompatibilityTest,Flow*Test,ApiFlowPermissionTest,
AuthControllerLifecycleIntegrationTest,BusinessEntityEnterpriseServiceTest,
BusinessEntityExecutionOutputServiceTest,EntityArchitectureServiceTest,
RequirementAnalysisServiceTest,RequirementFulfillmentServiceTest,
MaskingGeneralizationTest,GeneratorConfigurationTest
```

The packaged runtime checks used `scripts/verify-java-smoke.ps1` with a disposable
local PostgreSQL metadata database, not the working application database. Each
check stopped its own temporary backend. Health and OpenAPI were checked on both
JVMs using the same Java 25-built artifact.

These are focused compatibility checks, not a full end-to-end recertification of
all product features, database engines, native loaders or container images.
All seven JDBC driver classes load successfully; only PostgreSQL was connected
during the packaged runtime smoke checks. Docker and GitHub-hosted CI were not
executed locally. Existing Mockito dynamic-agent warnings and Spring `@MockBean`
deprecation warnings remain non-fatal.

The existing development services were not restarted for these checks. A running
older backend must be redeployed/restarted to pick up the upgraded dependencies.
