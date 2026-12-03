# Backend university submission checklist

| Item | Evidence |
| --- | --- |
| Repository and revision | [OOO-Vector/Diplom](https://github.com/OOO-Vector/Diplom) · `feat/backend-expertise` · base `83eb95cfd29ef5f85d3ab458abf688fab6bbe0e9`. Use the reviewed PR head for the submitted SHA and select its matching Actions artifacts. |
| Academic description | [University matrix](../BACKEND.md), [backend report](BACKEND_REPORT.md) |
| Testing and coverage | [Exact scopes and reproduction](TESTING_AND_COVERAGE.md), [CI](CI_CD.md) |
| Security | [Security and scanner evidence](SECURITY_AUDIT.md) |
| Monitoring and API | [Observability](OBSERVABILITY.md), [API guide](API_DOCUMENTATION.md) |
| Deployment | [Staged deployment and recovery guide](DEPLOYMENT_GUIDE.md). External HTTPS and reviewer-access verification remain required. |
| Performance | [Executed scoped performance evidence and limits](PERFORMANCE_REPORT.md). |

- [ ] Give the examiner read access to the repository, exact reviewed revision and CI artifacts.
- [ ] Arrange an authorized HTTPS deployment and a disposable reviewer account. Verify login, a project workflow and SSE from outside the development machine.
- [ ] Confirm backup/restore and the release scanner disposition on the deployed image digests.
- [ ] Disclose unmeasured production-scale concurrency and remaining trace/monitoring boundaries.

The dossier can be reviewed using isolated and previously verified tests. The externally accessible production deployment criterion remains open. Production infrastructure, optional external notifications and a university grade require separate decisions.
