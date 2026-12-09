# ADR 0002: Defer Object Storage (MinIO) from Phase 1 Docker Compose

- **Status:** Accepted
- **Date:** 2026-12-09
- **Context:** `docs/SPEC.md` §13 lists MinIO in Docker Compose for attachment storage (`[MVP-late]`). During Phase 1 Compose verification, pulling `minio/minio:RELEASE.2024-11-07T00-52-20Z` (and `minio/minio:latest`) failed with `pull access denied for minio/minio, repository does not exist or may require 'docker login'` because MinIO removed its Docker Hub repositories, and anonymous pulls from `quay.io/minio/minio` return `401 Unauthorized`. Phase 1 has no object storage functionality.

## Decision

- Remove the `minio` service and `minio_data` volume (and unused `MINIO_*` defaults) from `deploy/docker-compose.yml` and `deploy/.env.example` for Phase 1.
- Pin exact versions for all remaining Compose services (`postgres`, `mongo`, `redis`, `axllent/mailpit`) and Dockerfile base images.
- Re-add an S3-compatible object storage service with an explicitly pinned, anonymously pullable image (e.g., Chainguard MinIO or an alternative S3-compatible store such as SeaweedFS/Garage) when attachment support is implemented in Phase 3 (`[MVP-late]`).
