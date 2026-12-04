# Build and verification workflow

The [production verification workflow](../../../.github/workflows/containerization.yml) builds the four images and uploads isolated runtime and vulnerability reports. The [release workflow](../../../.github/workflows/release-images.yml) restricts tag publication to reviewed branches and an explicit publish input. External deployment and registry publication require operator authorization.
