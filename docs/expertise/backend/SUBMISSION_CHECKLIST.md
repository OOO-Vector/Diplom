# Backend university submission checklist

| Item | Evidence |
| --- | --- |
| Repository and revision | [OOO-Vector/Diplom](https://github.com/OOO-Vector/Diplom) · `feat/backend-expertise` · base `83eb95cfd29ef5f85d3ab458abf688fab6bbe0e9`. [PR #78](https://github.com/OOO-Vector/Diplom/pull/78). Submit the approved PR head and download its matching artifacts before expiration. |
| Academic description | [University matrix](../BACKEND.md), [backend report](BACKEND_REPORT.md) |
| Testing and coverage | [Unit-test coverage audit](submission/evidence/UNIT_TEST_COVERAGE.md), [combined scopes and reproduction](TESTING_AND_COVERAGE.md), [CI](CI_CD.md) |
| Security | [Security and scanner evidence](SECURITY_AUDIT.md) |
| Monitoring and API | [Observability](OBSERVABILITY.md), [API guide](API_DOCUMENTATION.md) |
| Deployment | [Staged deployment and recovery guide](DEPLOYMENT_GUIDE.md). External HTTPS and reviewer-access verification remain required. |
| Performance | [Executed scoped performance evidence and limits](PERFORMANCE_REPORT.md). |

- [x] Verify the full Gradle backend and ML pipelines. [Backend reports](https://github.com/OOO-Vector/Diplom/actions/runs/47235439554/artifacts/15788397433) · [ML quality](https://github.com/OOO-Vector/Diplom/actions/runs/47235439553)
- [x] Exercise optional monitoring, the five-user pilot and a local alert delivered to Alertmanager. [Runtime and performance reports](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659/artifacts/15787863358)
- [x] Run secret and dependency scans and record unresolved release blockers. [Secret scan](https://github.com/OOO-Vector/Diplom/actions/runs/47235439652) · [Dependency scan](https://github.com/OOO-Vector/Diplom/actions/runs/47235439572)
- [ ] Give the examiner read access to the repository, exact reviewed revision and CI artifacts.
- [ ] Reach 70% unit-only business line coverage. The isolated audit measured 12.01%.
- [ ] Arrange an authorized HTTPS deployment and a disposable reviewer account. Verify login, a project workflow and SSE from outside the development machine.
- [ ] Confirm backup/restore and the release scanner disposition on the deployed image digests.
- [ ] Disclose unmeasured production-scale concurrency and remaining trace/monitoring boundaries.

Use these executed reports for code review. This package is still pending the mandatory external deployment check. The externally accessible production deployment criterion remains open. Production infrastructure, optional external notifications and a university grade require separate decisions.
