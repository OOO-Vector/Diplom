# Executed verification

The locally tested backend, prompt resources and OpenAPI revision is `612d75e6498d9f2933de0ea848c439bdc132934a`. The command `gradlew.bat clean check bootJar --console=plain` completed successfully on 3 December 2026 in 7 min 5 s. The environment used Windows, Java 21, Node.js 24 and Docker Linux containers, with disposable PostgreSQL 16 plus pgvector for persistence and migration verification. There were no live provider calls in this run.

| Gradle task | Result |
| --- | --- |
| `test` | 207 passed, 0 failed, 0 skipped. The five assistant-related classes linked from the reproduction guide ran 33 tests of those 207. |
| `schemaTest` | 51 passed, 0 failed, 0 skipped. |
| `securitySpike` | 7 passed, 0 failed, 0 skipped. |
| `openApiValidate` | Both the public OpenAPI and private ML contract validated with the pinned Redocly task. |
| `jacocoTestCoverageVerification` | Existing 70% Core line gate passed. |
| `bootJar` | Spring Boot jar built. |

## JaCoCo line coverage

| Scope | Covered / instrumented lines | Coverage |
| --- | ---: | ---: |
| Assistant-focused classes listed below | 349 / 361 | 96.68% |
| Core gate scope | 336 / 344 | 97.67% |
| Entire Java main source set | 3,930 / 4,283 | 91.76% |

The assistant-focused subtotal is computed from JaCoCo XML for `AssistantScenario`, `AssistantRateLimit`, `ChatController`, `PrivateChats`, `ChatAnswerHandler`, `ChatRecords`, `ContextEngine` and `GenerativeMemory`, including their nested classes. Some of these are shared with other flows. The number describes executable Java lines in the stated scope. It does not measure provider behavior, response relevance or browser coverage. XML and HTML are available in the local Gradle report paths in the [reproduction guide](../REPRODUCIBILITY.md).

The ten-client controlled test observed ten acceptances and ten completed private replies, with zero failed or limited requests. Batch elapsed time was 473 ms for acceptance and 1,446 ms until all replies were read in the fixture. The second worker finished while the held attempt was still in progress. See [performance scope](../PERFORMANCE_REPORT.md).

## CI status

The base `develop` revision `26ac4ce1e88add9a8266ef506afcc78bd14256c0` passed [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935647), [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935687) and [ML quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935706). The assistant change was verified with the local Gradle quality pipeline. A feature-branch Actions run is pending publication and review.
