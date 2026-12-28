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

The base `develop` revision `26ac4ce1e88add9a8266ef506afcc78bd14256c0` passed [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935647), [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935687) and [ML quality](https://github.com/OOO-Vector/Diplom/actions/runs/47205935706). On assistant PR head `5b2772bf8c7a5353478d603c25844c35b3b92b78`, [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47209784523) and [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47209784555) both passed. The first backend attempt stopped during Maven Central dependency resolution (HTTP 429); the second attempt completed the full workflow and [uploaded test, contract and coverage reports](https://github.com/OOO-Vector/Diplom/actions/runs/47209784523/artifacts/15774843911).

The feature branch was subsequently synchronized with `origin/develop` at `0ceea3ba9f18167c9f919d967a7dcd41cb8b0b0d`. Use the latest entry in [PR #77 Checks](https://github.com/OOO-Vector/Diplom/pull/77/checks) to verify the exact integration head and download its backend reports. The local results above and the earlier Actions run retain their original revision identifiers.

## Current submission verification

Application revision `645b0f563f3f189e0fe50564438740c67459c542` (develop after PR #90). This submission changes documentation only. A 72-case assistant-focused Gradle run passed with disposable PostgreSQL 16 plus pgvector. It covered the following suites.

| Suite | Passing cases |
| --- | ---: |
| ConflictAssistantTests, including the ten-client fixture | 12 |
| ConflictAssistantUnavailableTests | 1 |
| MemoryIntegrationTests | 10 |
| ChatAnswerHandlerTests | 17 |
| ContextEngineTests | 16 |
| PrivateChatWorkflowTests | 5 |
| OpenAiResponsesTests | 8 |
| AssistantRateLimitTests | 3 |

`openApiValidate` passed. Frontend `npm run test:coverage` passed 59 cases including the server-chat router fixture. The opt-in `assistant-analytics.spec.ts` was invoked with live flags unset and was skipped as designed. No provider request was made. These are local results. The historical duration and coverage values above retain their earlier revision attribution.
