# Containerization expertise

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Production topology | [Architecture](containerization/ARCHITECTURE.md) | Inspect ingress, private ML and volume boundaries. |
| Repeatable images | [Build](containerization/IMAGE_BUILD.md) | Verify CI image metadata and scanner artifacts. |
| Reproducible deployment | [Deployment](containerization/DEPLOYMENT_GUIDE.md) | Verify Compose and exercise HTTPS on approved infrastructure. |
| Recovery | [Backup and restore](containerization/BACKUP_RESTORE.md) | Inspect disposable backup/restore output and independently validate cutover. |
| Operating evidence | [Runtime](containerization/RUNTIME_VERIFICATION.md), [resources](containerization/RESOURCE_REPORT.md) | Inspect exact revision and CI artifacts. |
| Release security | [Security](containerization/SECURITY.md), [CI/CD](containerization/CI_CD.md) | Review findings and approve image digests. |

[Report](containerization/CONTAINERIZATION_REPORT.md) · [Submission checklist](containerization/SUBMISSION_CHECKLIST.md)
