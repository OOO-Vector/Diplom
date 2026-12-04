# Resource evidence

The [production workflow](../../../.github/workflows/containerization.yml) publishes actual image sizes, startup time and a point-in-time Docker resource snapshot. The [backend performance report](../backend/PERFORMANCE_REPORT.md) records separate five-user and SSE pilot measurements. A production sizing recommendation requires repeated steady-state tests including a monitoring-enabled comparison.

## Measured Compose baseline

GitHub Actions measured source revision `b01aca4ea5fea38a2218735672e4de612d9f2c86`. Core stack startup to verified HTTPS and authenticated SSE took 22 seconds.

| Image | Docker image size | Memory snapshot | CPU snapshot |
| --- | ---: | ---: | ---: |
| Backend | 414.38 MB | 524.9 MiB | 1.96% |
| Frontend and Caddy | 67.28 MB | 14.58 MiB | 0.00% |
| PostgreSQL | 462.81 MB | 56.16 MiB | 2.97% |
| ML | 1,608.92 MB | 499.9 MiB | 0.12% |

The four containers used approximately 1,096 MiB in that snapshot. Linux filesystem use, image download size, peak resources and the incremental cost of monitoring require separate measurements. [Raw measurements](https://github.com/OOO-Vector/Diplom/actions/runs/47240348305/artifacts/15790278404)
